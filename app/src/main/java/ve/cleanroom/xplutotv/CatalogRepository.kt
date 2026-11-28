package ve.cleanroom.xplutotv

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.Normalizer

data class VodRestartMatch(
    val displayTitle: String,
    val synopsis: String,
    val sourceLabel: String,
    val streamUrl: String = "",
    val movie: MovieItem? = null,
    val series: SeriesIndexItem? = null
)

object CatalogRepository {

    const val CATALOG_BASE_URL = "https://raw.githubusercontent.com/rubenp1969/proyecto-tv/main/dist"
    const val CURATED_FILE_NAME = "live_es_curated.json"
    const val MOVIES_FILE_NAME = "vod_movies_es.json"
    const val SERIES_FILE_NAME = "vod_series_es.json"
    const val MANIFEST_FILE_NAME = "manifest.json"

    data class BundledFallback(
        val channels: List<ChannelItem>,
        val movies: List<MovieItem>,
        val series: List<SeriesIndexItem>,
        val epgByChannel: Map<String, List<EpgProgram>>,
        val manifest: CatalogManifest?
    )

    suspend fun loadBundledFallback(context: Context, jsonParser: Json): BundledFallback =
        withContext(Dispatchers.IO) {
            val channels = readAssetJson<LiveCatalogResponse>(context, jsonParser, CURATED_FILE_NAME)?.channels.orEmpty()
            val movies = readAssetJson<MoviesCatalogResponse>(context, jsonParser, MOVIES_FILE_NAME)?.movies.orEmpty()
            val series = readAssetJson<SeriesCatalogResponse>(context, jsonParser, SERIES_FILE_NAME)?.series.orEmpty()
            val epg = EpgRepository.loadBundledEpg(context, jsonParser)
            val manifest = readAssetJson<CatalogManifest>(context, jsonParser, MANIFEST_FILE_NAME)
            BundledFallback(
                channels = channels,
                movies = movies,
                series = series,
                epgByChannel = epg,
                manifest = manifest
            )
        }

    suspend fun fetchHybridCatalog(
        httpClient: OkHttpClient,
        jsonParser: Json,
        fallback: BundledFallback,
        forceRefresh: Boolean = false
    ): CatalogSnapshot = withContext(Dispatchers.IO) {
        coroutineScope {
            val cacheBust = if (forceRefresh) "?t=${System.currentTimeMillis()}" else ""

            val manifestDeferred = async {
                fetchJsonOrNull<CatalogManifest>(
                    httpClient = httpClient,
                    jsonParser = jsonParser,
                    url = "$CATALOG_BASE_URL/$MANIFEST_FILE_NAME$cacheBust",
                    forceNoCache = forceRefresh
                )
            }

            val plutoDeferred = async {
                PlutoDynamicResolver.fetchDynamicCatalog(
                    httpClient = httpClient,
                    jsonParser = jsonParser,
                    forceRefresh = forceRefresh
                )
            }

            val remoteEpgDeferred = async {
                EpgRepository.fetchRemoteEpg(httpClient, jsonParser, forceRefresh)
            }

            val manifest = manifestDeferred.await()
            val curatedTarget = manifest?.curated_file?.takeIf { it.isNotBlank() } ?: CURATED_FILE_NAME

            val remoteCuratedDeferred = async {
                fetchJsonOrNull<LiveCatalogResponse>(
                    httpClient = httpClient,
                    jsonParser = jsonParser,
                    url = "$CATALOG_BASE_URL/$curatedTarget$cacheBust",
                    forceNoCache = forceRefresh
                )?.channels.orEmpty()
            }
            val remoteMoviesDeferred = async {
                fetchJsonOrNull<MoviesCatalogResponse>(
                    httpClient = httpClient,
                    jsonParser = jsonParser,
                    url = "$CATALOG_BASE_URL/$MOVIES_FILE_NAME$cacheBust",
                    forceNoCache = forceRefresh
                )?.movies.orEmpty()
            }
            val remoteSeriesDeferred = async {
                fetchJsonOrNull<SeriesCatalogResponse>(
                    httpClient = httpClient,
                    jsonParser = jsonParser,
                    url = "$CATALOG_BASE_URL/$SERIES_FILE_NAME$cacheBust",
                    forceNoCache = forceRefresh
                )?.series.orEmpty()
            }

            val remoteChannels = remoteCuratedDeferred.await()
            val remoteMovies = remoteMoviesDeferred.await()
            val remoteSeries = remoteSeriesDeferred.await()
            val remoteEpg = remoteEpgDeferred.await()
            val plutoBundle = plutoDeferred.await()

            val baseChannels = if (remoteChannels.isNotEmpty()) remoteChannels else fallback.channels
            val archiveMovies = if (remoteMovies.isNotEmpty()) remoteMovies else fallback.movies
            val archiveSeries = if (remoteSeries.isNotEmpty()) remoteSeries else fallback.series
            val baseEpg = if (remoteEpg.isNotEmpty()) remoteEpg else fallback.epgByChannel

            val mergedChannels = mergeLiveChannels(
                baseChannels = baseChannels,
                plutoLive = plutoBundle.liveChannels,
                liveUrlsByPlutoId = plutoBundle.liveUrlsByPlutoId
            )

            val mergedMovies = mergeMovies(
                archiveMovies = archiveMovies,
                plutoMovies = plutoBundle.vodMovies
            )

            val mergedSeries = mergeSeries(
                archiveSeries = archiveSeries,
                plutoSeries = plutoBundle.vodSeries
            )

            val mergedEpg = EpgRepository.mergeEpgMaps(baseEpg, plutoBundle.liveEpgByChannelId)
            val coveredCount = mergedChannels.count { ch ->
                !mergedEpg[ch.id].isNullOrEmpty() ||
                    (ch.pluto_id.isNotBlank() && !mergedEpg["pluto-live-${ch.pluto_id}"].isNullOrEmpty())
            }
            val coveragePct = if (mergedChannels.isNotEmpty()) {
                (coveredCount * 100.0) / mergedChannels.size.toDouble()
            } else {
                manifest?.epg_coverage_pct ?: fallback.manifest?.epg_coverage_pct ?: 0.0
            }

            val plutoActive = plutoBundle.session != null
            val regionSuffix = plutoBundle.session?.countryCode?.takeIf { it.isNotBlank() }?.let { " • Pluto IP:$it" }.orEmpty()
            val originType = if (remoteChannels.isNotEmpty()) "GitHub Raw" else "Assets locales"
            val sourceLabel = "$originType (${mergedChannels.size} TV, ${mergedMovies.size} Cine, ${mergedSeries.size} Series)$regionSuffix"

            CatalogSnapshot(
                channels = mergedChannels,
                movies = mergedMovies,
                series = mergedSeries,
                epgByChannel = mergedEpg,
                epgCoveragePct = coveragePct,
                v1RescuedCount = manifest?.v1_rescued_count ?: fallback.manifest?.v1_rescued_count ?: 0,
                sourceLabel = sourceLabel,
                curatedCount = mergedChannels.size,
                plutoSessionActive = plutoActive,
                plutoRegionCode = plutoBundle.session?.countryCode.orEmpty(),
                plutoClientIp = plutoBundle.session?.clientIp.orEmpty(),
                lastUpdatedEpochSec = manifest?.updated ?: (System.currentTimeMillis() / 1000L)
            )
        }
    }

    suspend fun fetchSeriesDetail(
        httpClient: OkHttpClient,
        jsonParser: Json,
        seriesItem: SeriesIndexItem
    ): SeriesDetailResponse? = withContext(Dispatchers.IO) {
        val localSeasons = seriesItem.effectiveSeasons
        if (localSeasons.isNotEmpty()) {
            return@withContext SeriesDetailResponse(
                id = seriesItem.id,
                title = seriesItem.title,
                origin = seriesItem.effectiveCountry,
                synopsis = seriesItem.synopsis,
                poster = seriesItem.poster,
                seasons = localSeasons
            )
        }

        if (seriesItem.pluto_id.isNotBlank() || seriesItem.id.startsWith("pluto-ser-")) {
            val dynamic = PlutoDynamicResolver.fetchSeriesDetail(httpClient, jsonParser, seriesItem)
            if (dynamic != null && dynamic.seasons.isNotEmpty()) {
                return@withContext dynamic
            }
        }

        if (seriesItem.detail_url.isBlank()) return@withContext null
        val resolvedUrl = if (seriesItem.detail_url.startsWith("http")) {
            seriesItem.detail_url
        } else {
            "$CATALOG_BASE_URL/${seriesItem.detail_url.trimStart('/')}"
        }
        fetchJsonOrNull<SeriesDetailResponse>(httpClient, jsonParser, resolvedUrl)
    }

    private fun mergeLiveChannels(
        baseChannels: List<ChannelItem>,
        plutoLive: List<ChannelItem>,
        liveUrlsByPlutoId: Map<String, String>
    ): List<ChannelItem> {
        val result = mutableListOf<ChannelItem>()
        val seenIds = mutableSetOf<String>()
        val seenPlutoIds = mutableSetOf<String>()
        val seenUrls = mutableSetOf<String>()

        fun upgradeBackupList(backups: List<BackupStreamItem>): List<BackupStreamItem> {
            if (backups.isEmpty() || liveUrlsByPlutoId.isEmpty()) return backups
            return backups.map { backup ->
                val matchPid = PLUTO_BACKUP_PID_REGEX
                    .find(backup.url)?.groupValues?.getOrNull(1)
                val upgraded = if (matchPid != null) liveUrlsByPlutoId[matchPid] else null
                if (!upgraded.isNullOrBlank()) backup.copy(url = upgraded) else backup
            }
        }

        // Preservar canales curados primero para mantener backup_urls, belt, stream_type y resolución
        baseChannels.forEach { ch ->
            val pid = ch.pluto_id
            val upgradedPrimary = if (pid.isNotBlank() && ch.effectiveSource == "Pluto") {
                liveUrlsByPlutoId[pid] ?: ch.url
            } else {
                ch.url
            }
            val upgradedBackups = upgradeBackupList(ch.backup_urls)
            if (seenIds.add(ch.id) && seenUrls.add(upgradedPrimary)) {
                if (pid.isNotBlank()) seenPlutoIds.add(pid)
                result.add(
                    if (upgradedPrimary != ch.url || upgradedBackups != ch.backup_urls) {
                        ch.copy(url = upgradedPrimary, backup_urls = upgradedBackups)
                    } else {
                        ch
                    }
                )
            }
        }

        plutoLive.forEach { ch ->
            val pid = ch.pluto_id
            if (pid.isNotBlank() && pid in seenPlutoIds) {
                return@forEach
            }
            if (seenIds.add(ch.id) && seenUrls.add(ch.url)) {
                if (pid.isNotBlank()) seenPlutoIds.add(pid)
                result.add(ch)
            }
        }
        return result
    }

    fun findMatchingVodForEpg(
        epgProgram: EpgProgram?,
        movies: List<MovieItem>,
        seriesList: List<SeriesIndexItem>
    ): VodRestartMatch? {
        val rawTitle = epgProgram?.title?.trim().orEmpty()
        if (rawTitle.isBlank()) return null

        val normEpg = normalizeForVodMatch(rawTitle)
        if (normEpg.length < 4 || normEpg in GENERIC_EPG_TITLES) return null
        val epgCore = normalizeForVodMatch(rawTitle.substringBefore(':').substringBefore(" - "))

        fun isStrongMatch(vodNorm: String, vodCore: String): Int {
            if (vodNorm.length < 4) return 0
            return when {
                vodNorm == normEpg || (vodCore.length >= 4 && vodCore == normEpg) -> 100
                epgCore.length >= 5 && (vodNorm == epgCore || vodCore == epgCore) -> 90
                vodCore.length >= 5 && containsWholeWords(normEpg, vodCore) -> 75
                normEpg.length >= 6 && containsWholeWords(vodNorm, normEpg) -> 70
                epgCore.length >= 6 && containsWholeWords(vodNorm, epgCore) -> 60
                else -> 0
            }
        }

        var bestScore = 0
        var bestMatch: VodRestartMatch? = null

        movies.forEach { mov ->
            if (mov.effectiveUrl.isBlank()) return@forEach
            val movNorm = normalizeForVodMatch(mov.title)
            val movCore = cleanVodCoreTitle(mov.title)
            val score = isStrongMatch(movNorm, movCore)
            val bonus = if (mov.source.contains("Pluto", ignoreCase = true)) 5 else 0
            if (score > 0 && score + bonus > bestScore) {
                bestScore = score + bonus
                bestMatch = VodRestartMatch(
                    displayTitle = mov.title,
                    synopsis = mov.synopsis,
                    sourceLabel = mov.source,
                    streamUrl = mov.effectiveUrl,
                    movie = mov
                )
            }
        }

        seriesList.forEach { ser ->
            val serNorm = normalizeForVodMatch(ser.title)
            val serCore = cleanVodCoreTitle(ser.title)
            val score = isStrongMatch(serNorm, serCore)
            val bonus = if (ser.source.contains("Pluto", ignoreCase = true)) 5 else 0
            if (score > 0 && score + bonus > bestScore) {
                val allEps = ser.effectiveSeasons.flatMap { it.episodes }
                val subHint = normalizeForVodMatch(rawTitle.substringAfter(':', "").ifBlank { epgProgram?.desc.orEmpty() })
                val matchedEp = if (subHint.length >= 4) {
                    allEps.firstOrNull { ep ->
                        val epNorm = normalizeForVodMatch(ep.title)
                        epNorm.length >= 4 && (epNorm in subHint || subHint in epNorm)
                    }
                } else null
                val chosenEp = matchedEp ?: allEps.firstOrNull()
                bestScore = score + bonus
                bestMatch = VodRestartMatch(
                    displayTitle = if (chosenEp != null) "${ser.title} • ${chosenEp.title}" else ser.title,
                    synopsis = ser.synopsis,
                    sourceLabel = ser.source,
                    streamUrl = chosenEp?.effectiveUrl.orEmpty(),
                    series = ser
                )
            }
        }

        return bestMatch
    }

    private val GENERIC_EPG_TITLES = setOf(
        "noticias", "resumen", "programa", "cine", "pelicula", "documental",
        "deportes", "musica", "infantil", "sin informacion", "telenovela", "serie"
    )

    private val PLUTO_BACKUP_PID_REGEX = Regex("""plu-([a-f0-9]{20,})\.m3u8""", RegexOption.IGNORE_CASE)
    private val VOD_TITLE_STRIP_PARENS = Regex("""\((?:19\d{2}|20\d{2}|audio\s+latino|castellano|espa[ñn]ol|dvd|bluray)[^)]*\)""", RegexOption.IGNORE_CASE)
    private val VOD_TITLE_STRIP_SEASON = Regex("""(?i)\b(?:temporada|season|tp)\s*\d+.*$""")
    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_ALPHANUM_MULTI_REGEX = Regex("[^a-z0-9]+")

    private fun cleanVodCoreTitle(raw: String): String {
        val stripped = raw
            .replace(VOD_TITLE_STRIP_PARENS, "")
            .replace(VOD_TITLE_STRIP_SEASON, "")
            .substringBefore(':')
            .substringBefore(" - ")
        return normalizeForVodMatch(stripped)
    }

    private fun normalizeForVodMatch(raw: String): String {
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return decomposed
            .replace(DIACRITICS_REGEX, "")
            .lowercase()
            .replace(NON_ALPHANUM_MULTI_REGEX, " ")
            .trim()
    }

    private fun containsWholeWords(haystack: String, needle: String): Boolean {
        if (needle.length < 5) return false
        val idx = haystack.indexOf(needle)
        if (idx < 0) return false
        val beforeOk = idx == 0 || haystack[idx - 1].isWhitespace()
        val afterOk = (idx + needle.length == haystack.length) || haystack[idx + needle.length].isWhitespace()
        return beforeOk && afterOk
    }

    private fun mergeMovies(
        archiveMovies: List<MovieItem>,
        plutoMovies: List<MovieItem>
    ): List<MovieItem> {
        val result = mutableListOf<MovieItem>()
        val seenIds = mutableSetOf<String>()
        archiveMovies.forEach { m ->
            if (seenIds.add(m.id)) result.add(m)
        }
        plutoMovies.forEach { m ->
            if (seenIds.add(m.id)) result.add(m)
        }
        return result
    }

    private fun mergeSeries(
        archiveSeries: List<SeriesIndexItem>,
        plutoSeries: List<SeriesIndexItem>
    ): List<SeriesIndexItem> {
        val result = mutableListOf<SeriesIndexItem>()
        val seenIds = mutableSetOf<String>()
        archiveSeries.forEach { s ->
            if (seenIds.add(s.id)) result.add(s)
        }
        plutoSeries.forEach { s ->
            if (seenIds.add(s.id)) result.add(s)
        }
        return result
    }

    private inline fun <reified T> readAssetJson(
        context: Context,
        jsonParser: Json,
        fileName: String
    ): T? {
        return runCatching {
            val raw = context.assets.open(fileName).bufferedReader().use { it.readText() }
            jsonParser.decodeFromString<T>(raw)
        }.getOrNull()
    }

    private suspend inline fun <reified T> fetchJsonOrNull(
        httpClient: OkHttpClient,
        jsonParser: Json,
        url: String,
        forceNoCache: Boolean = false
    ): T? {
        return runCatching {
            val builder = Request.Builder().url(url)
            if (forceNoCache) {
                builder.cacheControl(CacheControl.FORCE_NETWORK)
            }
            httpClient.newCall(builder.build()).awaitCancellable().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return null
                jsonParser.decodeFromString<T>(body)
            }
        }.getOrNull()
    }
}
