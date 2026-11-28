package ve.cleanroom.xplutotv

import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

object SubtitleTranslator {

    private val cache = LruCache<String, String>(250)

    private val defaultJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    suspend fun translateToSpanish(
        text: String,
        httpClient: OkHttpClient
    ): String = translateToSpanish(text, httpClient, defaultJson)

    suspend fun translateToSpanish(
        text: String,
        httpClient: OkHttpClient,
        jsonParser: Json
    ): String = withContext(Dispatchers.IO) {
        val trimmed = text.trim()
        if (trimmed.isBlank()) return@withContext ""

        synchronized(cache) {
            cache.get(trimmed)?.let { return@withContext it }
        }

        val result = withTimeoutOrNull(2500L) {
            runCatching {
                val encoded = URLEncoder.encode(trimmed, "UTF-8")
                val url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=es&dt=t&q=$encoded"
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0")
                    .build()

                httpClient.newCall(request).awaitCancellable().use { response ->
                    if (!response.isSuccessful) return@runCatching null
                    val body = response.body?.string().orEmpty()
                    if (body.isBlank()) return@runCatching null

                    val rootArray = jsonParser.parseToJsonElement(body).jsonArray
                    val sentencesArray = rootArray.getOrNull(0)?.jsonArray ?: return@runCatching null
                    val translatedText = sentencesArray.joinToString("") { sentence ->
                        sentence.jsonArray.getOrNull(0)?.jsonPrimitive?.content.orEmpty()
                    }.trim()

                    if (translatedText.isNotBlank()) translatedText else null
                }
            }.getOrNull()
        }

        val finalTranslation = result ?: trimmed
        synchronized(cache) {
            cache.put(trimmed, finalTranslation)
        }
        finalTranslation
    }
}
