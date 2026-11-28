package ve.cleanroom.xplutotv

import kotlinx.serialization.Serializable

@Serializable
data class CatalogManifest(
    val updated: Long = 0L,
    val version: String = "2.2.0",
    val channels_count: Int = 0,
    val curated_count: Int = 0,
    val channels_with_backups_count: Int = 0,
    val youtube_live_count: Int = 0,
    val curated_file: String = "live_es_curated.json",
    val epg_file: String = "epg_es.json",
    val epg_channels_count: Int = 0,
    val epg_coverage_pct: Double = 0.0,
    val channels_raw_count: Int = 0,
    val channels_filtered_count: Int = 0,
    val v1_rescued_count: Int = 0,
    val v1_protected_in_curated: Int = 0,
    val movies_count: Int = 0,
    val series_count: Int = 0,
    val source_counts: Map<String, Int> = emptyMap(),
    val belt_counts: Map<String, Int> = emptyMap(),
    val country_counts: Map<String, Int> = emptyMap(),
    val category_counts: Map<String, Int> = emptyMap(),
    val res_counts: Map<String, Int> = emptyMap()
)

@Serializable
data class BackupStreamItem(
    val url: String,
    val res: String = "Auto",
    val source: String = "FTA"
)

@Serializable
data class LiveCatalogResponse(val channels: List<ChannelItem> = emptyList())

@Serializable
data class ChannelItem(
    val id: String,
    val tvg_id: String = "",
    val name: String,
    val cat: String,
    val country: String = "",
    val origin: String = "",
    val source: String = "",
    val provider: String = "",
    val belt: String = "",
    val res: String = "Auto",
    val abr: Boolean = false,
    val logo: String = "",
    val url: String,
    val stream_type: String = "",
    val yt_channel_id: String = "",
    val backup_urls: List<BackupStreamItem> = emptyList(),
    val pluto_id: String = "",
    val pluto_region: String = "",
    val protected_v1: Boolean = false
) {
    val effectiveCountry: String
        get() = country.ifBlank { origin }.ifBlank { "Otros" }

    val effectiveSource: String
        get() = source.ifBlank { provider }.ifBlank { "FTA" }

    val effectiveBelt: String
        get() = belt.ifBlank { effectiveSource }

    val isYouTubeLive: Boolean
        get() = stream_type == "youtube_live" || yt_channel_id.isNotBlank()
}

@Serializable
data class EpgCatalogResponse(
    val updated: Long = 0L,
    val channels: Map<String, List<EpgProgram>> = emptyMap()
)

@Serializable
data class EpgProgram(
    val start: Long,
    val end: Long,
    val title: String,
    val desc: String = "",
    val cat: String = ""
)

@Serializable
data class MoviesCatalogResponse(val movies: List<MovieItem> = emptyList())

@Serializable
data class MovieItem(
    val id: String,
    val title: String,
    val year: Int = 0,
    val duration: Int = 0,
    val duration_min: Int = 0,
    val genre: String = "",
    val cat: String = "",
    val country: String = "",
    val origin: String = "",
    val poster: String = "",
    val synopsis: String = "",
    val source: String = "Archive.org",
    val res: String = "Auto",
    val pluto_id: String = "",
    val stream_url: String = "",
    val url: String = ""
) {
    val effectiveUrl: String
        get() = stream_url.ifBlank { url }

    val effectiveGenre: String
        get() = genre.ifBlank { cat }.ifBlank { "Cine" }

    val effectiveCountry: String
        get() = country.ifBlank { origin }.ifBlank { "Otros" }

    val effectiveDuration: Int
        get() = if (duration > 0) duration else duration_min
}

@Serializable
data class SeriesCatalogResponse(val series: List<SeriesIndexItem> = emptyList())

@Serializable
data class SeriesIndexItem(
    val id: String,
    val title: String,
    val year: Int = 0,
    val duration: Int = 0,
    val genre: String = "",
    val cat: String = "",
    val country: String = "",
    val origin: String = "",
    val poster: String = "",
    val synopsis: String = "",
    val source: String = "Archive.org",
    val res: String = "Auto",
    val detail_url: String = "",
    val pluto_id: String = "",
    val pluto_region: String = "",
    val episodes: List<EpisodeItem> = emptyList(),
    val seasons: List<SeasonItem> = emptyList()
) {
    val effectiveGenre: String
        get() = genre.ifBlank { cat }.ifBlank { "Series y Novelas" }

    val effectiveCountry: String
        get() = country.ifBlank { origin }.ifBlank { "Otros" }

    val effectiveSeasons: List<SeasonItem>
        get() = when {
            seasons.isNotEmpty() -> seasons
            episodes.isNotEmpty() -> listOf(SeasonItem(season = 1, episodes = episodes))
            else -> emptyList()
        }
}

@Serializable
data class SeriesDetailResponse(
    val id: String,
    val title: String,
    val origin: String = "",
    val synopsis: String = "",
    val poster: String = "",
    val seasons: List<SeasonItem> = emptyList()
)

@Serializable
data class SeasonItem(
    val season: Int,
    val episodes: List<EpisodeItem> = emptyList()
)

@Serializable
data class EpisodeItem(
    val id: String,
    val num: Int,
    val title: String,
    val url: String = "",
    val stream_url: String = "",
    val synopsis: String = ""
) {
    val effectiveUrl: String
        get() = stream_url.ifBlank { url }
}

data class SeriesEpisodeEntry(
    val seriesId: String,
    val seriesTitle: String,
    val seriesOrigin: String,
    val seriesSynopsis: String,
    val seriesPoster: String,
    val seasonNumber: Int,
    val episode: EpisodeItem
)

enum class MainTab(val title: String, val icon: String) {
    SEARCH("Buscar", "🔍"),
    FAVORITES("Favoritos", "★"),
    RECENTS("Recientes", "🕒"),
    LIVE("TV en Vivo", "📺"),
    MOVIES("Películas VOD", "🎬"),
    SERIES("Series VOD", "🎞️"),
    REFRESH("Actualizar", "🔄"),
    STATUS("Estado", "📊")
}

data class CatalogSnapshot(
    val channels: List<ChannelItem> = emptyList(),
    val movies: List<MovieItem> = emptyList(),
    val series: List<SeriesIndexItem> = emptyList(),
    val epgByChannel: Map<String, List<EpgProgram>> = emptyMap(),
    val epgCoveragePct: Double = 0.0,
    val v1RescuedCount: Int = 0,
    val sourceLabel: String = "Lista curada",
    val curatedCount: Int = 0,
    val plutoSessionActive: Boolean = false,
    val plutoRegionCode: String = "",
    val plutoClientIp: String = "",
    val lastUpdatedEpochSec: Long = 0L
)

object CatalogConstants {
    val COUNTRY_FILTERS = listOf(
        "TODOS",
        "Venezuela",
        "España",
        "México",
        "Argentina",
        "Colombia",
        "Chile",
        "EE.UU. Latino",
        "Otros"
    )

    val CATEGORY_ORDER = listOf(
        "Todas",
        "★ Favoritos",
        "Cine Clásico",
        "Cine",
        "Series y Novelas",
        "Noticias",
        "Entretenimiento",
        "Deportes",
        "Documentales",
        "Infantil",
        "Música"
    )
}
