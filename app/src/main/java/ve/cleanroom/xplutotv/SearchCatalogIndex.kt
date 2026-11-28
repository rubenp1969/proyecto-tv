package ve.cleanroom.xplutotv

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Normalizer

private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")

fun fastNormalizeSearch(raw: String): String {
    val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
    return decomposed.replace(DIACRITICS_REGEX, "").lowercase().trim()
}

@Immutable
data class ChannelSearchEntry(
    val channel: ChannelItem,
    val normalizedText: String
)

@Immutable
data class MovieSearchEntry(
    val movie: MovieItem,
    val normalizedText: String
)

@Immutable
data class SeriesSearchEntry(
    val series: SeriesIndexItem,
    val normalizedText: String
)

@Immutable
data class EpgProgramSearchEntry(
    val channel: ChannelItem,
    val program: EpgProgram,
    val normalizedText: String
)

@Immutable
data class SearchFilterResult(
    val channels: List<ChannelItem> = emptyList(),
    val movies: List<MovieItem> = emptyList(),
    val series: List<SeriesIndexItem> = emptyList()
)

@Immutable
data class SearchResults(
    val channels: List<ChannelItem> = emptyList(),
    val movies: List<MovieItem> = emptyList(),
    val series: List<SeriesIndexItem> = emptyList(),
    val epgPrograms: List<Pair<ChannelItem, EpgProgram>> = emptyList()
)

@Immutable
data class SearchCatalogIndex(
    val channels: List<ChannelSearchEntry> = emptyList(),
    val movies: List<MovieSearchEntry> = emptyList(),
    val series: List<SeriesSearchEntry> = emptyList(),
    val epgPrograms: List<EpgProgramSearchEntry> = emptyList()
) {
    fun filter(query: String): SearchFilterResult {
        val normQ = fastNormalizeSearch(query)
        if (normQ.isBlank()) {
            return SearchFilterResult(
                channels = channels.take(20).map { it.channel },
                movies = movies.take(20).map { it.movie },
                series = series.take(20).map { it.series }
            )
        }

        val matchingChannels = channels.filter { it.normalizedText.contains(normQ) }
            .take(40)
            .map { it.channel }

        val matchingMovies = movies.filter { it.normalizedText.contains(normQ) }
            .take(40)
            .map { it.movie }

        val matchingSeries = series.filter { it.normalizedText.contains(normQ) }
            .take(40)
            .map { it.series }

        return SearchFilterResult(
            channels = matchingChannels,
            movies = matchingMovies,
            series = matchingSeries
        )
    }

    fun search(query: String, nowEpochSec: Long): SearchResults {
        val normQ = fastNormalizeSearch(query)
        if (normQ.isBlank()) {
            return SearchResults(
                channels = channels.take(20).map { it.channel },
                movies = movies.take(20).map { it.movie },
                series = series.take(20).map { it.series },
                epgPrograms = emptyList()
            )
        }

        val matchingChannels = channels.filter { it.normalizedText.contains(normQ) }
            .take(40)
            .map { it.channel }

        val matchingEpg = epgPrograms.filter { it.program.end >= nowEpochSec && it.normalizedText.contains(normQ) }
            .take(25)
            .map { it.channel to it.program }

        val matchingMovies = movies.filter { it.normalizedText.contains(normQ) }
            .take(40)
            .map { it.movie }

        val matchingSeries = series.filter { it.normalizedText.contains(normQ) }
            .take(40)
            .map { it.series }

        return SearchResults(
            channels = matchingChannels,
            movies = matchingMovies,
            series = matchingSeries,
            epgPrograms = matchingEpg
        )
    }

    companion object {
        suspend fun build(
            channels: List<ChannelItem>,
            movies: List<MovieItem>,
            series: List<SeriesIndexItem>,
            epgByChannel: Map<String, List<EpgProgram>> = emptyMap()
        ): SearchCatalogIndex = withContext(Dispatchers.Default) {
            val chEntries = channels.map { ch ->
                val epgText = epgByChannel[ch.id].orEmpty()
                    .take(4)
                    .joinToString(" ") { "${it.title} ${it.desc}" }
                val text = "${ch.name} ${ch.cat} ${ch.effectiveCountry} ${ch.effectiveSource} $epgText"
                ChannelSearchEntry(ch, fastNormalizeSearch(text))
            }

            val movEntries = movies.map { m ->
                val text = "${m.title} ${m.effectiveGenre} ${m.effectiveCountry} ${m.synopsis}"
                MovieSearchEntry(m, fastNormalizeSearch(text))
            }

            val serEntries = series.map { s ->
                val text = "${s.title} ${s.effectiveGenre} ${s.effectiveCountry} ${s.synopsis}"
                SeriesSearchEntry(s, fastNormalizeSearch(text))
            }

            val epgEntries = mutableListOf<EpgProgramSearchEntry>()
            for (ch in channels) {
                val progs = epgByChannel[ch.id].orEmpty()
                for (p in progs) {
                    val text = "${p.title} ${p.desc} ${ch.name}"
                    epgEntries.add(EpgProgramSearchEntry(ch, p, fastNormalizeSearch(text)))
                }
            }

            SearchCatalogIndex(
                channels = chEntries,
                movies = movEntries,
                series = serEntries,
                epgPrograms = epgEntries
            )
        }
    }
}
