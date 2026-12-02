package ve.cleanroom.xplutotv

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Process
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import kotlin.math.roundToInt

enum class PlaybackUiState {
    IDLE,
    BUFFERING,
    READY,
    RECONNECTING,
    ERROR
}

enum class PlayerEngineMode(val title: String, val badge: String) {
    ENGINE_1_HW("Reproductor 1 — Hardware", "R1"),
    ENGINE_2_COMPAT("Reproductor 2 — Compatibilidad", "R2")
}

data class ActivePlayerBundle(
    val player: ExoPlayer,
    val trackSelector: DefaultTrackSelector,
    val engineModeRef: AtomicReference<PlayerEngineMode>
)

@OptIn(UnstableApi::class)
private class HotEngineMediaCodecSelector(
    private val modeRef: AtomicReference<PlayerEngineMode>
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean
    ): MutableList<MediaCodecInfo> {
        val defaults = MediaCodecSelector.DEFAULT.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder
        )
        if (modeRef.get() == PlayerEngineMode.ENGINE_1_HW) {
            return defaults
        }
        val softwareOnlyList = defaults.filter { info ->
            info.softwareOnly ||
                info.name.startsWith("c2.android.", ignoreCase = true) ||
                info.name.startsWith("OMX.google.", ignoreCase = true)
        }
        return if (softwareOnlyList.isNotEmpty()) softwareOnlyList.toMutableList() else defaults
    }
}

@OptIn(UnstableApi::class)
private class ExponentialBackoffLoadErrorPolicy : DefaultLoadErrorHandlingPolicy(3) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val ex = loadErrorInfo.exception
        if (ex is HttpDataSource.InvalidResponseCodeException && ex.responseCode in listOf(403, 404, 410)) {
            return C.TIME_UNSET
        }
        return when (loadErrorInfo.errorCount) {
            1 -> 1_000L
            2 -> 2_000L
            3 -> 4_000L
            else -> C.TIME_UNSET
        }
    }

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = 3
}

@OptIn(UnstableApi::class)
private class SharedOkHttpDataSourceFactory(
    private val okHttpClient: OkHttpClient,
    private val userAgent: String
) : HttpDataSource.Factory {
    private val defaultRequestProperties = HttpDataSource.RequestProperties()

    override fun createDataSource(): HttpDataSource =
        SharedOkHttpDataSource(okHttpClient, userAgent, defaultRequestProperties)

    override fun setDefaultRequestProperties(defaultRequestProperties: MutableMap<String, String>): HttpDataSource.Factory {
        this.defaultRequestProperties.clearAndSet(defaultRequestProperties)
        return this
    }
}

@OptIn(UnstableApi::class)
private class SharedOkHttpDataSource(
    private val okHttpClient: OkHttpClient,
    private val userAgent: String,
    private val defaultRequestProperties: HttpDataSource.RequestProperties?
) : BaseDataSource(true), HttpDataSource {
    private val requestProperties = HttpDataSource.RequestProperties()
    private var dataSpec: DataSpec? = null
    private var response: Response? = null
    private var responseByteStream: InputStream? = null
    private var opened = false
    private var bytesToRead = 0L
    private var bytesRead = 0L
    private var currentUri: Uri? = null

    override fun setRequestProperty(name: String, value: String) {
        requestProperties.set(name, value)
    }

    override fun clearRequestProperty(name: String) {
        requestProperties.remove(name)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    override fun getResponseCode(): Int {
        val code = response?.code ?: -1
        return if (opened && code > 0) code else -1
    }

    override fun getResponseHeaders(): MutableMap<String, MutableList<String>> {
        val map = mutableMapOf<String, MutableList<String>>()
        response?.headers?.toMultimap()?.forEach { (k, v) ->
            map[k] = v.toMutableList()
        }
        return map
    }

    override fun getUri(): Uri? = currentUri

    override fun open(dataSpec: DataSpec): Long {
        this.dataSpec = dataSpec
        bytesRead = 0L
        bytesToRead = 0L
        transferInitializing(dataSpec)

        val builder = Request.Builder().url(dataSpec.uri.toString())
        defaultRequestProperties?.getSnapshot()?.forEach { (k, v) -> builder.header(k, v) }
        requestProperties.getSnapshot().forEach { (k, v) -> builder.header(k, v) }
        dataSpec.httpRequestHeaders.forEach { (k, v) -> builder.header(k, v) }
        builder.header("User-Agent", userAgent)

        val rangeHeader = HttpUtil.buildRangeRequestHeader(dataSpec.position, dataSpec.length)
        if (!rangeHeader.isNullOrBlank()) {
            builder.header("Range", rangeHeader)
        }

        val bodyBytes = dataSpec.httpBody
        when (dataSpec.httpMethod) {
            DataSpec.HTTP_METHOD_POST -> builder.post((bodyBytes ?: ByteArray(0)).toRequestBody(null))
            DataSpec.HTTP_METHOD_HEAD -> builder.head()
            else -> builder.get()
        }

        val resp = try {
            okHttpClient.newCall(builder.build()).execute()
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        response = resp
        currentUri = Uri.parse(resp.request.url.toString())
        val code = resp.code
        val respBody = resp.body
        if (!resp.isSuccessful) {
            val errorBytes = runCatching { respBody?.bytes() }.getOrNull() ?: ByteArray(0)
            val headers = resp.headers.toMultimap()
            closeConnectionQuietly()
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                resp.message,
                null,
                headers,
                dataSpec,
                errorBytes
            )
        }

        responseByteStream = respBody?.byteStream()
        opened = true
        transferStarted(dataSpec)

        val contentLength = respBody?.contentLength() ?: -1L
        bytesToRead = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else if (contentLength >= 0L) {
            contentLength
        } else {
            C.LENGTH_UNSET.toLong()
        }
        return bytesToRead
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesToRead != C.LENGTH_UNSET.toLong()) {
            val remaining = bytesToRead - bytesRead
            if (remaining <= 0L) return C.RESULT_END_OF_INPUT
            val readLen = min(length.toLong(), remaining).toInt()
            return readInternal(buffer, offset, readLen)
        }
        return readInternal(buffer, offset, length)
    }

    private fun readInternal(buffer: ByteArray, offset: Int, readLength: Int): Int {
        val stream = responseByteStream ?: throw EOFException()
        val read = try {
            stream.read(buffer, offset, readLength)
        } catch (e: IOException) {
            val spec = dataSpec ?: DataSpec(Uri.EMPTY)
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                spec,
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }
        if (read == -1) return C.RESULT_END_OF_INPUT
        bytesRead += read
        bytesTransferred(read)
        return read
    }

    override fun close() {
        try {
            closeConnectionQuietly()
        } finally {
            if (opened) {
                opened = false
                transferEnded()
            }
            dataSpec = null
            currentUri = null
        }
    }

    private fun closeConnectionQuietly() {
        runCatching { responseByteStream?.close() }
        responseByteStream = null
        runCatching { response?.close() }
        response = null
    }
}

data class VideoQualityOption(
    val heightPx: Int,
    val label: String,
    val bitrateKbps: Int
)

data class TrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val language: String,
    val isSelected: Boolean
)

data class StreamSourceCandidate(
    val url: String,
    val res: String = "Auto",
    val source: String = "FTA",
    val isYouTubeLive: Boolean = false,
    val ytChannelId: String = ""
)

data class PlayerTelemetry(
    val liveResolution: String = "Auto",
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val abrChanged: Boolean = false,
    val videoCodec: String = "",
    val audioCodec: String = "",
    val rxSpeedText: String = "0.0 Mbps",
    val rxBps: Long = 0L,
    val estimatedBandwidthMbps: String = "0.0 Mbps",
    val reconnectAttempt: Int = 0,
    val videoQualities: List<VideoQualityOption> = emptyList(),
    val audioTracks: List<TrackOption> = emptyList(),
    val subtitleTracks: List<TrackOption> = emptyList(),
    val selectedQualityHeight: Int = 0,
    val engineMode: PlayerEngineMode = PlayerEngineMode.ENGINE_1_HW,
    val playbackSpeed: Float = 1.0f,
    val isTranslateCcActive: Boolean = false,
    val translatedSubText: String = ""
)

private class SyncAudioFocusHelper(
    context: Context,
    private val onFocusChange: (Int) -> Unit
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val afChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        onFocusChange(focusChange)
    }
    private var focusRequest: AudioFocusRequest? = null

    fun request(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setOnAudioFocusChangeListener(afChangeListener)
                .build()
                .also { focusRequest = it }
            audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                afChangeListener,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    fun abandon() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        } else {
            @Suppress("DEPRECATION")
            runCatching { audioManager.abandonAudioFocus(afChangeListener) }
        }
    }
}

class ManagedPlayerController @OptIn(UnstableApi::class) constructor(
    val exoPlayer: ExoPlayer,
    private val trackSelector: DefaultTrackSelector,
    private val engineModeRef: AtomicReference<PlayerEngineMode>,
    val isTranslateCcActive: Boolean,
    private val onQualitySelectionChanged: (Int) -> Unit,
    private val onEngineSwitchRequested: (PlayerEngineMode) -> Unit,
    private val onPlaybackSpeedChanged: (Float) -> Unit,
    private val onTranslateCcToggled: (Boolean) -> Unit,
    private val onDecodersReleaseRequested: () -> Unit,
    private val onReleaseRequested: () -> Unit
) {
    val engineMode: PlayerEngineMode
        get() = engineModeRef.get()

    private var boundPlayerView: WeakReference<PlayerView>? = null

    fun bindPlayerView(view: PlayerView?) {
        if (view == null) {
            boundPlayerView?.get()?.let { pv ->
                pv.player = null
                pv.keepScreenOn = false
            }
            boundPlayerView = null
        } else {
            boundPlayerView = WeakReference(view)
            if (view.player !== exoPlayer) {
                view.player = exoPlayer
            }
            view.keepScreenOn = true
            view.subtitleView?.visibility = if (isTranslateCcActive) android.view.View.GONE else android.view.View.VISIBLE
        }
    }

    fun unlinkPlayerView() {
        boundPlayerView?.get()?.let { pv ->
            pv.player = null
            pv.keepScreenOn = false
        }
        boundPlayerView = null
    }

    fun switchEngine(mode: PlayerEngineMode) {
        onEngineSwitchRequested(mode)
    }

    fun setPlaybackSpeed(speed: Float) {
        exoPlayer.setPlaybackParameters(PlaybackParameters(speed))
        onPlaybackSpeedChanged(speed)
    }

    fun setTranslateCcEnabled(enabled: Boolean) {
        boundPlayerView?.get()?.subtitleView?.visibility = if (enabled) android.view.View.GONE else android.view.View.VISIBLE
        onTranslateCcToggled(enabled)
    }

    @OptIn(UnstableApi::class)
    fun selectVideoQuality(heightPx: Int) {
        val builder = trackSelector.buildUponParameters()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        if (heightPx <= 0) {
            builder.clearVideoSizeConstraints()
                .setMaxVideoBitrate(Int.MAX_VALUE)
        } else {
            val tracks = exoPlayer.currentTracks
            var appliedOverride = false
            for (g in tracks.groups) {
                if (g.type == C.TRACK_TYPE_VIDEO) {
                    val matchingIndices = mutableListOf<Int>()
                    for (i in 0 until g.length) {
                        if (g.isTrackSupported(i) && g.getTrackFormat(i).height == heightPx) {
                            matchingIndices.add(i)
                        }
                    }
                    if (matchingIndices.isNotEmpty()) {
                        builder.setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, matchingIndices))
                        appliedOverride = true
                        break
                    }
                }
            }
            if (!appliedOverride) {
                builder.setMaxVideoSize(Int.MAX_VALUE, heightPx)
            }
        }
        trackSelector.setParameters(builder.build())
        onQualitySelectionChanged(heightPx)
    }

    @OptIn(UnstableApi::class)
    fun selectAudioTrack(option: TrackOption) {
        val group = exoPlayer.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        val params = trackSelector.buildUponParameters()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            .build()
        trackSelector.setParameters(params)
    }

    @OptIn(UnstableApi::class)
    fun auditAndSelectAudioTrack(context: Context): String {
        val audioOptions = extractTrackOptions(exoPlayer.currentTracks, C.TRACK_TYPE_AUDIO)
        if (audioOptions.size <= 1) {
            val single = audioOptions.firstOrNull()
            val langLabel = when {
                single == null -> "Español"
                single.language.lowercase() in setOf("es", "spa", "esp", "es-419", "es-es", "und") -> "Español"
                else -> single.label
            }
            val msg = "Audio: $langLabel (Única pista disponible)"
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            return msg
        }
        val curIdx = audioOptions.indexOfFirst { it.isSelected }
        val next = audioOptions[(curIdx + 1).coerceAtLeast(0) % audioOptions.size]
        selectAudioTrack(next)
        val msg = "Audio cambiado a: ${next.label} (${next.language})"
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        return msg
    }

    @OptIn(UnstableApi::class)
    fun selectSubtitleTrack(option: TrackOption?) {
        val builder = trackSelector.buildUponParameters()
        if (option == null) {
            builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            val group = exoPlayer.currentTracks.groups.getOrNull(option.groupIndex) ?: return
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
        }
        trackSelector.setParameters(builder.build())
    }

    fun releaseDecodersForCatalogReturn() {
        unlinkPlayerView()
        onDecodersReleaseRequested()
    }

    fun releaseNow() {
        unlinkPlayerView()
        onReleaseRequested()
    }
}

fun heightToResBadge(height: Int): String = when {
    height >= 2160 -> "2160p"
    height >= 1080 -> "1080p"
    height >= 720 -> "720p"
    height >= 576 -> "576p"
    height >= 480 -> "480p"
    height > 0 -> "360p"
    else -> "Auto"
}

@OptIn(UnstableApi::class)
private fun createActivePlayerBundle(
    context: Context,
    initialMode: PlayerEngineMode,
    bandwidthMeter: DefaultBandwidthMeter
): ActivePlayerBundle {
    val appContext = context.applicationContext
    val isLowRam = AppRuntimeResources.isLowRamDevice(appContext)
    val engineModeRef = AtomicReference(initialMode)

    val adaptiveFactory = AdaptiveTrackSelection.Factory(
        4_000,
        15_000,
        15_000,
        0.75f
    )
    val trackSelector = DefaultTrackSelector(appContext, adaptiveFactory).apply {
        parameters = buildUponParameters()
            .setPreferredAudioLanguages("es", "es-419", "es-ES", "spa")
            .setPreferredTextLanguages("es", "es-419", "es-ES", "spa")
            .setSelectUndeterminedTextLanguage(true)
            .setAllowAudioMixedMimeTypeAdaptiveness(true)
            .setAllowVideoMixedMimeTypeAdaptiveness(true)
            .setMaxVideoBitrate(Int.MAX_VALUE)
            .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
            .build()
    }

    // Calibración solicitada v2.5: enlaces internacionales + 1 GB RAM + backBuffer 15s en RAM
    val minBufferMs = 15_000
    val maxBufferMs = 35_000
    val bufferForPlaybackMs = 2_500
    val bufferForPlaybackAfterRebufferMs = 4_000
    val targetBufferBytes = if (isLowRam) 24 * 1024 * 1024 else DefaultLoadControl.DEFAULT_TARGET_BUFFER_BYTES

    val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            minBufferMs,
            maxBufferMs,
            bufferForPlaybackMs,
            bufferForPlaybackAfterRebufferMs
        )
        .setBackBuffer(15_000, true)
        .setTargetBufferBytes(targetBufferBytes)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    val okHttpFactory = SharedOkHttpDataSourceFactory(
        okHttpClient = AppRuntimeResources.getOkHttpClient(),
        userAgent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    )

    val mediaSourceFactory = DefaultMediaSourceFactory(appContext)
        .setDataSourceFactory(okHttpFactory)
        .setLoadErrorHandlingPolicy(ExponentialBackoffLoadErrorPolicy())

    val renderersFactory = DefaultRenderersFactory(appContext).apply {
        setEnableDecoderFallback(true)
        setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
        setMediaCodecSelector(HotEngineMediaCodecSelector(engineModeRef))
    }

    val player = ExoPlayer.Builder(appContext)
        .setRenderersFactory(renderersFactory)
        .setTrackSelector(trackSelector)
        .setLoadControl(loadControl)
        .setBandwidthMeter(bandwidthMeter)
        .setMediaSourceFactory(mediaSourceFactory)
        .setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
        .build().apply {
            playWhenReady = true
        }

    return ActivePlayerBundle(
        player = player,
        trackSelector = trackSelector,
        engineModeRef = engineModeRef
    )
}

@OptIn(UnstableApi::class)
@Composable
fun rememberManagedExoPlayer(
    streamUrl: String?,
    streamId: String?,
    streamSeekPositionMs: Long = -1L,
    playlistEntries: List<SeriesEpisodeEntry> = emptyList(),
    playlistStartIndex: Int = -1,
    playlistLoadSeq: Int = 0,
    hasNextBackupSource: Boolean = false,
    onPlaylistIndexChanged: (Int) -> Unit = {},
    onRequestNextBackupSource: (reason: String) -> Boolean = { false },
    onResolutionDetected: (stableId: String, resolution: String) -> Unit
): Triple<ManagedPlayerController, PlaybackUiState, PlayerTelemetry> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val prefs = remember { context.getSharedPreferences("xpluto_prefs", Context.MODE_PRIVATE) }
    var currentEngineMode by remember {
        val savedMode = prefs.getString("player_engine_mode", PlayerEngineMode.ENGINE_1_HW.name)
        mutableStateOf(if (savedMode == PlayerEngineMode.ENGINE_2_COMPAT.name) PlayerEngineMode.ENGINE_2_COMPAT else PlayerEngineMode.ENGINE_1_HW)
    }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var isTranslateCcActive by remember { mutableStateOf(prefs.getBoolean("translate_cc_active", false)) }
    var currentTranslatedSub by remember { mutableStateOf("") }

    var playbackState by remember { mutableStateOf(PlaybackUiState.IDLE) }
    var telemetry by remember {
        mutableStateOf(
            PlayerTelemetry(
                engineMode = currentEngineMode,
                playbackSpeed = 1.0f,
                isTranslateCcActive = isTranslateCcActive
            )
        )
    }
    var selectedQualityHeight by remember { mutableIntStateOf(0) }
    val isForegroundActive = remember { AtomicBoolean(true) }
    val isReleased = remember { AtomicBoolean(false) }
    var resumeGeneration by remember { mutableIntStateOf(0) }

    val latestStreamUrl by rememberUpdatedState(streamUrl)
    val latestStreamId by rememberUpdatedState(streamId)
    val latestSeekPositionMs by rememberUpdatedState(streamSeekPositionMs)
    val latestHasNextBackup by rememberUpdatedState(hasNextBackupSource)
    val latestOnRequestNextBackup by rememberUpdatedState(onRequestNextBackupSource)
    val latestOnResDetected by rememberUpdatedState(onResolutionDetected)
    val latestOnPlaylistIndexChanged by rememberUpdatedState(onPlaylistIndexChanged)
    var lastLoadedPlaylistSeq by remember { mutableIntStateOf(-1) }

    val bandwidthMeter = remember {
        DefaultBandwidthMeter.Builder(context)
            .setResetOnNetworkTypeChange(true)
            .build()
    }

    var watchdogJob by remember { mutableStateOf<Job?>(null) }
    var stallWatchdogJob by remember { mutableStateOf<Job?>(null) }
    var reconnectAttempt by remember { mutableIntStateOf(0) }

    val activeBundleState = remember {
        mutableStateOf(createActivePlayerBundle(context, currentEngineMode, bandwidthMeter))
    }
    val currentBundle = activeBundleState.value

    val audioFocusHelper = remember {
        SyncAudioFocusHelper(context.applicationContext) { focusChange ->
            val p = activeBundleState.value.player
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    isForegroundActive.set(false)
                    watchdogJob?.cancel()
                    stallWatchdogJob?.cancel()
                    p.playWhenReady = false
                    p.volume = 0f
                    p.stop()
                    p.clearMediaItems()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    p.playWhenReady = false
                    p.pause()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    p.volume = 0.2f
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    if (isForegroundActive.get() && !isReleased.get()) {
                        p.volume = 1.0f
                    }
                }
            }
        }
    }

    val controller = remember(currentBundle, currentEngineMode, isTranslateCcActive) {
        ManagedPlayerController(
            exoPlayer = currentBundle.player,
            trackSelector = currentBundle.trackSelector,
            engineModeRef = currentBundle.engineModeRef,
            isTranslateCcActive = isTranslateCcActive,
            onQualitySelectionChanged = { newH ->
                selectedQualityHeight = newH
                telemetry = telemetry.copy(selectedQualityHeight = newH)
            },
            onEngineSwitchRequested = { newMode ->
                if (newMode != currentEngineMode) {
                    currentEngineMode = newMode
                    currentBundle.engineModeRef.set(newMode)
                    prefs.edit().putString("player_engine_mode", newMode.name).apply()
                    telemetry = telemetry.copy(engineMode = newMode)
                    // Conmutación en caliente sin destruir ExoPlayer ni los sockets HTTP/OkHttp
                    scope.launch {
                        val p = currentBundle.player
                        val resumePos = if (!p.isCurrentMediaItemLive && p.currentPosition > 0L) p.currentPosition else C.TIME_UNSET
                        runCatching {
                            currentBundle.trackSelector.setParameters(
                                currentBundle.trackSelector.buildUponParameters()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                                    .build()
                            )
                        }
                        delay(60L)
                        runCatching {
                            currentBundle.trackSelector.setParameters(
                                currentBundle.trackSelector.buildUponParameters()
                                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                                    .build()
                            )
                            if (resumePos != C.TIME_UNSET) {
                                p.seekTo(resumePos)
                            }
                        }
                    }
                }
            },
            onPlaybackSpeedChanged = { newSpeed ->
                playbackSpeed = newSpeed
                telemetry = telemetry.copy(playbackSpeed = newSpeed)
            },
            onTranslateCcToggled = { enabled ->
                isTranslateCcActive = enabled
                prefs.edit().putBoolean("translate_cc_active", enabled).apply()
                telemetry = telemetry.copy(isTranslateCcActive = enabled)
                if (!enabled) {
                    currentTranslatedSub = ""
                    telemetry = telemetry.copy(translatedSubText = "")
                }
            },
            onDecodersReleaseRequested = {
                watchdogJob?.cancel()
                watchdogJob = null
                stallWatchdogJob?.cancel()
                stallWatchdogJob = null
                val p = currentBundle.player
                runCatching {
                    p.playWhenReady = false
                    p.pause()
                    p.stop()
                    p.clearMediaItems()
                    p.clearVideoSurface()
                }
                playbackState = PlaybackUiState.IDLE
            },
            onReleaseRequested = {
                if (isReleased.compareAndSet(false, true)) {
                    isForegroundActive.set(false)
                    watchdogJob?.cancel()
                    watchdogJob = null
                    stallWatchdogJob?.cancel()
                    stallWatchdogJob = null
                    val p = currentBundle.player
                    runCatching {
                        p.playWhenReady = false
                        p.volume = 0f
                        p.stop()
                        p.clearMediaItems()
                        p.clearVideoSurface()
                        p.release()
                    }
                    audioFocusHelper.abandon()
                    AppRuntimeResources.purgeImageMemoryCache(context)
                }
            }
        )
    }

    // Ciclo de vida estricto: cero audio o ejecución fantasma al salir
    DisposableEffect(lifecycleOwner, currentBundle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    isForegroundActive.set(false)
                    watchdogJob?.cancel()
                    watchdogJob = null
                    stallWatchdogJob?.cancel()
                    stallWatchdogJob = null
                    if (!isReleased.get()) {
                        val p = currentBundle.player
                        p.playWhenReady = false
                        p.pause()
                        p.volume = 0f
                    }
                    audioFocusHelper.abandon()
                }
                Lifecycle.Event.ON_STOP -> {
                    controller.releaseNow()
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (isReleased.get()) {
                        activeBundleState.value = createActivePlayerBundle(context, currentEngineMode, bandwidthMeter)
                        isReleased.set(false)
                    }
                    isForegroundActive.set(true)
                    resumeGeneration++
                }
                Lifecycle.Event.ON_DESTROY -> {
                    controller.releaseNow()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(currentBundle.player) {
        val p = currentBundle.player
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> {
                        if (playbackState != PlaybackUiState.RECONNECTING) {
                            playbackState = PlaybackUiState.BUFFERING
                        }
                    }
                    Player.STATE_READY -> {
                        stallWatchdogJob?.cancel()
                        stallWatchdogJob = null
                        reconnectAttempt = 0
                        telemetry = telemetry.copy(reconnectAttempt = 0)
                        playbackState = PlaybackUiState.READY
                    }
                    Player.STATE_ENDED, Player.STATE_IDLE -> {
                        if (playbackState != PlaybackUiState.RECONNECTING && playbackState != PlaybackUiState.ERROR) {
                            playbackState = PlaybackUiState.IDLE
                        }
                    }
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val idx = p.currentMediaItemIndex
                if (idx >= 0) {
                    reconnectAttempt = 0
                    latestOnPlaylistIndexChanged(idx)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                stallWatchdogJob?.cancel()
                stallWatchdogJob = null
                val urlToRetry = latestStreamUrl
                if (isForegroundActive.get() && !isReleased.get() && latestHasNextBackup && latestOnRequestNextBackup("error")) {
                    playbackState = PlaybackUiState.RECONNECTING
                    return
                }
                if (isForegroundActive.get() && !isReleased.get() && !urlToRetry.isNullOrBlank() && reconnectAttempt < 3) {
                    val attempt = reconnectAttempt + 1
                    reconnectAttempt = attempt
                    playbackState = PlaybackUiState.RECONNECTING
                    telemetry = telemetry.copy(reconnectAttempt = attempt)
                    val backoffMs = 1_000L * (1 shl (attempt - 1)) // 1s, 2s, 4s
                    watchdogJob?.cancel()
                    watchdogJob = scope.launch {
                        delay(backoffMs)
                        if (isForegroundActive.get() && !isReleased.get() && latestStreamUrl == urlToRetry) {
                            p.setMediaItem(MediaItem.fromUri(urlToRetry))
                            p.prepare()
                            p.playWhenReady = true
                        }
                    }
                } else {
                    playbackState = PlaybackUiState.ERROR
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.height > 0) {
                    val resBadge = heightToResBadge(videoSize.height)
                    val prevRes = telemetry.liveResolution
                    val changedByAbr = prevRes != "Auto" && prevRes != resBadge
                    telemetry = telemetry.copy(
                        liveResolution = resBadge,
                        widthPx = videoSize.width,
                        heightPx = videoSize.height,
                        abrChanged = telemetry.abrChanged || changedByAbr,
                        videoCodec = formatCodecName(p.videoFormat?.sampleMimeType, p.videoFormat?.codecs),
                        audioCodec = formatCodecName(p.audioFormat?.sampleMimeType, p.audioFormat?.codecs)
                    )
                    latestStreamId?.let { id ->
                        latestOnResDetected(id, resBadge)
                    }
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                telemetry = telemetry.copy(
                    videoQualities = extractVideoQualities(tracks),
                    audioTracks = extractTrackOptions(tracks, C.TRACK_TYPE_AUDIO),
                    subtitleTracks = extractTrackOptions(tracks, C.TRACK_TYPE_TEXT),
                    videoCodec = formatCodecName(p.videoFormat?.sampleMimeType, p.videoFormat?.codecs),
                    audioCodec = formatCodecName(p.audioFormat?.sampleMimeType, p.audioFormat?.codecs)
                )
            }

            override fun onCues(cueGroup: CueGroup) {
                if (isTranslateCcActive) {
                    val rawText = cueGroup.cues.joinToString("\n") { it.text?.toString().orEmpty() }.trim()
                    if (rawText.isNotBlank()) {
                        scope.launch {
                            val trans = SubtitleTranslator.translateToSpanish(rawText, AppRuntimeResources.getOkHttpClient())
                            currentTranslatedSub = trans
                            telemetry = telemetry.copy(translatedSubText = trans)
                        }
                    } else {
                        currentTranslatedSub = ""
                        telemetry = telemetry.copy(translatedSubText = "")
                    }
                }
            }
        }
        p.addListener(listener)
        onDispose {
            p.removeListener(listener)
            controller.releaseNow()
        }
    }

    // Muestreo cada 1s de TrafficStats (solo mientras la app esté en primer plano)
    LaunchedEffect(currentBundle.player, isForegroundActive.get()) {
        if (!isForegroundActive.get() || isReleased.get()) return@LaunchedEffect
        val uid = Process.myUid()
        var lastBytes = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
        var lastTimeMs = System.currentTimeMillis()
        while (isForegroundActive.get() && !isReleased.get()) {
            delay(1_000L)
            val nowBytes = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
            val nowTimeMs = System.currentTimeMillis()
            val dtMs = (nowTimeMs - lastTimeMs).coerceAtLeast(1L)
            val deltaBytes = (nowBytes - lastBytes).coerceAtLeast(0L)
            val bps = (deltaBytes * 8_000L) / dtMs
            lastBytes = nowBytes
            lastTimeMs = nowTimeMs

            val estBps = bandwidthMeter.bitrateEstimate
            telemetry = telemetry.copy(
                rxSpeedText = formatThroughput(bps),
                rxBps = bps,
                estimatedBandwidthMbps = formatThroughput(estBps),
                selectedQualityHeight = selectedQualityHeight,
                engineMode = currentBundle.engineModeRef.get(),
                playbackSpeed = playbackSpeed,
                isTranslateCcActive = isTranslateCcActive,
                translatedSubText = currentTranslatedSub
            )
        }
    }

    // Única fuente de verdad de reproducción (soporta streams individuales y colas de temporada VOD)
    LaunchedEffect(streamUrl, streamSeekPositionMs, playlistLoadSeq, currentBundle, resumeGeneration) {
        val isPlaylistMode = playlistEntries.isNotEmpty()
        val isMidPlaylistTransition = isPlaylistMode &&
            lastLoadedPlaylistSeq == playlistLoadSeq &&
            currentBundle.player.mediaItemCount == playlistEntries.size &&
            currentBundle.player.playbackState != Player.STATE_IDLE

        if (isMidPlaylistTransition) {
            return@LaunchedEffect
        }

        watchdogJob?.cancel()
        watchdogJob = null
        stallWatchdogJob?.cancel()
        stallWatchdogJob = null
        reconnectAttempt = 0
        val p = currentBundle.player
        if (!streamUrl.isNullOrBlank() && isForegroundActive.get() && !isReleased.get()) {
            audioFocusHelper.request()
            p.volume = 1.0f
            playbackState = PlaybackUiState.BUFFERING
            selectedQualityHeight = 0
            currentBundle.trackSelector.parameters = currentBundle.trackSelector.buildUponParameters()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .clearVideoSizeConstraints()
                .setMaxVideoBitrate(Int.MAX_VALUE)
                .build()
            telemetry = telemetry.copy(
                liveResolution = "Auto",
                widthPx = 0,
                heightPx = 0,
                abrChanged = false,
                reconnectAttempt = 0,
                selectedQualityHeight = 0,
                engineMode = currentBundle.engineModeRef.get(),
                playbackSpeed = playbackSpeed,
                isTranslateCcActive = isTranslateCcActive
            )
            if (isPlaylistMode) {
                lastLoadedPlaylistSeq = playlistLoadSeq
                val mediaItems = playlistEntries.map { entry ->
                    MediaItem.Builder()
                        .setUri(entry.episode.effectiveUrl)
                        .setMediaId(entry.episode.id)
                        .build()
                }
                val startIdx = playlistStartIndex.coerceIn(mediaItems.indices)
                val seekMs = if (streamSeekPositionMs >= 0L) streamSeekPositionMs else 0L
                p.setMediaItems(mediaItems, startIdx, seekMs)
            } else {
                lastLoadedPlaylistSeq = -1
                p.setMediaItem(MediaItem.fromUri(streamUrl))
                if (streamSeekPositionMs >= 0L) {
                    p.seekTo(streamSeekPositionMs)
                }
            }
            p.prepare()
            p.playWhenReady = true

            stallWatchdogJob = scope.launch {
                delay(11_000L)
                if (
                    isForegroundActive.get() &&
                    !isReleased.get() &&
                    latestStreamUrl == streamUrl &&
                    p.playbackState != Player.STATE_READY &&
                    latestHasNextBackup
                ) {
                    latestOnRequestNextBackup("timeout")
                }
            }
        } else if (streamUrl.isNullOrBlank() && !isReleased.get()) {
            lastLoadedPlaylistSeq = -1
            runCatching {
                p.playWhenReady = false
                p.stop()
                p.clearMediaItems()
            }
            playbackState = PlaybackUiState.IDLE
        }
    }

    return Triple(controller, playbackState, telemetry)
}

@OptIn(UnstableApi::class)
private fun extractVideoQualities(tracks: Tracks): List<VideoQualityOption> {
    val byHeight = linkedMapOf<Int, VideoQualityOption>()
    tracks.groups.forEach { group ->
        if (group.type == C.TRACK_TYPE_VIDEO) {
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val fmt = group.getTrackFormat(i)
                if (fmt.height > 0 && fmt.height !in byHeight) {
                    val kbps = if (fmt.bitrate > 0) fmt.bitrate / 1000 else 0
                    byHeight[fmt.height] = VideoQualityOption(
                        heightPx = fmt.height,
                        label = heightToResBadge(fmt.height),
                        bitrateKbps = kbps
                    )
                }
            }
        }
    }
    return byHeight.values.sortedByDescending { it.heightPx }
}

@OptIn(UnstableApi::class)
private fun extractTrackOptions(tracks: Tracks, trackType: Int): List<TrackOption> {
    val result = mutableListOf<TrackOption>()
    tracks.groups.forEachIndexed { gIdx, group ->
        if (group.type == trackType) {
            for (tIdx in 0 until group.length) {
                if (!group.isTrackSupported(tIdx)) continue
                val fmt = group.getTrackFormat(tIdx)
                val lang = fmt.language?.takeIf { it.isNotBlank() && it != "und" } ?: "und"
                val rawLabel = fmt.label?.takeIf { it.isNotBlank() } ?: languageDisplayName(lang)
                result.add(
                    TrackOption(
                        groupIndex = gIdx,
                        trackIndex = tIdx,
                        label = rawLabel,
                        language = lang,
                        isSelected = group.isTrackSelected(tIdx)
                    )
                )
            }
        }
    }
    return result
}

private fun languageDisplayName(code: String): String = when (code.lowercase()) {
    "es", "spa", "esp", "es-419", "es-es" -> "Español"
    "en", "eng" -> "Inglés"
    "pt", "por" -> "Portugués"
    "fr", "fre", "fra" -> "Francés"
    "und" -> "Predeterminado"
    else -> code.uppercase()
}

private fun formatCodecName(mime: String?, codecs: String?): String {
    val base = mime?.substringAfter('/')?.uppercase().orEmpty()
    val c = codecs?.substringBefore('.')?.uppercase().orEmpty()
    return when {
        base.isNotBlank() && c.isNotBlank() -> "$base ($c)"
        base.isNotBlank() -> base
        else -> c.ifBlank { "Auto" }
    }
}

fun formatThroughput(bps: Long): String {
    return if (bps >= 1_000_000L) {
        String.format(Locale.US, "%.1f Mbps", bps / 1_000_000.0)
    } else if (bps >= 8_000L) {
        String.format(Locale.US, "%.0f KB/s", bps / 8_000.0)
    } else {
        "0.0 Mbps"
    }
}

@Composable
fun rememberFormattedClock(pattern: String = "HH:mm"): String {
    var clockText by remember { mutableStateOf("") }
    LaunchedEffect(pattern) {
        val formatter = SimpleDateFormat(pattern, Locale.getDefault())
        val hasSeconds = pattern.contains('s') || pattern.contains('S')
        while (true) {
            val now = System.currentTimeMillis()
            clockText = formatter.format(Date(now))
            if (hasSeconds) {
                delay(1_000L)
            } else {
                val delayMs = 60_000L - (now % 60_000L)
                delay(delayMs.coerceAtLeast(500L))
            }
        }
    }
    return clockText
}

@Composable
fun rememberSpanishDateString(): String {
    var dateText by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        val localeEs = Locale("es", "ES")
        val fmt = SimpleDateFormat("EEEE, dd MMM yyyy", localeEs)
        while (true) {
            val raw = fmt.format(Date())
            dateText = raw.split(" ").joinToString(" ") { part ->
                part.replaceFirstChar { if (it.isLowerCase()) it.titlecase(localeEs) else it.toString() }
            }
            delay(30_000L)
        }
    }
    return dateText
}

@Composable
fun BandwidthHudBadge(
    visible: Boolean,
    rxSpeedText: String,
    liveResolution: String,
    isAbrActive: Boolean,
    clockText: String,
    sleepRemainingMin: Int,
    modifier: Modifier = Modifier
) {
    if (!visible) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xBC070B12))
            .border(1.dp, Color(0x4400E5FF), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(Color(0xFF00E676))
        )
        Text(
            text = "↓ $rxSpeedText",
            color = Color(0xFF00E5FF),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
        Text("•", color = Color(0xFF607D8B), fontSize = 11.sp)
        Text(
            text = if (isAbrActive) "$liveResolution • ABR" else liveResolution,
            color = Color(0xFFFFD700),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
        if (sleepRemainingMin > 0) {
            Text("•", color = Color(0xFF607D8B), fontSize = 11.sp)
            Text(
                text = "⏲️ ${sleepRemainingMin}m",
                color = Color(0xFFFFAB40),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
        if (clockText.isNotBlank()) {
            Text("•", color = Color(0xFF607D8B), fontSize = 11.sp)
            Text(
                text = clockText,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
fun Media3PlayerSurface(
    exoPlayer: ExoPlayer,
    playbackState: PlaybackUiState,
    streamTitle: String,
    streamMeta: String,
    isLive: Boolean,
    useNativeController: Boolean,
    hudBandwidthEnabled: Boolean,
    telemetry: PlayerTelemetry,
    isAbrSource: Boolean,
    clockText: String,
    sleepRemainingMin: Int = 0,
    isFullscreen: Boolean = false,
    isResolvingStream: Boolean = false,
    statusNotice: String? = null,
    customErrorMessage: String? = null,
    aspectMode: VideoAspectMode = VideoAspectMode.ORIGINAL_4_3,
    playerController: ManagedPlayerController? = null,
    modifier: Modifier = Modifier
) {
    val safePadH = if (isFullscreen) 32.dp else 10.dp
    val safePadV = if (isFullscreen) 20.dp else 10.dp

    Box(
        modifier = modifier.background(Color.Black)
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = useNativeController
                    controllerAutoShow = false
                    resizeMode = aspectMode.resizeMode
                    keepScreenOn = true
                    isFocusable = false
                    isFocusableInTouchMode = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    subtitleView?.visibility = if (playerController?.isTranslateCcActive == true) android.view.View.GONE else android.view.View.VISIBLE
                }.also { view ->
                    playerController?.bindPlayerView(view)
                }
            },
            update = { view ->
                if (view.player !== exoPlayer) {
                    view.player = exoPlayer
                }
                if (view.resizeMode != aspectMode.resizeMode) {
                    view.resizeMode = aspectMode.resizeMode
                }
                view.useController = useNativeController
                view.subtitleView?.visibility = if (playerController?.isTranslateCcActive == true) android.view.View.GONE else android.view.View.VISIBLE
                playerController?.bindPlayerView(view)
            },
            modifier = Modifier.fillMaxSize()
        )

        if (!customErrorMessage.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = safePadH)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xD92A0B0E))
                    .border(1.dp, Color(0xFFFF8A80), RoundedCornerShape(12.dp))
                    .padding(horizontal = 18.dp, vertical = 12.dp)
            ) {
                Text(
                    text = "$customErrorMessage • Usa ▲/▼ o Atrás para cambiar",
                    color = Color(0xFFFFCDD2),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        } else if (isResolvingStream || playbackState == PlaybackUiState.BUFFERING || playbackState == PlaybackUiState.RECONNECTING) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 16.dp, vertical = 11.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = when {
                            !statusNotice.isNullOrBlank() -> statusNotice
                            isResolvingStream -> "Resolviendo emisión YouTube Live..."
                            playbackState == PlaybackUiState.RECONNECTING ->
                                "Reconectando... (${telemetry.reconnectAttempt}/3)"
                            isLive -> "Conectando señal..."
                            else -> "Cargando VOD..."
                        },
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        } else if (playbackState == PlaybackUiState.ERROR) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = safePadH)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xCC2A0B0E))
                    .padding(horizontal = 18.dp, vertical = 12.dp)
            ) {
                Text(
                    text = "Señal temporalmente no disponible • Prueba otro contenido",
                    color = Color(0xFFFFCDD2),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (!statusNotice.isNullOrBlank() && playbackState == PlaybackUiState.READY && !isResolvingStream) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = safePadV)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xD90D1B2A))
                    .border(1.dp, Color(0xFF00E5FF), RoundedCornerShape(8.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = statusNotice,
                    color = Color(0xFF00E5FF),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        if (streamTitle.isNotBlank() && !useNativeController && !isFullscreen) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(horizontal = safePadH, vertical = safePadV)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.68f))
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                if (isLive) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFE53935))
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    text = streamTitle,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (streamMeta.isNotBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = streamMeta,
                        color = MaterialTheme.colorScheme.secondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }

        BandwidthHudBadge(
            visible = hudBandwidthEnabled,
            rxSpeedText = telemetry.rxSpeedText,
            liveResolution = telemetry.liveResolution,
            isAbrActive = isAbrSource || telemetry.selectedQualityHeight == 0,
            clockText = clockText,
            sleepRemainingMin = sleepRemainingMin,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(horizontal = 32.dp, vertical = 20.dp)
        )

        if (telemetry.isTranslateCcActive && telemetry.translatedSubText.isNotBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (isFullscreen) 85.dp else 35.dp, start = 24.dp, end = 24.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xD9000000))
                    .border(1.dp, Color(0x66FFD700), RoundedCornerShape(8.dp))
                    .padding(horizontal = 16.dp, vertical = 7.dp)
            ) {
                Text(
                    text = telemetry.translatedSubText,
                    color = Color.White,
                    fontSize = if (isFullscreen) 18.sp else 13.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }
}

@Composable
fun DisplayOverlayPanel(
    visible: Boolean,
    title: String,
    sourceLabel: String,
    countryLabel: String,
    nativeRes: String,
    currentEpgProgram: EpgProgram?,
    telemetry: PlayerTelemetry,
    hudBandwidthEnabled: Boolean,
    sleepTimerMinutes: Int,
    spanishDateText: String,
    liveClockText: String,
    onToggleHudBandwidth: () -> Unit,
    onCycleSleepTimer: () -> Unit,
    onSelectQuality: (Int) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(visible) {
        runCatching { closeFocus.requestFocus() }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xC404070D))
            .padding(24.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xF50F172A))
                .border(1.5.dp, Color(0xFFFFD700), RoundedCornerShape(16.dp))
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = spanishDateText,
                        color = MaterialTheme.colorScheme.secondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "DISPLAY XPLUTO TV • TELEMETRÍA Y EPG",
                        color = Color(0xFF90A4AE),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                }
                Text(
                    text = liveClockText,
                    color = Color(0xFFFFD700),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }

            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF23304A)))

            Text(
                text = title.ifBlank { "Sin señal activa" },
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (currentEpgProgram != null) {
                val pct = EpgRepository.progressFraction(currentEpgProgram)
                Column(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF172236))
                        .padding(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Ahora: ${currentEpgProgram.title}",
                            color = Color(0xFFFFD700),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = EpgRepository.formatRange(currentEpgProgram),
                            color = MaterialTheme.colorScheme.secondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color(0xFF28354E))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(pct)
                                .fillMaxHeight()
                                .background(Color(0xFFFFD700))
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DisplayMetricCard(
                    label = "Resolución Nativa → ABR Actual",
                    value = "$nativeRes → ${telemetry.liveResolution}${if (telemetry.selectedQualityHeight == 0) " (ABR)" else " (Manual)"}",
                    accent = Color(0xFFFFD700),
                    modifier = Modifier.weight(1f)
                )
                DisplayMetricCard(
                    label = "Consumo en Vivo / Est. Red",
                    value = "↓ ${telemetry.rxSpeedText}  •  Est: ${telemetry.estimatedBandwidthMbps}",
                    accent = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                DisplayMetricCard(
                    label = "Plataforma FAST / País",
                    value = "${sourceLabel.ifBlank { "FAST" }}  •  ${countryLabel.ifBlank { "Latinoamérica" }}",
                    accent = Color.White,
                    modifier = Modifier.weight(1f)
                )
                DisplayMetricCard(
                    label = "Códecs Video / Audio",
                    value = "${telemetry.videoCodec.ifBlank { "H264" }} / ${telemetry.audioCodec.ifBlank { "AAC" }}",
                    accent = Color(0xFFB0BEC5),
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                TvActionButton(
                    label = if (hudBandwidthEnabled) "HUD Red: ON" else "HUD Red: OFF",
                    highlighted = hudBandwidthEnabled,
                    onClick = onToggleHudBandwidth
                )

                val sleepLabel = if (sleepTimerMinutes <= 0) "⏲️ Apagado: Off" else "⏲️ Apagado: ${sleepTimerMinutes}m"
                TvActionButton(
                    label = sleepLabel,
                    highlighted = sleepTimerMinutes > 0,
                    onClick = onCycleSleepTimer
                )

                val qLabel = if (telemetry.selectedQualityHeight == 0) "Calidad: Auto ABR" else "Calidad: ${heightToResBadge(telemetry.selectedQualityHeight)}"
                TvActionButton(
                    label = qLabel,
                    highlighted = false,
                    onClick = {
                        val heights = listOf(0) + telemetry.videoQualities.map { it.heightPx }
                        val idx = heights.indexOf(telemetry.selectedQualityHeight)
                        onSelectQuality(heights[(idx + 1) % heights.size])
                    }
                )

                Spacer(modifier = Modifier.weight(1f))

                TvActionButton(
                    label = "Cerrar",
                    highlighted = true,
                    focusRequester = closeFocus,
                    onClick = onClose
                )
            }
        }
    }
}

@Composable
fun EpgScheduleOverlay(
    visible: Boolean,
    channelName: String,
    programs: List<EpgProgram>,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(visible) {
        runCatching { closeFocus.requestFocus() }
    }
    val nowSec = System.currentTimeMillis() / 1000L

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xC404070D))
            .padding(24.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .widthIn(max = 700.dp)
                .fillMaxWidth()
                .heightIn(max = 520.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xF50F172A))
                .border(1.5.dp, Color(0xFFFFD700), RoundedCornerShape(16.dp))
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "📅 PARRILLA EPG DEL DÍA",
                        color = Color(0xFFFFD700),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = channelName,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TvActionButton(
                    label = "Cerrar",
                    highlighted = true,
                    focusRequester = closeFocus,
                    onClick = onClose
                )
            }

            if (programs.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                ) {
                    Text(
                        text = "Este canal no publicó guía de programación en los feeds XMLTV actuales.",
                        color = Color(0xFFB0BEC5),
                        fontSize = 13.sp
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    itemsIndexed(programs, key = { index, prog -> "epg-$index-${prog.start}-${prog.title}" }) { _, prog ->
                        val isNow = nowSec in prog.start until prog.end
                        val pct = if (isNow) EpgRepository.progressFraction(prog, nowSec) else 0f
                        var focused by remember { mutableStateOf(false) }

                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isNow) Color(0xFF1F2B44) else Color(0xFF161E31))
                                .border(
                                    width = if (focused) 2.dp else if (isNow) 1.dp else 0.dp,
                                    color = if (focused) Color.White else if (isNow) Color(0xFFFFD700) else Color.Transparent,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .onFocusChanged { focused = it.isFocused }
                                .focusable()
                                .padding(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = EpgRepository.formatRange(prog),
                                    color = if (isNow) Color(0xFFFFD700) else MaterialTheme.colorScheme.secondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                if (isNow) {
                                    Text(
                                        text = "EN EMISIÓN (${(pct * 100).toInt()}%)",
                                        color = Color(0xFF00E676),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                } else if (prog.cat.isNotBlank()) {
                                    Text(
                                        text = prog.cat,
                                        color = Color(0xFF90A4AE),
                                        fontSize = 10.sp
                                    )
                                }
                            }

                            Text(
                                text = prog.title,
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )

                            if (prog.desc.isNotBlank()) {
                                Text(
                                    text = prog.desc,
                                    color = Color(0xFFB0BEC5),
                                    fontSize = 12.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            if (isNow) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(Color(0xFF2B3A57))
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(pct)
                                            .fillMaxHeight()
                                            .background(Color(0xFFFFD700))
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TrackAndInfoOverlay(
    visible: Boolean,
    title: String,
    category: String,
    source: String,
    country: String,
    beltLabel: String = "",
    extendedSynopsis: String = "",
    epgMetaLine: String = "",
    sources: List<StreamSourceCandidate> = emptyList(),
    activeSourceIndex: Int = 0,
    telemetry: PlayerTelemetry,
    onSelectSource: (Int) -> Unit = {},
    onSelectQuality: (Int) -> Unit,
    onSelectAudio: (TrackOption) -> Unit,
    onAuditAudio: () -> Unit = {},
    onSelectSubtitle: (TrackOption?) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(visible) {
        runCatching { closeFocus.requestFocus() }
    }

    Box(
        contentAlignment = Alignment.CenterEnd,
        modifier = modifier
            .fillMaxSize()
            .background(Color(0x8804070D))
            .padding(vertical = 20.dp, horizontal = 24.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .widthIn(min = 420.dp, max = 540.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xEB0B1220))
                .border(1.5.dp, Color(0xFFFFD700), RoundedCornerShape(16.dp))
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val beltSuffix = if (beltLabel.isNotBlank() && beltLabel != source) "  •  $beltLabel" else ""
                    Text(
                        text = "$category  •  $source$beltSuffix  •  $country  •  ${telemetry.videoCodec} / ${telemetry.audioCodec}",
                        color = Color(0xFFB0BEC5),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                TvActionButton(
                    label = "Cerrar",
                    highlighted = true,
                    focusRequester = closeFocus,
                    onClick = onClose
                )
            }

            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                item(key = "synopsis-card") {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xCC172236))
                            .border(1.dp, Color(0x44FFD700), RoundedCornerShape(10.dp))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "SINOPSIS DEL CONTENIDO",
                            color = Color(0xFFFFD700),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        if (epgMetaLine.isNotBlank()) {
                            Text(
                                text = epgMetaLine,
                                color = MaterialTheme.colorScheme.secondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = extendedSynopsis.ifBlank { "Sin sinopsis extendida disponible para esta emisión." },
                            color = Color(0xFFE0E6ED),
                            fontSize = 13.sp,
                            lineHeight = 18.sp
                        )
                    }
                }

                if (sources.isNotEmpty()) {
                    item(key = "sources-header") {
                        Text(
                            text = "SELECTOR MANUAL DE FUENTES (${sources.size})",
                            color = MaterialTheme.colorScheme.secondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    items(sources.size, key = { idx -> "src-$idx-${sources[idx].url}" }) { idx ->
                        val src = sources[idx]
                        val roleTag = if (idx == 0) "Principal" else "Respaldo"
                        val ytTag = if (src.isYouTubeLive) " • YouTube Live" else ""
                        TrackSelectRow(
                            label = "Fuente ${idx + 1} ($roleTag) • ${src.source} • ${src.res}$ytTag",
                            selected = idx == activeSourceIndex,
                            onClick = { onSelectSource(idx) }
                        )
                    }
                }

                item(key = "quality-header") {
                    Text(
                        text = "CALIDAD DE VIDEO (ABR)",
                        color = Color(0xFFFFD700),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                item(key = "quality-auto") {
                    TrackSelectRow(
                        label = "Auto (ABR Inteligente)",
                        selected = telemetry.selectedQualityHeight == 0,
                        onClick = { onSelectQuality(0) }
                    )
                }
                items(telemetry.videoQualities, key = { "q-${it.heightPx}" }) { q ->
                    val kbText = if (q.bitrateKbps > 0) " (${q.bitrateKbps} kbps)" else ""
                    TrackSelectRow(
                        label = "${q.label}$kbText",
                        selected = telemetry.selectedQualityHeight == q.heightPx,
                        onClick = { onSelectQuality(q.heightPx) }
                    )
                }

                item(key = "audio-header") {
                    Text(
                        text = "PISTA DE AUDIO (${telemetry.audioTracks.size.coerceAtLeast(1)})",
                        color = MaterialTheme.colorScheme.secondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                if (telemetry.audioTracks.size <= 1) {
                    val onlyTrack = telemetry.audioTracks.firstOrNull()
                    val audioLabel = if (onlyTrack != null) {
                        "${onlyTrack.label} (${onlyTrack.language}) — Única pista"
                    } else {
                        "Español (Única pista disponible)"
                    }
                    item(key = "audio-single") {
                        TrackSelectRow(
                            label = audioLabel,
                            selected = true,
                            onClick = onAuditAudio
                        )
                    }
                } else {
                    items(telemetry.audioTracks, key = { "aud-${it.groupIndex}-${it.trackIndex}" }) { aud ->
                        TrackSelectRow(
                            label = "${aud.label} (${aud.language})",
                            selected = aud.isSelected,
                            onClick = { onSelectAudio(aud) }
                        )
                    }
                }

                item(key = "sub-header") {
                    Text(
                        text = "SUBTÍTULOS",
                        color = MaterialTheme.colorScheme.secondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                item(key = "sub-off") {
                    val noneSelected = telemetry.subtitleTracks.none { it.isSelected }
                    TrackSelectRow(
                        label = "Desactivados",
                        selected = noneSelected,
                        onClick = { onSelectSubtitle(null) }
                    )
                }
                items(telemetry.subtitleTracks, key = { "sub-${it.groupIndex}-${it.trackIndex}" }) { sub ->
                    TrackSelectRow(
                        label = "${sub.label} (${sub.language})",
                        selected = sub.isSelected,
                        onClick = { onSelectSubtitle(sub) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DisplayMetricCard(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1A2336))
            .padding(11.dp)
    ) {
        Text(
            text = label,
            color = Color(0xFF90A4AE),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = value,
            color = accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TrackSelectRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "trackRowScale")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color(0xFF21314F) else if (focused) Color(0xFF1D273E) else Color(0xFF171F32))
            .border(
                width = if (focused) 2.5.dp else if (selected) 1.dp else 0.dp,
                color = if (focused) Color(0xFF88D6F2) else if (selected) Color(0xFFFFD700) else Color.Transparent,
                shape = RoundedCornerShape(8.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Text(
            text = label,
            color = if (selected) Color(0xFFFFD700) else Color.White,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
        if (selected) {
            Text(
                text = "✓ ACTIVO",
                color = MaterialTheme.colorScheme.secondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }
    }
}

@Composable
fun TvActionButton(
    label: String,
    highlighted: Boolean,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "tvBtnScale")
    val baseMod = if (focusRequester != null) modifier.focusRequester(focusRequester) else modifier
    Box(
        contentAlignment = Alignment.Center,
        modifier = baseMod
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    focused -> Color(0xFFFFD700)
                    highlighted -> Color(0xFF21314F)
                    else -> Color(0xFF1B2438)
                }
            )
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = if (focused) Color(0xFF88D6F2) else if (highlighted) MaterialTheme.colorScheme.secondary else Color(0xFF2D3C5C),
                shape = RoundedCornerShape(8.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            color = if (focused) Color.Black else Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
private fun CompactOsdButton(
    label: String,
    highlighted: Boolean,
    focusRequester: FocusRequester? = null,
    isFirstInRow: Boolean = false,
    isLastInRow: Boolean = false,
    onDown: (() -> Boolean)? = null,
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "osdBtnScale")
    val baseMod = if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier
    Box(
        contentAlignment = Alignment.Center,
        modifier = baseMod
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(7.dp))
            .background(
                when {
                    focused -> Color(0xFFFFD700)
                    highlighted -> Color(0xFF1F3452)
                    else -> Color(0xE6141C2E)
                }
            )
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = if (focused) Color(0xFF88D6F2) else if (highlighted) MaterialTheme.colorScheme.secondary else Color(0xFF3A4E73),
                shape = RoundedCornerShape(7.dp)
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        onClick()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> true
                    KeyEvent.KEYCODE_DPAD_DOWN -> onDown?.invoke() ?: true
                    KeyEvent.KEYCODE_DPAD_LEFT -> isFirstInRow
                    KeyEvent.KEYCODE_DPAD_RIGHT -> isLastInRow
                    else -> false
                }
            }
            .focusable()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 9.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (focused) Color.Black else Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
fun MagisFullscreenOsd(
    visible: Boolean,
    channelNumber: Int?,
    channelLogo: String?,
    title: String,
    category: String,
    origin: String,
    sourceLabel: String,
    beltLabel: String,
    nativeRes: String,
    currentEpgProgram: EpgProgram?,
    upcomingEpgPrograms: List<EpgProgram>,
    telemetry: PlayerTelemetry,
    isLive: Boolean,
    isPaused: Boolean,
    isFavorite: Boolean,
    canRestartVod: Boolean,
    isRestartedVod: Boolean,
    sourcesCount: Int,
    activeSourceIndex: Int,
    currentPositionMs: Long,
    durationMs: Long,
    bufferedPositionMs: Long,
    spanishDateText: String,
    clockText: String,
    imageLoader: ImageLoader,
    firstButtonFocusRequester: FocusRequester,
    playPauseFocusRequester: FocusRequester? = null,
    aspectMode: VideoAspectMode = VideoAspectMode.ORIGINAL_4_3,
    onCycleAspectMode: () -> Unit = {},
    onSeekTo: (Long) -> Unit = {},
    onFirstButtonLeft: () -> Unit = {},
    onButtonFocusMoved: () -> Unit,
    onOpenInfoSources: () -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleRestartVodOrLive: () -> Unit,
    hasPrevEpisode: Boolean = false,
    hasNextEpisode: Boolean = false,
    onSkipPrevious: () -> Unit = {},
    onSkipNext: () -> Unit = {},
    onReplay10: () -> Unit = {},
    onForward10: () -> Unit = {},
    onTogglePlayPause: () -> Unit = {},
    onOpenSpeedSelector: () -> Unit = {},
    onToggleEngine: () -> Unit = {},
    onOpenCcMenu: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scrubberFocusRequester = remember { FocusRequester() }
    val hasVodScrubber = !isLive && durationMs > 0L

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = modifier.fillMaxSize()
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (clockText.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(horizontal = 32.dp, vertical = 20.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xCC0A0E17))
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = spanishDateText,
                        color = MaterialTheme.colorScheme.secondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = clockText,
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0xD9070A10), Color(0xF5070A10))
                        )
                    )
                    .padding(horizontal = 32.dp, vertical = 20.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (!channelLogo.isNullOrBlank()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(60.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF1A2233))
                                .padding(6.dp)
                        ) {
                            AsyncImage(
                                model = channelLogo,
                                imageLoader = imageLoader,
                                contentDescription = title,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (channelNumber != null) {
                                Text(
                                    text = channelNumber.toString().padStart(3, '0'),
                                    color = Color(0xFFFFD700),
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                            }
                            if (isLive) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xFFE53935))
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text("EN VIVO", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(if (isPaused) Color(0xFFFFD700) else Color(0xFF1B5E20))
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = if (isPaused) "PAUSA" else "VOD",
                                        color = if (isPaused) Color.Black else Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            if (origin.isNotBlank()) {
                                OriginBadge(origin = origin)
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            if (sourceLabel.isNotBlank()) {
                                val srcBadge = if (sourcesCount > 1 && isLive) "$sourceLabel (F${activeSourceIndex + 1}/$sourcesCount)" else sourceLabel
                                OriginBadge(origin = srcBadge)
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            if (beltLabel.isNotBlank() && beltLabel != sourceLabel) {
                                OriginBadge(origin = beltLabel)
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            OriginBadge(origin = "${telemetry.liveResolution.ifBlank { nativeRes }} • ↓ ${telemetry.rxSpeedText}")
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        Text(
                            text = title,
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        Spacer(modifier = Modifier.height(5.dp))

                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                if (isLive && currentEpgProgram != null) {
                                    val pct = EpgRepository.progressFraction(currentEpgProgram)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "Ahora (${EpgRepository.formatRange(currentEpgProgram)}): ${currentEpgProgram.title}",
                                            color = Color(0xFFFFD700),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Text(
                                            text = "${(pct * 100).toInt()}%",
                                            color = MaterialTheme.colorScheme.secondary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    if (currentEpgProgram.desc.isNotBlank()) {
                                        Text(
                                            text = currentEpgProgram.desc,
                                            color = Color(0xFFCFD8DC),
                                            fontSize = 12.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                } else {
                                    val subline = buildString {
                                        if (category.isNotBlank()) append(category)
                                        if (isLive) {
                                            if (isNotEmpty()) append("  •  ")
                                            append("▲/▼ Zapping  •  ◄/► Controles  •  Atrás: Guía")
                                        } else if (isRestartedVod) {
                                            if (isNotEmpty()) append("  •  ")
                                            append("VOD desde 0:00  •  ▼ Barra Tiempo  •  [Ver en Vivo] para volver")
                                        } else {
                                            if (isNotEmpty()) append("  •  ")
                                            append("◄/► Controles  •  ▼ Barra Tiempo  •  Atrás: Ocultar")
                                        }
                                    }
                                    Text(
                                        text = subline,
                                        color = Color(0xFFB0BEC5),
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            val downToScrubber: (() -> Boolean)? = if (hasVodScrubber) {
                                {
                                    runCatching { scrubberFocusRequester.requestFocus() }
                                    true
                                }
                            } else null

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val showRestartBtn = canRestartVod || isRestartedVod

                                if (!isLive) {
                                    if (hasPrevEpisode) {
                                        CompactOsdButton(
                                            label = "⏮ Cap. Anterior",
                                            highlighted = false,
                                            isFirstInRow = true,
                                            onDown = downToScrubber,
                                            onFocused = onButtonFocusMoved,
                                            onClick = onSkipPrevious
                                        )
                                    }
                                    CompactOsdButton(
                                        label = "⏪ -10s",
                                        highlighted = false,
                                        isFirstInRow = !hasPrevEpisode,
                                        onDown = downToScrubber,
                                        onFocused = onButtonFocusMoved,
                                        onClick = onReplay10
                                    )
                                    CompactOsdButton(
                                        label = if (isPaused) "▶ Play" else "⏸ Pausa",
                                        highlighted = isPaused,
                                        focusRequester = playPauseFocusRequester,
                                        onDown = downToScrubber,
                                        onFocused = onButtonFocusMoved,
                                        onClick = onTogglePlayPause
                                    )
                                    CompactOsdButton(
                                        label = "⏩ +10s",
                                        highlighted = false,
                                        onDown = downToScrubber,
                                        onFocused = onButtonFocusMoved,
                                        onClick = onForward10
                                    )
                                    if (hasNextEpisode) {
                                        CompactOsdButton(
                                            label = "⏭ Cap. Siguiente",
                                            highlighted = false,
                                            onDown = downToScrubber,
                                            onFocused = onButtonFocusMoved,
                                            onClick = onSkipNext
                                        )
                                    }
                                    CompactOsdButton(
                                        label = "⏱ ${String.format(Locale.US, "%.1fx", telemetry.playbackSpeed)}",
                                        highlighted = telemetry.playbackSpeed != 1.0f,
                                        onDown = downToScrubber,
                                        onFocused = onButtonFocusMoved,
                                        onClick = onOpenSpeedSelector
                                    )
                                }

                                CompactOsdButton(
                                    label = telemetry.engineMode.badge,
                                    highlighted = telemetry.engineMode == PlayerEngineMode.ENGINE_2_COMPAT,
                                    isFirstInRow = isLive,
                                    onDown = downToScrubber,
                                    onFocused = onButtonFocusMoved,
                                    onClick = onToggleEngine
                                )

                                CompactOsdButton(
                                    label = if (telemetry.isTranslateCcActive) "CC (ES)" else "CC",
                                    highlighted = telemetry.isTranslateCcActive,
                                    onDown = downToScrubber,
                                    onFocused = onButtonFocusMoved,
                                    onClick = onOpenCcMenu
                                )

                                CompactOsdButton(
                                    label = "🖥 ${aspectMode.label}",
                                    highlighted = aspectMode != VideoAspectMode.ORIGINAL_4_3,
                                    onDown = downToScrubber,
                                    onFocused = onButtonFocusMoved,
                                    onClick = onCycleAspectMode
                                )

                                CompactOsdButton(
                                    label = if (sourcesCount > 1) "ℹ️ Info / Fuentes ($sourcesCount)" else "ℹ️ Info / Fuentes",
                                    highlighted = false,
                                    focusRequester = if (isLive) firstButtonFocusRequester else null,
                                    onDown = downToScrubber,
                                    onFocused = onButtonFocusMoved,
                                    onClick = onOpenInfoSources
                                )

                                CompactOsdButton(
                                    label = if (isFavorite) "★ Favorito" else "☆ Favorito",
                                    highlighted = isFavorite,
                                    isLastInRow = !showRestartBtn,
                                    onDown = downToScrubber,
                                    onFocused = onButtonFocusMoved,
                                    onClick = onToggleFavorite
                                )

                                if (showRestartBtn) {
                                    CompactOsdButton(
                                        label = if (isRestartedVod) "📺 Ver en Vivo" else "⏮ Reiniciar VOD",
                                        highlighted = isRestartedVod,
                                        isLastInRow = true,
                                        onDown = downToScrubber,
                                        onFocused = onButtonFocusMoved,
                                        onClick = onToggleRestartVodOrLive
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        if (hasVodScrubber) {
                            VodSeekBar(
                                currentPositionMs = currentPositionMs,
                                durationMs = durationMs,
                                bufferedPositionMs = bufferedPositionMs,
                                focusRequester = scrubberFocusRequester,
                                onInteraction = onButtonFocusMoved,
                                onConfirmSeek = onSeekTo,
                                onMoveFocusUpToPlay = {
                                    onButtonFocusMoved()
                                    runCatching { playPauseFocusRequester?.requestFocus() }
                                }
                            )
                        } else if (isLive && currentEpgProgram != null) {
                            val pct = EpgRepository.progressFraction(currentEpgProgram)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(Color(0xFF28354E))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(pct)
                                        .fillMaxHeight()
                                        .background(Color(0xFFFFD700))
                                )
                            }
                            if (upcomingEpgPrograms.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                val timelineStr = upcomingEpgPrograms.take(4).joinToString("   |   ") {
                                    "${EpgRepository.formatLocalTime(it.start)} • ${it.title}"
                                }
                                Text(
                                    text = timelineStr,
                                    color = Color(0xFF90A4AE),
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(Color(0xFF28354E))
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(if (isLive) 1f else 0f)
                                        .fillMaxHeight()
                                        .background(Color(0x6600E5FF))
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VodSeekBar(
    currentPositionMs: Long,
    durationMs: Long,
    bufferedPositionMs: Long,
    focusRequester: FocusRequester,
    onInteraction: () -> Unit,
    onConfirmSeek: (Long) -> Unit,
    onMoveFocusUpToPlay: () -> Unit
) {
    val safeDuration = durationMs.coerceAtLeast(1L)
    var scrubberFocused by remember { mutableStateOf(false) }
    var isScrubbingPreview by remember { mutableStateOf(false) }
    var previewPositionMs by remember { mutableLongStateOf(currentPositionMs) }
    LaunchedEffect(currentPositionMs, scrubberFocused, isScrubbingPreview) {
        if (!scrubberFocused || !isScrubbingPreview) {
            previewPositionMs = currentPositionMs
        }
    }

    val effectivePos = if (scrubberFocused && isScrubbingPreview) previewPositionMs else currentPositionMs
    val progress = (effectivePos.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    val buffered = (bufferedPositionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (scrubberFocused) Color(0x33FFD700) else Color.Transparent)
            .border(
                width = if (scrubberFocused) 1.5.dp else 0.dp,
                color = if (scrubberFocused) Color(0xFFFFD700) else Color.Transparent,
                shape = RoundedCornerShape(8.dp)
            )
            .focusRequester(focusRequester)
            .onFocusChanged { state ->
                scrubberFocused = state.isFocused
                if (state.isFocused) {
                    isScrubbingPreview = false
                    previewPositionMs = currentPositionMs
                    onInteraction()
                } else {
                    isScrubbingPreview = false
                }
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (ev.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        val base = if (isScrubbingPreview) previewPositionMs else currentPositionMs
                        previewPositionMs = (base - 10_000L).coerceAtLeast(0L)
                        isScrubbingPreview = true
                        onInteraction()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        val base = if (isScrubbingPreview) previewPositionMs else currentPositionMs
                        previewPositionMs = (base + 10_000L).coerceAtMost(safeDuration)
                        isScrubbingPreview = true
                        onInteraction()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        val target = if (isScrubbingPreview) previewPositionMs else currentPositionMs
                        isScrubbingPreview = false
                        onConfirmSeek(target)
                        onInteraction()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        isScrubbingPreview = false
                        onMoveFocusUpToPlay()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> true
                    else -> false
                }
            }
            .focusable()
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (scrubberFocused && isScrubbingPreview) {
                    "⏩ Salto: ${formatPlaybackTime(effectivePos)}"
                } else {
                    formatPlaybackTime(effectivePos)
                },
                color = if (scrubberFocused) Color(0xFF00E5FF) else Color(0xFFFFD700),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (scrubberFocused) {
                    "◄ -10s  |  +10s ►  |  OK Confirmar  |  ▲ Botones"
                } else {
                    "▼ Bajar para Barra de Tiempo (◄/► ±10s)"
                },
                color = if (scrubberFocused) Color.White else Color(0xFF90A4AE),
                fontSize = 11.sp,
                fontWeight = if (scrubberFocused) FontWeight.Bold else FontWeight.Medium
            )
            Text(
                text = formatPlaybackTime(durationMs),
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (scrubberFocused) 12.dp else 8.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF28334A))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(buffered)
                    .fillMaxHeight()
                    .background(Color(0xFF546E7A))
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .fillMaxHeight()
                    .background(if (scrubberFocused) Color(0xFF00E5FF) else Color(0xFFFFD700))
            )
        }
    }
}

private fun formatPlaybackTime(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return if (hours > 0) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, seconds)
    }
}

@Composable
fun SpeedSelectorOverlay(
    visible: Boolean,
    currentSpeed: Float,
    onSelectSpeed: (Float) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(visible) {
        runCatching { closeFocus.requestFocus() }
    }

    val speedSteps = remember {
        (1..20).map { (it / 10.0f) }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xC404070D))
            .padding(24.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xF50F172A))
                .border(1.5.dp, Color(0xFFFFD700), RoundedCornerShape(16.dp))
                .padding(22.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "⏱ VELOCIDAD DE REPRODUCCIÓN VOD",
                        color = Color(0xFFFFD700),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = String.format(Locale.US, "Velocidad actual: %.1fx", currentSpeed),
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                TvActionButton(
                    label = "Cerrar",
                    highlighted = true,
                    focusRequester = closeFocus,
                    onClick = onClose
                )
            }

            // Barra / Cápsula deslizante con botones paso a paso
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                TvActionButton(
                    label = "− 0.1x",
                    highlighted = false,
                    onClick = {
                        val next = ((currentSpeed - 0.1f) * 10).roundToInt() / 10f
                        onSelectSpeed(next.coerceIn(0.1f, 2.0f))
                    }
                )
                TvActionButton(
                    label = "1.0x Normal",
                    highlighted = currentSpeed == 1.0f,
                    onClick = { onSelectSpeed(1.0f) }
                )
                TvActionButton(
                    label = "+ 0.1x",
                    highlighted = false,
                    onClick = {
                        val next = ((currentSpeed + 0.1f) * 10).roundToInt() / 10f
                        onSelectSpeed(next.coerceIn(0.1f, 2.0f))
                    }
                )
            }

            // Grilla / fila de pasos rápidos
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(speedSteps, key = { "spd-$it" }) { spd ->
                    val isCur = kotlin.math.abs(spd - currentSpeed) < 0.04f
                    TvActionButton(
                        label = String.format(Locale.US, "%.1fx", spd),
                        highlighted = isCur,
                        onClick = { onSelectSpeed(spd) }
                    )
                }
            }
        }
    }
}

@Composable
fun CcSelectionOverlay(
    visible: Boolean,
    subtitleTracks: List<TrackOption>,
    isTranslateCcActive: Boolean,
    onSelectSubtitle: (TrackOption?) -> Unit,
    onToggleTranslateCc: (Boolean) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!visible) return
    val closeFocus = remember { FocusRequester() }
    LaunchedEffect(visible) {
        runCatching { closeFocus.requestFocus() }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xC404070D))
            .padding(24.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xF50F172A))
                .border(1.5.dp, Color(0xFFFFD700), RoundedCornerShape(16.dp))
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "💬 SUBTÍTULOS Y CLOSED CAPTIONS",
                        color = Color(0xFFFFD700),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "Configuración de CC",
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                TvActionButton(
                    label = "Cerrar",
                    highlighted = true,
                    focusRequester = closeFocus,
                    onClick = onClose
                )
            }

            // Opción Traducción EN->ES
            TrackSelectRow(
                label = if (isTranslateCcActive) "🌐 Traducir CC (EN->ES): ACTIVADO" else "🌐 Traducir CC (EN->ES): DESACTIVADO",
                selected = isTranslateCcActive,
                onClick = { onToggleTranslateCc(!isTranslateCcActive) }
            )

            Text(
                text = "PISTAS DE SUBTÍTULOS",
                color = MaterialTheme.colorScheme.secondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 4.dp)
            )

            val noneSelected = subtitleTracks.none { it.isSelected }
            TrackSelectRow(
                label = "Desactivados",
                selected = noneSelected,
                onClick = { onSelectSubtitle(null) }
            )

            subtitleTracks.forEach { sub ->
                TrackSelectRow(
                    label = "${sub.label} (${sub.language})",
                    selected = sub.isSelected,
                    onClick = { onSelectSubtitle(sub) }
                )
            }
        }
    }
}
