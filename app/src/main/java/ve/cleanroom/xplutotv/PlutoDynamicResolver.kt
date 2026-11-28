package ve.cleanroom.xplutotv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Resolutor dinámico de Pluto TV desde la IP real del dispositivo (Onn 4K Pro).
 * Solicita sesión viva a boot.pluto.tv/v4/start para generar URLs HLS con tokens vigentes
 * de Pluto Live TV, Pluto VOD (películas y series) y timelines EPG en vivo.
 */
object PlutoDynamicResolver {

    private const val BOOT_ENDPOINT = "https://boot.pluto.tv/v4/start"
    private const val DEFAULT_CHANNELS_HOST = "https://service-channels.clusters.pluto.tv"
    private const val DEFAULT_VOD_HOST = "https://service-vod.clusters.pluto.tv"
    private const val DEFAULT_STITCHER_HOST = "https://cfd-v4-service-channel-stitcher-use1-1.prd.pluto.tv"

    data class PlutoSession(
        val clientId: String,
        val sessionToken: String,
        val stitcherParams: String,
        val channelsServer: String,
        val vodServer: String,
        val stitcherServer: String,
        val countryCode: String,
        val clientIp: String,
        val expiresAtMs: Long
    )

    data class DynamicPlutoBundle(
        val session: PlutoSession?,
        val liveChannels: List<ChannelItem>,
        val vodMovies: List<MovieItem>,
        val vodSeries: List<SeriesIndexItem>,
        val liveUrlsByPlutoId: Map<String, String>,
        val liveEpgByChannelId: Map<String, List<EpgProgram>>
    )

    @Volatile
    private var cachedSession: PlutoSession? = null

    private val persistentClientId: String = UUID.randomUUID().toString()

    private val nonSpanishTags = Regex(
        """(?i)(?:@(?:en|eng|uk|gb|pt|br|ee|fr|de|it|ru|arab)\b|\((?:en|eng|english|pt|portuguese|português|brasil|ee|eesti|estonia|fr|french|français|de|german|deutsch|it|italian|italiano|ru|russian|arab)\))"""
    )

    private val positiveSpanishHints = Regex(
        """(?i)(?:[áéíóúñü¿¡]|\b(?:español|espanol|castellano|latino|latam|en español|cine|película|pelicula|películas|novela|telenovela|noticias|deportes|infantil|música|musica|documental|clásico|clasico|serie|series|telemundo|univision|estrella|canela|mundo|historia|misterio|crimen|comedia|terror|acción|accion|familia|cocina|viajes|naturaleza|actualidad|todo|amor|corazón|corazon|adrenalina|chavo|chespirito|acapulco|star trek|viaje a las estrellas)\b)"""
    )

    private val nonHispanicCountries = setOf("US", "GB", "UK", "CA", "AU", "NZ", "DE", "FR", "IT", "BR", "PT", "EE")

    private val sessionMutex = Mutex()
    private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val SLUG_REPLACE_REGEX = Regex("[^a-z0-9]+")
    private val QUALITY_GEO_TAGS_REGEX = Regex("""(?i)\s*[\(\[]\s*(?:2160p|1080p|720p|576p|480p|360p|geo-blocked|not\s*24/7)\s*[\)\]]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val YEAR_EXTRACT_REGEX = Regex("""\b(19[2-9]\d|20[0-2]\d)\b""")

    private val isoFormatThreadLocal = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }

    private val isoSecondsFormatThreadLocal = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }

    suspend fun ensureSession(
        httpClient: OkHttpClient,
        jsonParser: Json,
        forceRefresh: Boolean = false
    ): PlutoSession? = withContext(Dispatchers.IO) {
        sessionMutex.withLock {
            val existing = cachedSession
            if (!forceRefresh && existing != null && System.currentTimeMillis() < existing.expiresAtMs) {
                return@withLock existing
            }

            val url = "$BOOT_ENDPOINT?appName=web&appVersion=8.0.0" +
                "&deviceVersion=120.0.0&deviceModel=web&deviceMake=chrome&deviceType=web" +
                "&clientID=$persistentClientId&clientModelNumber=1.0.0&serverSideAds=false" +
                "&constraints=&drmCapabilities=widevine%3AL3"

            val root = fetchJsonObject(httpClient, jsonParser, url) ?: return@withLock existing
            val token = root["sessionToken"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (token.isBlank()) return@withLock existing

            val servers = root["servers"] as? JsonObject
            val sessionObj = root["session"] as? JsonObject
            val refreshSec = (root["refreshInSec"]?.jsonPrimitive?.intOrNull ?: 1500).coerceIn(300, 3600)

            val newSession = PlutoSession(
                clientId = persistentClientId,
                sessionToken = token,
                stitcherParams = root["stitcherParams"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                channelsServer = servers?.get("channels")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: DEFAULT_CHANNELS_HOST,
                vodServer = servers?.get("vod")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: DEFAULT_VOD_HOST,
                stitcherServer = servers?.get("stitcher")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: DEFAULT_STITCHER_HOST,
                countryCode = sessionObj?.get("countryCode")?.jsonPrimitive?.contentOrNull?.uppercase().orEmpty(),
                clientIp = sessionObj?.get("clientIP")?.jsonPrimitive?.contentOrNull.orEmpty(),
                expiresAtMs = System.currentTimeMillis() + (refreshSec * 1000L) - 60_000L
            )
            cachedSession = newSession
            newSession
        }
    }

    suspend fun fetchDynamicCatalog(
        httpClient: OkHttpClient,
        jsonParser: Json,
        forceRefresh: Boolean = false
    ): DynamicPlutoBundle = withContext(Dispatchers.IO) {
        val session = ensureSession(httpClient, jsonParser, forceRefresh)
            ?: return@withContext DynamicPlutoBundle(null, emptyList(), emptyList(), emptyList(), emptyMap(), emptyMap())

        val authHeaders = mapOf("Authorization" to "Bearer ${session.sessionToken}")
        val countryLabel = mapCountryLabel(session.countryCode)
        val requireSpanishSignal = session.countryCode in nonHispanicCountries

        val categoryNames = mutableMapOf<String, String>()
        val catRoot = fetchJsonObject(
            httpClient,
            jsonParser,
            "${session.channelsServer}/v2/guide/categories?offset=0&limit=100",
            authHeaders
        )
        catRoot?.get("data")?.jsonArray?.forEach { elem ->
            val obj = elem as? JsonObject ?: return@forEach
            val cid = obj["id"]?.jsonPrimitive?.contentOrNull ?: obj["_id"]?.jsonPrimitive?.contentOrNull
            val cname = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (!cid.isNullOrBlank() && cname.isNotBlank()) {
                categoryNames[cid] = cname
            }
        }

        val liveChannels = mutableListOf<ChannelItem>()
        val liveUrlsById = mutableMapOf<String, String>()
        val plutoIdToStableId = mutableMapOf<String, String>()

        val chRoot = fetchJsonObject(
            httpClient,
            jsonParser,
            "${session.channelsServer}/v2/guide/channels?offset=0&limit=500",
            authHeaders
        )
        chRoot?.get("data")?.jsonArray?.forEach { elem ->
            val obj = elem as? JsonObject ?: return@forEach
            val chId = obj["id"]?.jsonPrimitive?.contentOrNull ?: obj["_id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val cleanName = cleanDisplayName(obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
            if (cleanName.isBlank()) return@forEach

            val summary = obj["summary"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val catIds = (obj["categoryIDs"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
            val rawCat = obj["category"]?.jsonPrimitive?.contentOrNull
                ?: catIds.joinToString(" ") { categoryNames[it].orEmpty() }

            if (!isAllowedSpanishEntry(cleanName, rawCat, summary, requireSpanishSignal)) {
                return@forEach
            }

            val hlsPath = extractHlsPath(obj["stitched"] as? JsonObject)
                ?: "/stitch/hls/channel/$chId/master.m3u8"
            val streamUrl = buildStitcherUrl(session, hlsPath)
            val logo = extractChannelLogo(obj["images"] as? JsonArray)
            val stableId = stableSlugId(cleanName, countryLabel)

            liveUrlsById[chId] = streamUrl
            plutoIdToStableId[chId] = stableId
            liveChannels.add(
                ChannelItem(
                    id = stableId,
                    tvg_id = chId,
                    name = cleanName,
                    cat = normalizeCategory(rawCat, cleanName),
                    country = countryLabel,
                    origin = countryLabel,
                    source = "Pluto",
                    provider = "Pluto",
                    belt = "Pluto TV",
                    res = "Auto",
                    abr = true,
                    logo = logo,
                    url = streamUrl,
                    pluto_id = chId,
                    pluto_region = session.countryCode.lowercase()
                )
            )
        }

        // EPG timelines en vivo desde Pluto TV API para los canales activos
        val liveEpgMap = fetchLiveTimelines(httpClient, jsonParser, session, authHeaders, plutoIdToStableId)

        val vodMovies = mutableListOf<MovieItem>()
        val vodSeries = mutableListOf<SeriesIndexItem>()
        val seenVodIds = mutableSetOf<String>()

        val vodRoot = fetchJsonObject(
            httpClient,
            jsonParser,
            "${session.vodServer}/v4/vod/categories?includeItems=true&deviceType=web&offset=0&limit=40",
            authHeaders
        )
        vodRoot?.get("categories")?.jsonArray?.forEach { catElem ->
            val catObj = catElem as? JsonObject ?: return@forEach
            val vodCatName = catObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val items = catObj["items"] as? JsonArray ?: return@forEach

            items.forEach { itemElem ->
                val item = itemElem as? JsonObject ?: return@forEach
                val vId = item["_id"]?.jsonPrimitive?.contentOrNull ?: item["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                if (!seenVodIds.add(vId)) return@forEach

                val title = item["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (title.isBlank()) return@forEach

                val genre = item["genre"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val synopsis = item["description"]?.jsonPrimitive?.contentOrNull
                    ?: item["summary"]?.jsonPrimitive?.contentOrNull.orEmpty()

                if (!isAllowedSpanishEntry(title, "$vodCatName $genre", synopsis, requireSpanishSignal)) {
                    return@forEach
                }

                val poster = extractVodPoster(item)
                val itemType = item["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val mappedCat = normalizeVodCategory("$vodCatName $genre", title, synopsis)

                if (itemType == "movie") {
                    val hlsPath = extractHlsPath(item["stitched"] as? JsonObject) ?: return@forEach
                    val durationMs = item["duration"]?.jsonPrimitive?.intOrNull
                        ?: item["originalContentDuration"]?.jsonPrimitive?.intOrNull ?: 0
                    val durMin = if (durationMs > 0) durationMs / 60_000 else 0
                    val year = extractYearFromText(title, synopsis)
                    val finalGenre = if (year in 1920..1995) "Cine Clásico" else mappedCat
                    val streamUrl = buildStitcherUrl(session, hlsPath)
                    vodMovies.add(
                        MovieItem(
                            id = "pluto-mov-$vId",
                            title = title,
                            year = year,
                            duration = durMin,
                            duration_min = durMin,
                            genre = finalGenre,
                            cat = finalGenre,
                            country = countryLabel,
                            origin = countryLabel,
                            poster = poster,
                            synopsis = synopsis,
                            source = "Pluto TV VOD",
                            res = "720p",
                            pluto_id = vId,
                            stream_url = streamUrl,
                            url = streamUrl
                        )
                    )
                } else {
                    val finalGenre = if (mappedCat == "Entretenimiento") "Series y Novelas" else mappedCat
                    vodSeries.add(
                        SeriesIndexItem(
                            id = "pluto-ser-$vId",
                            title = title,
                            year = extractYearFromText(title, synopsis),
                            genre = finalGenre,
                            cat = finalGenre,
                            country = countryLabel,
                            origin = countryLabel,
                            poster = poster,
                            synopsis = synopsis,
                            source = "Pluto TV VOD",
                            res = "720p",
                            pluto_id = vId,
                            pluto_region = session.countryCode.lowercase()
                        )
                    )
                }
            }
        }

        DynamicPlutoBundle(
            session = session,
            liveChannels = liveChannels,
            vodMovies = vodMovies,
            vodSeries = vodSeries,
            liveUrlsByPlutoId = liveUrlsById,
            liveEpgByChannelId = liveEpgMap
        )
    }

    private suspend fun fetchLiveTimelines(
        httpClient: OkHttpClient,
        jsonParser: Json,
        session: PlutoSession,
        authHeaders: Map<String, String>,
        plutoIdToStableId: Map<String, String>
    ): Map<String, List<EpgProgram>> {
        if (plutoIdToStableId.isEmpty()) return emptyMap()
        val result = mutableMapOf<String, List<EpgProgram>>()
        val isoFmt = isoFormatThreadLocal.get() ?: SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val startStr = URLEncoder.encode(isoFmt.format(Date(System.currentTimeMillis() - 3_600_000L)), "UTF-8")

        // Consultar en lotes de 40 canales para mantener respuesta rápida
        plutoIdToStableId.keys.chunked(40).take(4).forEach { batch ->
            val idsParam = URLEncoder.encode(batch.joinToString(","), "UTF-8")
            val url = "${session.channelsServer}/v2/guide/timelines?start=$startStr&duration=360&channelIds=$idsParam"
            val root = fetchJsonObject(httpClient, jsonParser, url, authHeaders) ?: return@forEach
            val dataArr = root["data"] as? JsonArray ?: return@forEach
            dataArr.forEach { chElem ->
                val chObj = chElem as? JsonObject ?: return@forEach
                val chId = chObj["channelId"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val stableId = plutoIdToStableId[chId] ?: "pluto-live-$chId"
                val timelines = chObj["timelines"] as? JsonArray ?: return@forEach
                val progs = timelines.mapNotNull { tElem ->
                    val tObj = tElem as? JsonObject ?: return@mapNotNull null
                    val startEpoch = parseIsoUtcEpoch(tObj["start"]?.jsonPrimitive?.contentOrNull)
                    val endEpoch = parseIsoUtcEpoch(tObj["stop"]?.jsonPrimitive?.contentOrNull)
                    val title = tObj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (startEpoch <= 0L || endEpoch <= startEpoch || title.isBlank()) return@mapNotNull null
                    val epObj = tObj["episode"] as? JsonObject
                    val desc = epObj?.get("description")?.jsonPrimitive?.contentOrNull.orEmpty().take(220)
                    val cat = epObj?.get("genre")?.jsonPrimitive?.contentOrNull.orEmpty()
                    EpgProgram(start = startEpoch, end = endEpoch, title = title, desc = desc, cat = cat)
                }
                if (progs.isNotEmpty()) {
                    result[stableId] = progs
                    result["pluto-live-$chId"] = progs
                }
            }
        }
        return result
    }

    private fun parseIsoUtcEpoch(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        return runCatching {
            val clean = iso.substringBefore('.').substringBefore('Z')
            val fmt = isoSecondsFormatThreadLocal.get() ?: SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            (fmt.parse(clean)?.time ?: 0L) / 1000L
        }.getOrDefault(0L)
    }

    suspend fun fetchSeriesDetail(
        httpClient: OkHttpClient,
        jsonParser: Json,
        seriesItem: SeriesIndexItem
    ): SeriesDetailResponse? = withContext(Dispatchers.IO) {
        val plutoId = seriesItem.pluto_id.ifBlank {
            seriesItem.id.removePrefix("pluto-ser-").takeIf { seriesItem.id.startsWith("pluto-ser-") }.orEmpty()
        }
        if (plutoId.isBlank()) return@withContext null

        val session = ensureSession(httpClient, jsonParser, forceRefresh = false) ?: return@withContext null
        val authHeaders = mapOf("Authorization" to "Bearer ${session.sessionToken}")
        val detailObj = fetchJsonObject(
            httpClient,
            jsonParser,
            "${session.vodServer}/v4/vod/series/$plutoId/seasons?offset=0&limit=100",
            authHeaders
        ) ?: return@withContext null

        val seasonsList = mutableListOf<SeasonItem>()
        val seasonsArray = detailObj["seasons"] as? JsonArray ?: JsonArray(emptyList())
        seasonsArray.forEachIndexed { idx, sElem ->
            val sObj = sElem as? JsonObject ?: return@forEachIndexed
            val seasonNumber = sObj["number"]?.jsonPrimitive?.intOrNull ?: (idx + 1)
            val epArray = sObj["episodes"] as? JsonArray ?: return@forEachIndexed
            val episodes = mutableListOf<EpisodeItem>()
            epArray.forEachIndexed { eIdx, eElem ->
                val eObj = eElem as? JsonObject ?: return@forEachIndexed
                val epId = eObj["_id"]?.jsonPrimitive?.contentOrNull ?: "${plutoId}-s$seasonNumber-e${eIdx + 1}"
                val epNum = eObj["number"]?.jsonPrimitive?.intOrNull ?: (eIdx + 1)
                val epTitle = eObj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    .ifBlank { "Episodio $epNum" }
                val hlsPath = extractHlsPath(eObj["stitched"] as? JsonObject) ?: return@forEachIndexed
                val epUrl = buildStitcherUrl(session, hlsPath)
                episodes.add(
                    EpisodeItem(
                        id = epId,
                        num = epNum,
                        title = epTitle,
                        url = epUrl,
                        stream_url = epUrl
                    )
                )
            }
            if (episodes.isNotEmpty()) {
                seasonsList.add(SeasonItem(season = seasonNumber, episodes = episodes))
            }
        }

        val synopsis = detailObj["description"]?.jsonPrimitive?.contentOrNull
            ?: detailObj["summary"]?.jsonPrimitive?.contentOrNull
            ?: seriesItem.synopsis

        SeriesDetailResponse(
            id = seriesItem.id,
            title = seriesItem.title,
            origin = seriesItem.effectiveCountry,
            synopsis = synopsis,
            poster = seriesItem.poster,
            seasons = seasonsList
        )
    }

    private fun stableSlugId(name: String, country: String): String {
        fun slug(s: String): String {
            val dec = Normalizer.normalize(s, Normalizer.Form.NFD)
            return dec.replace(DIACRITICS_REGEX, "")
                .lowercase()
                .replace(SLUG_REPLACE_REGEX, "-")
                .trim('-')
                .ifBlank { "item" }
        }
        return "tv-${slug(name)}-${slug(country)}"
    }

    private fun cleanDisplayName(raw: String): String {
        return raw
            .replace(QUALITY_GEO_TAGS_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    private fun buildStitcherUrl(session: PlutoSession, hlsPath: String): String {
        val cleanPath = if (hlsPath.startsWith("/")) hlsPath else "/$hlsPath"
        val base = session.stitcherServer.trimEnd('/')
        val params = session.stitcherParams
        val separator = if (params.isNotBlank()) "&" else ""
        return "$base/v2$cleanPath?$params${separator}jwt=${session.sessionToken}&masterJWTPassthrough=true"
    }

    private fun extractHlsPath(stitched: JsonObject?): String? {
        val paths = stitched?.get("paths") as? JsonArray ?: return null
        for (elem in paths) {
            val obj = elem as? JsonObject ?: continue
            if (obj["type"]?.jsonPrimitive?.contentOrNull == "hls") {
                val p = obj["path"]?.jsonPrimitive?.contentOrNull
                if (!p.isNullOrBlank()) return p
            }
        }
        return null
    }

    private fun extractChannelLogo(images: JsonArray?): String {
        if (images == null) return ""
        var fallback = ""
        for (elem in images) {
            val obj = elem as? JsonObject ?: continue
            val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
            val url = obj["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (url.isBlank()) continue
            if ("colorlogo" in type || "logo" in type) return url
            if (fallback.isBlank()) fallback = url
        }
        return fallback
    }

    private fun extractVodPoster(item: JsonObject): String {
        val covers = item["covers"] as? JsonArray
        if (covers != null) {
            for (c in covers) {
                val url = (c as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull
                if (!url.isNullOrBlank()) return url
            }
        }
        val featured = (item["featuredImage"] as? JsonObject)?.get("path")?.jsonPrimitive?.contentOrNull
        if (!featured.isNullOrBlank()) return featured
        val poster169 = (item["poster16_9"] as? JsonObject)?.get("path")?.jsonPrimitive?.contentOrNull
        return poster169.orEmpty()
    }

    private fun isAllowedSpanishEntry(
        title: String,
        category: String,
        synopsis: String,
        requireSpanishSignal: Boolean
    ): Boolean {
        val combined = "$title $category"
        if (nonSpanishTags.containsMatchIn(combined) &&
            !combined.contains("español", ignoreCase = true) &&
            !combined.contains("latino", ignoreCase = true)
        ) {
            return false
        }
        if (!requireSpanishSignal) return true
        return positiveSpanishHints.containsMatchIn("$title $category ${synopsis.take(120)}")
    }

    private fun mapCountryLabel(countryCode: String): String = when (countryCode.uppercase()) {
        "VE" -> "Venezuela"
        "ES" -> "España"
        "MX" -> "México"
        "AR" -> "Argentina"
        "CO" -> "Colombia"
        "CL" -> "Chile"
        "US" -> "EE.UU. Latino"
        else -> "Otros"
    }

    private fun normalizeCategory(rawCat: String, title: String): String {
        val text = "$rawCat $title".lowercase()
        return when {
            listOf("noticia", "news", "actualidad", "24h").any { it in text } -> "Noticias"
            listOf("deporte", "sport", "fútbol", "futbol", "motor", "lucha", "boxeo").any { it in text } -> "Deportes"
            listOf("infantil", "kids", "niños", "anime", "nick", "junior").any { it in text } -> "Infantil"
            listOf("música", "musica", "music", "mtv", "hits").any { it in text } -> "Música"
            listOf("documental", "historia", "ciencia", "naturaleza", "cultura", "viajes").any { it in text } -> "Documentales"
            listOf("clásico", "clasico", "classic", "retro", "vintage", "western", "cine de oro").any { it in text } -> "Cine Clásico"
            listOf("cine", "movie", "película", "pelicula", "acción", "accion", "terror", "scifi", "drama", "thriller").any { it in text } -> "Cine"
            listOf("serie", "novela", "telenovela", "policiaca", "crimen", "misterio", "reality", "comedia", "star trek").any { it in text } -> "Series y Novelas"
            else -> "Entretenimiento"
        }
    }

    private fun normalizeVodCategory(rawCat: String, title: String, synopsis: String): String {
        val cat = normalizeCategory(rawCat, "$title $synopsis")
        return if (cat == "Entretenimiento") "Cine" else cat
    }

    private fun extractYearFromText(title: String, synopsis: String): Int {
        val m = YEAR_EXTRACT_REGEX.find("$title $synopsis")
        return m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
    }

    private suspend fun fetchJsonObject(
        httpClient: OkHttpClient,
        jsonParser: Json,
        url: String,
        extraHeaders: Map<String, String> = emptyMap()
    ): JsonObject? {
        return runCatching {
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36")
            extraHeaders.forEach { (k, v) -> builder.header(k, v) }
            httpClient.newCall(builder.build()).awaitCancellable().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return null
                jsonParser.parseToJsonElement(body) as? JsonObject
            }
        }.getOrNull()
    }
}
