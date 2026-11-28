package ve.cleanroom.xplutotv

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Repositorio de Guía EPG real.
 * Carga dist/epg_es.json desde GitHub Raw (respaldo inmediato en assets/epg_es.json)
 * y fusiona timelines en vivo de Pluto TV convertidos a la zona horaria local del dispositivo.
 */
object EpgRepository {

    const val EPG_FILE_NAME = "epg_es.json"

    suspend fun loadBundledEpg(context: Context, jsonParser: Json): Map<String, List<EpgProgram>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val raw = context.assets.open(EPG_FILE_NAME).bufferedReader().use { it.readText() }
                jsonParser.decodeFromString<EpgCatalogResponse>(raw).channels
            }.getOrDefault(emptyMap())
        }

    suspend fun fetchRemoteEpg(
        httpClient: OkHttpClient,
        jsonParser: Json,
        forceRefresh: Boolean
    ): Map<String, List<EpgProgram>> = withContext(Dispatchers.IO) {
        runCatching {
            val cacheBust = if (forceRefresh) "?t=${System.currentTimeMillis()}" else ""
            val builder = Request.Builder()
                .url("${CatalogRepository.CATALOG_BASE_URL}/$EPG_FILE_NAME$cacheBust")
            if (forceRefresh) {
                builder.cacheControl(CacheControl.FORCE_NETWORK)
            }
            httpClient.newCall(builder.build()).awaitCancellable().use { resp ->
                if (!resp.isSuccessful) return@runCatching emptyMap()
                val body = resp.body?.string().orEmpty()
                if (body.isBlank()) return@runCatching emptyMap()
                jsonParser.decodeFromString<EpgCatalogResponse>(body).channels
            }
        }.getOrDefault(emptyMap())
    }

    fun mergeEpgMaps(
        baseMap: Map<String, List<EpgProgram>>,
        livePlutoTimelines: Map<String, List<EpgProgram>>
    ): Map<String, List<EpgProgram>> {
        if (livePlutoTimelines.isEmpty()) return baseMap
        val merged = baseMap.toMutableMap()
        livePlutoTimelines.forEach { (chId, progs) ->
            if (progs.isNotEmpty()) {
                val existing = merged[chId].orEmpty()
                val combined = (progs + existing)
                    .distinctBy { it.start to it.title }
                    .sortedBy { it.start }
                merged[chId] = combined
            }
        }
        return merged
    }

    fun resolveChannelEpg(
        channel: ChannelItem?,
        epgByChannel: Map<String, List<EpgProgram>>
    ): List<EpgProgram> {
        if (channel == null || epgByChannel.isEmpty()) return emptyList()
        return epgByChannel[channel.id]
            ?: channel.pluto_id.takeIf { it.isNotBlank() }?.let { epgByChannel["pluto-live-$it"] }
            ?: emptyList()
    }

    fun currentAndUpcoming(
        programs: List<EpgProgram>,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): Pair<EpgProgram?, List<EpgProgram>> {
        if (programs.isEmpty()) return null to emptyList()
        val current = programs.firstOrNull { nowEpochSec in it.start until it.end }
        val anchor = current?.end ?: nowEpochSec
        val upcoming = programs.filter { it.start >= anchor }.take(4)
        return current to upcoming
    }

    fun progressFraction(program: EpgProgram?, nowEpochSec: Long = System.currentTimeMillis() / 1000L): Float {
        if (program == null) return 0f
        val span = (program.end - program.start).coerceAtLeast(1L)
        return ((nowEpochSec - program.start).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }

    private val timeFormatThreadLocal = ThreadLocal.withInitial {
        SimpleDateFormat("h:mm a", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }
    }

    fun formatLocalTime(epochSec: Long): String {
        return timeFormatThreadLocal.get()?.format(Date(epochSec * 1000L)).orEmpty()
    }

    fun formatRange(program: EpgProgram): String =
        "${formatLocalTime(program.start)} - ${formatLocalTime(program.end)}"
}
