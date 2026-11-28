package ve.cleanroom.xplutotv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolutor de emisiones en vivo oficiales de YouTube Live (/channel/{id}/live).
 * Se ejecuta exclusivamente en Dispatchers.IO desde la IP del dispositivo (Onn 4K Pro)
 * consultando /channel/{id}/live y la API InnerTube (ANDROID_TV / ANDROID / IOS / WEB)
 * para extraer hlsManifestUrl sin bloquear el hilo de UI ni el D-Pad.
 */
object YouTubeLiveResolver {

    private const val DEFAULT_INNERTUBE_KEY = "AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8"
    private const val CHROME_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val CONSENT_COOKIE = "SOCS=CAESEwgDEgk0ODE3Nzk3MjQaAmVzIAEaBgiA_LyaBg"
    private const val CACHE_TTL_MS = 8 * 60 * 1000L

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    private val canonicalVideoRegex = Regex("""<link\s+rel="canonical"\s+href="https://www\.youtube\.com/watch\?v=([A-Za-z0-9_-]{11})"""")
    private val liveVideoNearbyRegex = Regex(""""videoId":"([A-Za-z0-9_-]{11})"[^}]{0,600}"isLive(?:Now)?":true""")
    private val liveNearbyVideoRegex = Regex(""""isLive(?:Now)?":true[^}]{0,600}"videoId":"([A-Za-z0-9_-]{11})"""")
    private val apiKeyRegex = Regex(""""INNERTUBE_API_KEY":"([^"]+)"""")
    private val visitorDataRegex = Regex(""""visitorData":"([^"]+)"""")
    private val directHlsRegex = Regex(""""hlsManifestUrl":"(https:[^"]+)"""")
    private val expireSecRegex = Regex("""/expire/(\d+)""")

    private data class CachedResolution(
        val hlsManifestUrl: String,
        val videoId: String,
        val clientUsed: String,
        val expiresAtMs: Long
    )

    sealed class ResolveResult {
        data class Success(
            val hlsManifestUrl: String,
            val videoId: String,
            val clientUsed: String
        ) : ResolveResult()

        data class Failure(val message: String) : ResolveResult()
    }

    private data class InnerTubeClientProfile(
        val clientName: String,
        val clientVersion: String,
        val clientIdHeader: String,
        val userAgent: String,
        val androidSdkVersion: Int? = null,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val osName: String? = null,
        val osVersion: String? = null
    )

    private val innerTubeProfiles = listOf(
        InnerTubeClientProfile(
            clientName = "ANDROID_TV",
            clientVersion = "4.40.10",
            clientIdHeader = "85",
            userAgent = "com.google.android.youtube.tv/4.40.10 (Linux; U; Android 12)",
            androidSdkVersion = 31
        ),
        InnerTubeClientProfile(
            clientName = "ANDROID",
            clientVersion = "20.10.38",
            clientIdHeader = "3",
            userAgent = "com.google.android.youtube/20.10.38 (Linux; U; Android 14)",
            androidSdkVersion = 34
        ),
        InnerTubeClientProfile(
            clientName = "IOS",
            clientVersion = "20.10.4",
            clientIdHeader = "5",
            userAgent = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2",
            osName = "iPhone",
            osVersion = "18.3.2.22D82"
        ),
        InnerTubeClientProfile(
            clientName = "WEB",
            clientVersion = "2.20250319.01.00",
            clientIdHeader = "1",
            userAgent = CHROME_UA
        )
    )

    private val cache = ConcurrentHashMap<String, CachedResolution>()

    fun clearCacheFor(channelId: String) {
        cache.remove(channelId)
    }

    suspend fun resolveChannelLive(
        httpClient: OkHttpClient,
        jsonParser: Json,
        channelId: String,
        forceRefresh: Boolean = false
    ): ResolveResult = withContext(Dispatchers.IO) {
        val cleanId = channelId.trim()
        if (cleanId.isBlank()) {
            return@withContext ResolveResult.Failure("ID de canal de YouTube inválido")
        }

        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            cache[cleanId]?.let { cached ->
                if (now < cached.expiresAtMs) {
                    return@withContext ResolveResult.Success(
                        hlsManifestUrl = cached.hlsManifestUrl,
                        videoId = cached.videoId,
                        clientUsed = cached.clientUsed
                    )
                }
            }
        }

        val pageHtml = fetchHtmlPage(httpClient, "https://www.youtube.com/channel/$cleanId/live")
            ?: fetchHtmlPage(httpClient, "https://www.youtube.com/channel/$cleanId/streams")
            ?: return@withContext ResolveResult.Failure("Canal YouTube Live sin emisión activa o sin conexión")

        var videoId = extractLiveVideoId(pageHtml)
        if (videoId.isNullOrBlank()) {
            val streamsHtml = fetchHtmlPage(httpClient, "https://www.youtube.com/channel/$cleanId/streams")
            if (streamsHtml != null) {
                videoId = extractLiveVideoId(streamsHtml)
            }
        }

        val directHls = directHlsRegex.find(pageHtml)?.groupValues?.getOrNull(1)
            ?.let(::unescapeJsonUrl)
            ?.takeIf { it.startsWith("http") }

        if (videoId.isNullOrBlank()) {
            if (!directHls.isNullOrBlank()) {
                cacheResult(cleanId, directHls, "direct", "HTML")
                return@withContext ResolveResult.Success(directHls, "direct", "HTML")
            }
            return@withContext ResolveResult.Failure("Este canal de YouTube no tiene directo activo ahora")
        }

        val apiKey = apiKeyRegex.find(pageHtml)?.groupValues?.getOrNull(1).orEmpty()
            .ifBlank { DEFAULT_INNERTUBE_KEY }
        val visitorData = visitorDataRegex.find(pageHtml)?.groupValues?.getOrNull(1).orEmpty()

        var lastReason = ""
        for (profile in innerTubeProfiles) {
            val attempt = queryInnerTubePlayer(
                httpClient = httpClient,
                jsonParser = jsonParser,
                profile = profile,
                videoId = videoId,
                apiKey = apiKey,
                visitorData = visitorData
            )
            if (attempt.hlsUrl != null) {
                cacheResult(cleanId, attempt.hlsUrl, videoId, profile.clientName)
                return@withContext ResolveResult.Success(
                    hlsManifestUrl = attempt.hlsUrl,
                    videoId = videoId,
                    clientUsed = profile.clientName
                )
            }
            if (!attempt.reason.isNullOrBlank()) {
                lastReason = attempt.reason
            }
        }

        if (!directHls.isNullOrBlank()) {
            cacheResult(cleanId, directHls, videoId, "HTML")
            return@withContext ResolveResult.Success(directHls, videoId, "HTML")
        }

        val cleanMessage = when {
            lastReason.isNotBlank() -> "YouTube Live no disponible: $lastReason"
            else -> "YouTube Live offline o restringido en tu región"
        }
        ResolveResult.Failure(cleanMessage)
    }

    private fun extractLiveVideoId(html: String): String? {
        canonicalVideoRegex.find(html)?.groupValues?.getOrNull(1)?.let { return it }
        liveVideoNearbyRegex.find(html)?.groupValues?.getOrNull(1)?.let { return it }
        liveNearbyVideoRegex.find(html)?.groupValues?.getOrNull(1)?.let { return it }
        return null
    }

    private suspend fun fetchHtmlPage(httpClient: OkHttpClient, url: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", CHROME_UA)
                .header("Accept-Language", "es-ES,es;q=0.9,en;q=0.8")
                .header("Cookie", CONSENT_COOKIE)
                .build()
            httpClient.newCall(req).awaitCancellable().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                resp.body?.string()?.takeIf { it.isNotBlank() }
            }
        }.getOrNull()
    }

    private data class PlayerQueryAttempt(
        val hlsUrl: String? = null,
        val reason: String? = null
    )

    private suspend fun queryInnerTubePlayer(
        httpClient: OkHttpClient,
        jsonParser: Json,
        profile: InnerTubeClientProfile,
        videoId: String,
        apiKey: String,
        visitorData: String
    ): PlayerQueryAttempt {
        return runCatching {
            val payload = buildJsonObject {
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", profile.clientName)
                        put("clientVersion", profile.clientVersion)
                        put("hl", "es")
                        put("gl", "US")
                        if (visitorData.isNotBlank()) put("visitorData", visitorData)
                        profile.androidSdkVersion?.let { put("androidSdkVersion", it) }
                        profile.deviceMake?.let { put("deviceMake", it) }
                        profile.deviceModel?.let { put("deviceModel", it) }
                        profile.osName?.let { put("osName", it) }
                        profile.osVersion?.let { put("osVersion", it) }
                    }
                }
            }.toString()

            val reqBuilder = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?key=$apiKey&prettyPrint=false")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .header("Content-Type", "application/json")
                .header("User-Agent", profile.userAgent)
                .header("X-YouTube-Client-Name", profile.clientIdHeader)
                .header("X-YouTube-Client-Version", profile.clientVersion)

            if (visitorData.isNotBlank()) {
                reqBuilder.header("X-Goog-Visitor-Id", visitorData)
            }

            httpClient.newCall(reqBuilder.build()).awaitCancellable().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful || rawBody.isBlank()) {
                    return@runCatching PlayerQueryAttempt(reason = "HTTP ${resp.code}")
                }
                val root = jsonParser.parseToJsonElement(rawBody) as? JsonObject
                    ?: return@runCatching PlayerQueryAttempt()
                val streamingData = root["streamingData"] as? JsonObject
                val hlsUrl = streamingData?.get("hlsManifestUrl")?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.startsWith("http") }
                if (hlsUrl != null) {
                    return@runCatching PlayerQueryAttempt(hlsUrl = hlsUrl)
                }
                val playability = root["playabilityStatus"] as? JsonObject
                val status = playability?.get("status")?.jsonPrimitive?.contentOrNull.orEmpty()
                val reason = playability?.get("reason")?.jsonPrimitive?.contentOrNull.orEmpty()
                PlayerQueryAttempt(reason = reason.ifBlank { status.takeIf { it != "OK" } })
            }
        }.getOrElse { err ->
            PlayerQueryAttempt(reason = err.localizedMessage)
        }
    }

    private fun cacheResult(channelId: String, hlsUrl: String, videoId: String, clientUsed: String) {
        val now = System.currentTimeMillis()
        val expireSec = expireSecRegex.find(hlsUrl)?.groupValues?.getOrNull(1)?.toLongOrNull()
        val expireMs = if (expireSec != null) ((expireSec * 1000L) - 120_000L).coerceAtMost(now + CACHE_TTL_MS) else (now + CACHE_TTL_MS)
        cache[channelId] = CachedResolution(
            hlsManifestUrl = hlsUrl,
            videoId = videoId,
            clientUsed = clientUsed,
            expiresAtMs = expireMs.coerceAtLeast(now + 30_000L)
        )
    }

    private fun unescapeJsonUrl(raw: String): String {
        return raw
            .replace("\\u0026", "&")
            .replace("\\/", "/")
    }
}
