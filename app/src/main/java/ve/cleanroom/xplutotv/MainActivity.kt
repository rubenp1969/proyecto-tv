package ve.cleanroom.xplutotv

import android.Manifest
import android.app.Activity
import android.app.UiModeManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.text.Normalizer
import java.util.concurrent.TimeUnit

object AppRuntimeResources {
    @Volatile
    private var client: OkHttpClient? = null
    @Volatile
    private var imgLoader: ImageLoader? = null

    fun isLowRamDevice(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val isLowRam = am?.isLowRamDevice ?: false
        val memInfo = android.app.ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalMb = memInfo.totalMem / (1024 * 1024)
        return isLowRam || totalMb <= 1536
    }

    fun getOkHttpClient(): OkHttpClient {
        return client ?: synchronized(this) {
            client ?: OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build().also { client = it }
        }
    }

    fun getImageLoader(context: Context): ImageLoader {
        return imgLoader ?: synchronized(this) {
            imgLoader ?: run {
                val appContext = context.applicationContext
                val lowRam = isLowRamDevice(appContext)
                val maxMemoryPercent = if (lowRam) 0.08 else 0.14
                val maxDiskBytes = if (lowRam) 14L * 1024L * 1024L else 32L * 1024L * 1024L
                ImageLoader.Builder(appContext)
                    .bitmapConfig(Bitmap.Config.RGB_565)
                    .allowHardware(!lowRam)
                    .crossfade(!lowRam)
                    .memoryCache {
                        MemoryCache.Builder(appContext)
                            .maxSizePercent(maxMemoryPercent)
                            .build()
                    }
                    .diskCache {
                        DiskCache.Builder()
                            .directory(appContext.cacheDir.resolve("coil_cache"))
                            .maxSizeBytes(maxDiskBytes)
                            .build()
                    }
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .okHttpClient(getOkHttpClient())
                    .build().also { imgLoader = it }
            }
        }
    }

    fun purgeImageMemoryCache(context: Context) {
        runCatching {
            val loader = imgLoader ?: getImageLoader(context)
            loader.memoryCache?.clear()
        }
    }
}

class MainActivity : ComponentActivity() {

    private val isExiting = java.util.concurrent.atomic.AtomicBoolean(false)
    var onEmergencyPlayerStop: (() -> Unit)? = null

    private val httpClient by lazy { AppRuntimeResources.getOkHttpClient() }

    private val jsonParser = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val uiModeManager = getSystemService(Context.UI_MODE_SERVICE) as UiModeManager
        val isTelevision = uiModeManager.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

        val imageLoader = AppRuntimeResources.getImageLoader(applicationContext)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFFFD700),
                    secondary = Color(0xFF00E5FF),
                    background = Color(0xFF080B12),
                    surface = Color(0xFF0F172A)
                )
            ) {
                HybridStreamingApp(
                    isTelevision = isTelevision,
                    httpClient = httpClient,
                    jsonParser = jsonParser,
                    imageLoader = imageLoader
                )
            }
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BACK && (isExiting.get() || isFinishing || isDestroyed || event.repeatCount > 0)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    fun requestCleanExit(releasePlayer: () -> Unit) {
        if (isExiting.compareAndSet(false, true)) {
            runCatching { releasePlayer() }
            window.decorView.post {
                if (!isFinishing && !isDestroyed) {
                    finishAndRemoveTask()
                }
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        onEmergencyPlayerStop?.invoke()
    }

    override fun onStop() {
        super.onStop()
        onEmergencyPlayerStop?.invoke()
    }

    override fun onDestroy() {
        super.onDestroy()
        onEmergencyPlayerStop?.invoke()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            AppRuntimeResources.getImageLoader(this).memoryCache?.clear()
        }
    }
}

private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")

private fun normalizeSearchText(raw: String): String {
    val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
    return decomposed.replace(DIACRITICS_REGEX, "").lowercase().trim()
}

@Composable
fun HybridStreamingApp(
    isTelevision: Boolean,
    httpClient: OkHttpClient,
    jsonParser: Json,
    imageLoader: ImageLoader
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableStateOf(MainTab.LIVE) }
    var selectedOrigin by remember { mutableStateOf("TODOS") }
    var selectedCategory by remember { mutableStateOf("Todas") }
    var searchQuery by remember { mutableStateOf("") }

    var channels by remember { mutableStateOf<List<ChannelItem>>(emptyList()) }
    var movies by remember { mutableStateOf<List<MovieItem>>(emptyList()) }
    var seriesList by remember { mutableStateOf<List<SeriesIndexItem>>(emptyList()) }
    var epgByChannel by remember { mutableStateOf<Map<String, List<EpgProgram>>>(emptyMap()) }
    var epgCoveragePct by remember { mutableDoubleStateOf(0.0) }
    var v1RescuedCount by remember { mutableIntStateOf(0) }
    var activeSeriesDetail by remember { mutableStateOf<SeriesDetailResponse?>(null) }
    var isLoadingSeriesDetail by remember { mutableStateOf(false) }

    var favoriteChannelIds by remember { mutableStateOf(FavoritesManager.loadFavoriteChannelIds(context)) }
    var favoriteMovieIds by remember { mutableStateOf(FavoritesManager.loadFavoriteMovieIds(context)) }
    var favoriteSeriesIds by remember { mutableStateOf(FavoritesManager.loadFavoriteSeriesIds(context)) }
    var recentChannelIds by remember { mutableStateOf(FavoritesManager.loadRecentChannelIds(context)) }
    var previousChannelId by remember { mutableStateOf(FavoritesManager.loadPreviousChannelId(context)) }
    var resolutionCache by remember { mutableStateOf(ResolutionCache.loadAll(context)) }
    var hudBandwidthEnabled by remember { mutableStateOf(FavoritesManager.isHudBandwidthEnabled(context)) }
    val aspectMode by AppPreferencesStore.aspectModeFlow(context).collectAsState()

    var sleepTimerMinutes by remember { mutableIntStateOf(0) }
    var sleepRemainingMin by remember { mutableIntStateOf(0) }

    var catalogSourceLabel by remember { mutableStateOf("Iniciando XPluto TV v2.5...") }
    var plutoRegionCode by remember { mutableStateOf("") }
    var plutoClientIp by remember { mutableStateOf("") }

    // Canal enfocado vs stream cargado (debounce 450 ms en vista previa)
    var previewFocusedChannel by remember { mutableStateOf<ChannelItem?>(null) }
    var activeStreamId by remember { mutableStateOf<String?>(null) }
    var activeStreamUrl by remember { mutableStateOf<String?>(null) }
    var activeStreamTitle by remember { mutableStateOf("") }
    var activeStreamCategory by remember { mutableStateOf("") }
    var activeStreamOrigin by remember { mutableStateOf("") }
    var activeStreamSource by remember { mutableStateOf("") }
    var activeStreamNativeRes by remember { mutableStateOf("Auto") }
    var activeStreamIsAbr by remember { mutableStateOf(false) }
    var activeStreamLogo by remember { mutableStateOf<String?>(null) }
    var activeChannel by remember { mutableStateOf<ChannelItem?>(null) }
    var streamSources by remember { mutableStateOf<List<StreamSourceCandidate>>(emptyList()) }
    var activeSourceIndex by remember { mutableIntStateOf(0) }
    var isResolvingStream by remember { mutableStateOf(false) }
    var statusNotice by remember { mutableStateOf<String?>(null) }
    var customErrorMessage by remember { mutableStateOf<String?>(null) }
    var youtubeResolveJob by remember { mutableStateOf<Job?>(null) }
    var isRestartedVodMode by remember { mutableStateOf(false) }
    var restartedVodSeekMs by remember { mutableLongStateOf(-1L) }
    var activeVodSynopsis by remember { mutableStateOf("") }
    var activeVodFavoriteType by remember { mutableStateOf<FavoriteEntityType?>(null) }
    var activeVodFavoriteId by remember { mutableStateOf<String?>(null) }
    var activeEpisodePlaylist by remember { mutableStateOf<List<SeriesEpisodeEntry>>(emptyList()) }
    var activeEpisodeIndex by remember { mutableIntStateOf(-1) }
    var playlistLoadSeq by remember { mutableIntStateOf(0) }
    var isLiveStream by remember { mutableStateOf(true) }
    var isFullscreen by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(true) }
    var isRefreshing by remember { mutableStateOf(false) }

    fun buildChannelSources(ch: ChannelItem): List<StreamSourceCandidate> {
        val list = mutableListOf<StreamSourceCandidate>()
        list.add(
            StreamSourceCandidate(
                url = ch.url,
                res = ch.res,
                source = ch.effectiveSource,
                isYouTubeLive = ch.isYouTubeLive,
                ytChannelId = ch.yt_channel_id
            )
        )
        ch.backup_urls.forEach { b ->
            if (b.url.isNotBlank() && list.none { it.url == b.url }) {
                list.add(
                    StreamSourceCandidate(
                        url = b.url,
                        res = b.res,
                        source = b.source,
                        isYouTubeLive = false
                    )
                )
            }
        }
        return list
    }

    fun loadChannelSourceAt(
        channel: ChannelItem,
        sources: List<StreamSourceCandidate>,
        index: Int,
        notice: String?
    ) {
        val src = sources.getOrNull(index) ?: return
        youtubeResolveJob?.cancel()
        youtubeResolveJob = null
        activeSourceIndex = index
        activeStreamSource = src.source
        activeStreamNativeRes = if (index == 0) (resolutionCache[channel.id] ?: src.res) else src.res
        customErrorMessage = null
        statusNotice = notice

        if (src.isYouTubeLive && src.ytChannelId.isNotBlank()) {
            isResolvingStream = true
            activeStreamUrl = null
            youtubeResolveJob = scope.launch {
                val res = YouTubeLiveResolver.resolveChannelLive(
                    httpClient = httpClient,
                    jsonParser = jsonParser,
                    channelId = src.ytChannelId
                )
                if (activeStreamId != channel.id || activeSourceIndex != index || isRestartedVodMode) {
                    return@launch
                }
                isResolvingStream = false
                when (res) {
                    is YouTubeLiveResolver.ResolveResult.Success -> {
                        customErrorMessage = null
                        activeStreamUrl = res.hlsManifestUrl
                    }
                    is YouTubeLiveResolver.ResolveResult.Failure -> {
                        if (index + 1 < sources.size) {
                            loadChannelSourceAt(
                                channel = channel,
                                sources = sources,
                                index = index + 1,
                                notice = "Cambiando a Fuente ${index + 2}..."
                            )
                        } else {
                            activeStreamUrl = null
                            customErrorMessage = res.message
                        }
                    }
                }
            }
        } else {
            isResolvingStream = false
            activeStreamUrl = src.url
        }
    }

    LaunchedEffect(statusNotice) {
        if (!statusNotice.isNullOrBlank()) {
            delay(4_000L)
            statusNotice = null
        }
    }

    val (playerController, playbackState, telemetry) = rememberManagedExoPlayer(
        streamUrl = activeStreamUrl,
        streamId = activeStreamId,
        streamSeekPositionMs = if (isRestartedVodMode) restartedVodSeekMs else -1L,
        playlistEntries = activeEpisodePlaylist,
        playlistStartIndex = activeEpisodeIndex,
        playlistLoadSeq = playlistLoadSeq,
        hasNextBackupSource = activeChannel != null && isLiveStream && !isRestartedVodMode && (activeSourceIndex + 1 < streamSources.size),
        onPlaylistIndexChanged = { newIdx ->
            val entry = activeEpisodePlaylist.getOrNull(newIdx)
            if (entry != null && !isLiveStream && !isRestartedVodMode) {
                val ep = entry.episode
                val epSyn = ep.synopsis.ifBlank { entry.seriesSynopsis }
                val fullSyn = buildString {
                    append("${entry.seriesTitle} — Temporada ${entry.seasonNumber}, Episodio ${ep.num}: ${ep.title}")
                    if (epSyn.isNotBlank()) {
                        append("\n\n")
                        append(epSyn)
                    }
                }
                activeEpisodeIndex = newIdx
                activeStreamId = ep.id
                activeStreamUrl = ep.effectiveUrl
                activeStreamTitle = "${entry.seriesTitle} - T${entry.seasonNumber}:E${ep.num} ${ep.title}"
                activeVodSynopsis = fullSyn
            }
        },
        onRequestNextBackupSource = { _ ->
            val ch = activeChannel
            val nextIdx = activeSourceIndex + 1
            if (ch != null && isLiveStream && !isRestartedVodMode && nextIdx < streamSources.size) {
                loadChannelSourceAt(
                    channel = ch,
                    sources = streamSources,
                    index = nextIdx,
                    notice = "Cambiando a Fuente ${nextIdx + 1}..."
                )
                true
            } else {
                false
            }
        },
        onResolutionDetected = { stableId, detectedRes ->
            resolutionCache = ResolutionCache.saveResolution(context, stableId, detectedRes)
        }
    )

    DisposableEffect(playerController) {
        val act = context as? MainActivity
        act?.onEmergencyPlayerStop = {
            playerController.releaseNow()
        }
        onDispose {
            act?.onEmergencyPlayerStop = null
        }
    }

    var searchCatalogIndex by remember { mutableStateOf(SearchCatalogIndex()) }
    LaunchedEffect(channels, movies, seriesList) {
        withContext(Dispatchers.Default) {
            searchCatalogIndex = SearchCatalogIndex.build(channels, movies, seriesList)
        }
    }

    fun exitAppCleanly() {
        (context as? MainActivity)?.requestCleanExit {
            playerController.releaseNow()
        } ?: run {
            playerController.releaseNow()
            (context as? Activity)?.finishAndRemoveTask()
        }
    }

    // Sleep Timer funcional (Off / 30m / 60m / 90m)
    LaunchedEffect(sleepTimerMinutes) {
        if (sleepTimerMinutes <= 0) {
            sleepRemainingMin = 0
            return@LaunchedEffect
        }
        sleepRemainingMin = sleepTimerMinutes
        while (sleepRemainingMin > 0) {
            delay(60_000L)
            sleepRemainingMin -= 1
        }
        exitAppCleanly()
    }

    // Lanzador de reconocimiento de voz nativo para Android TV
    val speechLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
            if (!spoken.isNullOrBlank()) {
                searchQuery = spoken
                selectedTab = MainTab.SEARCH
            }
        }
    }

    fun launchSpeechRecognizerIntent() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-419")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Di el canal, programa, película o serie...")
        }
        runCatching {
            speechLauncher.launch(intent)
        }.onFailure {
            Toast.makeText(context, "Dictado por voz no disponible en este dispositivo", Toast.LENGTH_SHORT).show()
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchSpeechRecognizerIntent()
        } else {
            Toast.makeText(context, "Permiso de micrófono requerido para búsqueda por voz", Toast.LENGTH_SHORT).show()
        }
    }

    fun startVoiceSearch() {
        val hasAudioPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasAudioPerm) {
            launchSpeechRecognizerIntent()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun applyImmediateChannelLoad(channel: ChannelItem, openFullscreen: Boolean) {
        isRestartedVodMode = false
        restartedVodSeekMs = -1L
        activeVodSynopsis = ""
        activeVodFavoriteType = null
        activeVodFavoriteId = null
        activeEpisodePlaylist = emptyList()
        activeEpisodeIndex = -1
        val sources = buildChannelSources(channel)
        streamSources = sources
        activeChannel = channel
        activeStreamId = channel.id
        activeStreamTitle = channel.name
        activeStreamCategory = channel.cat
        activeStreamOrigin = channel.effectiveCountry
        activeStreamIsAbr = channel.abr
        activeStreamLogo = channel.logo
        isLiveStream = true
        loadChannelSourceAt(channel, sources, 0, null)
        recentChannelIds = FavoritesManager.recordRecentChannel(context, channel.id)
        previousChannelId = FavoritesManager.loadPreviousChannelId(context)
        if (openFullscreen) {
            isFullscreen = true
        }
    }

    // Debounce de 450 ms para vista previa al navegar rápido con ▲/▼
    LaunchedEffect(previewFocusedChannel?.id) {
        val candidate = previewFocusedChannel ?: return@LaunchedEffect
        val alreadyActive = candidate.id == activeStreamId && isLiveStream && !isRestartedVodMode &&
            (activeStreamUrl != null || isResolvingStream || customErrorMessage != null)
        if (alreadyActive) {
            return@LaunchedEffect
        }
        delay(450L)
        applyImmediateChannelLoad(candidate, openFullscreen = false)
    }

    suspend fun applyMigrationAndStarTrek(
        chs: List<ChannelItem>,
        movs: List<MovieItem>,
        sers: List<SeriesIndexItem>
    ) {
        val migrated = withContext(Dispatchers.IO) {
            FavoritesManager.migrateLegacyFavorites(context, chs, movs, sers)
        }
        favoriteChannelIds = migrated.channelIds
        favoriteMovieIds = migrated.movieIds
        favoriteSeriesIds = migrated.seriesIds
    }

    suspend fun loadCatalog(forceRefresh: Boolean) {
        if (forceRefresh) {
            isRefreshing = true
        }
        val bundledFallback = CatalogRepository.loadBundledFallback(context, jsonParser)
        if (!forceRefresh && channels.isEmpty() && bundledFallback.channels.isNotEmpty()) {
            channels = bundledFallback.channels
            movies = bundledFallback.movies
            seriesList = bundledFallback.series
            epgByChannel = bundledFallback.epgByChannel
            epgCoveragePct = bundledFallback.manifest?.epg_coverage_pct ?: 0.0
            v1RescuedCount = bundledFallback.manifest?.v1_rescued_count ?: 0
            catalogSourceLabel = "Assets locales (${bundledFallback.channels.size} TV, ${bundledFallback.movies.size} Cine)"
            applyMigrationAndStarTrek(bundledFallback.channels, bundledFallback.movies, bundledFallback.series)
            if (activeStreamUrl == null) {
                applyImmediateChannelLoad(bundledFallback.channels.first(), openFullscreen = false)
            }
            isLoading = false
        }

        val snapshot = CatalogRepository.fetchHybridCatalog(
            httpClient = httpClient,
            jsonParser = jsonParser,
            fallback = bundledFallback,
            forceRefresh = forceRefresh
        )
        channels = snapshot.channels
        movies = snapshot.movies
        seriesList = snapshot.series
        epgByChannel = snapshot.epgByChannel
        epgCoveragePct = snapshot.epgCoveragePct
        v1RescuedCount = snapshot.v1RescuedCount
        catalogSourceLabel = snapshot.sourceLabel
        plutoRegionCode = snapshot.plutoRegionCode
        plutoClientIp = snapshot.plutoClientIp
        applyMigrationAndStarTrek(snapshot.channels, snapshot.movies, snapshot.series)

        if (activeStreamUrl == null && !isResolvingStream && customErrorMessage == null && snapshot.channels.isNotEmpty()) {
            applyImmediateChannelLoad(snapshot.channels.first(), openFullscreen = false)
        } else if (activeChannel != null && isLiveStream && !isRestartedVodMode) {
            snapshot.channels.firstOrNull {
                it.id == activeChannel?.id || (it.pluto_id.isNotBlank() && it.pluto_id == activeChannel?.pluto_id)
            }?.let { updated ->
                activeChannel = updated
                val newSources = buildChannelSources(updated)
                streamSources = newSources
                if (activeSourceIndex == 0 && !updated.isYouTubeLive && updated.url != activeStreamUrl) {
                    activeStreamUrl = updated.url
                }
            }
        }
        isLoading = false
        isRefreshing = false
    }

    LaunchedEffect(Unit) {
        loadCatalog(forceRefresh = false)
    }

    val normalizedQuery = remember(searchQuery) { normalizeSearchText(searchQuery) }

    val visibleLiveChannels = remember(channels, selectedOrigin, selectedCategory, favoriteChannelIds, normalizedQuery) {
        channels.filter { ch ->
            val matchOrigin = selectedOrigin == "TODOS" || ch.effectiveCountry == selectedOrigin
            val matchCat = when (selectedCategory) {
                "Todas" -> true
                "★ Favoritos" -> ch.id in favoriteChannelIds
                else -> ch.cat == selectedCategory
            }
            val matchSearch = normalizedQuery.isBlank() ||
                normalizeSearchText("${ch.name} ${ch.cat} ${ch.effectiveCountry} ${ch.effectiveSource}").contains(normalizedQuery)
            matchOrigin && matchCat && matchSearch
        }
    }

    fun onPreviewChannelFocus(channel: ChannelItem) {
        // Actualiza la ficha en UI de inmediato y difiere la carga en ExoPlayer 450 ms
        activeChannel = channel
        streamSources = buildChannelSources(channel)
        activeSourceIndex = 0
        activeStreamTitle = channel.name
        activeStreamCategory = channel.cat
        activeStreamOrigin = channel.effectiveCountry
        activeStreamSource = channel.effectiveSource
        activeStreamNativeRes = resolutionCache[channel.id] ?: channel.res
        activeStreamIsAbr = channel.abr
        activeStreamLogo = channel.logo
        previewFocusedChannel = channel
    }

    fun tuneChannel(channel: ChannelItem, openFullscreenIfSame: Boolean, forceFullscreen: Boolean = false) {
        val alreadyLoaded = activeStreamId == channel.id && isLiveStream && !isRestartedVodMode &&
            (activeStreamUrl != null || isResolvingStream)
        previewFocusedChannel = null
        applyImmediateChannelLoad(
            channel = channel,
            openFullscreen = forceFullscreen || (alreadyLoaded && openFullscreenIfSame)
        )
    }

    fun selectManualSource(index: Int) {
        val ch = activeChannel ?: return
        if (index !in streamSources.indices) return
        isRestartedVodMode = false
        restartedVodSeekMs = -1L
        isLiveStream = true
        loadChannelSourceAt(ch, streamSources, index, "Fuente ${index + 1} seleccionada")
    }

    fun restartMatchingVod(match: VodRestartMatch) {
        val ch = activeChannel ?: return
        youtubeResolveJob?.cancel()
        youtubeResolveJob = null
        isResolvingStream = false
        customErrorMessage = null
        statusNotice = "Reiniciando desde 0:00 (${match.sourceLabel})"
        isRestartedVodMode = true
        restartedVodSeekMs = 0L
        isLiveStream = false
        activeVodSynopsis = match.synopsis
        activeStreamTitle = match.displayTitle
        activeStreamSource = match.sourceLabel

        if (match.streamUrl.isNotBlank()) {
            activeStreamId = match.movie?.id ?: match.series?.id ?: ch.id
            activeStreamUrl = match.streamUrl
        } else if (match.series != null) {
            val ser = match.series
            scope.launch {
                isResolvingStream = true
                val detail = CatalogRepository.fetchSeriesDetail(httpClient, jsonParser, ser)
                val firstEp = detail?.seasons?.firstOrNull()?.episodes?.firstOrNull()
                isResolvingStream = false
                if (!isRestartedVodMode || activeChannel?.id != ch.id) return@launch
                if (firstEp != null && firstEp.effectiveUrl.isNotBlank()) {
                    activeStreamId = firstEp.id
                    activeStreamTitle = "${ser.title} - E${firstEp.num} ${firstEp.title}"
                    activeStreamUrl = firstEp.effectiveUrl
                } else {
                    isRestartedVodMode = false
                    restartedVodSeekMs = -1L
                    isLiveStream = true
                    statusNotice = null
                    Toast.makeText(context, "VOD sin episodios disponibles ahora", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun returnToLiveFromRestartedVod() {
        val ch = activeChannel ?: return
        isRestartedVodMode = false
        restartedVodSeekMs = -1L
        activeVodSynopsis = ""
        isLiveStream = true
        applyImmediateChannelLoad(ch, openFullscreen = isFullscreen)
    }

    fun switchToPreviousChannel() {
        val prevId = previousChannelId ?: recentChannelIds.getOrNull(1) ?: return
        val target = channels.firstOrNull { it.id == prevId } ?: return
        tuneChannel(target, openFullscreenIfSame = false, forceFullscreen = false)
    }

    fun zapRelative(delta: Int) {
        if (visibleLiveChannels.isEmpty()) return
        val currentIdx = visibleLiveChannels.indexOfFirst { it.id == activeChannel?.id }
        val targetIdx = if (currentIdx < 0) 0 else (currentIdx + delta + visibleLiveChannels.size) % visibleLiveChannels.size
        tuneChannel(visibleLiveChannels[targetIdx], openFullscreenIfSame = false)
    }

    fun playVod(
        id: String,
        url: String,
        title: String,
        category: String = "VOD",
        origin: String = "",
        source: String = "VOD",
        nativeRes: String = "Auto",
        poster: String? = null,
        synopsis: String = "",
        favType: FavoriteEntityType? = FavoriteEntityType.MOVIES,
        favId: String? = id,
        episodePlaylist: List<SeriesEpisodeEntry> = emptyList(),
        episodeIndex: Int = -1
    ) {
        youtubeResolveJob?.cancel()
        youtubeResolveJob = null
        previewFocusedChannel = null
        activeChannel = null
        streamSources = emptyList()
        activeSourceIndex = 0
        isResolvingStream = false
        statusNotice = null
        customErrorMessage = null
        isRestartedVodMode = false
        restartedVodSeekMs = -1L
        activeVodSynopsis = synopsis
        activeVodFavoriteType = favType
        activeVodFavoriteId = favId
        activeEpisodePlaylist = episodePlaylist
        activeEpisodeIndex = episodeIndex
        if (episodePlaylist.isNotEmpty()) {
            playlistLoadSeq++
        }
        activeStreamId = id
        activeStreamUrl = url
        activeStreamTitle = title
        activeStreamCategory = category
        activeStreamOrigin = origin
        activeStreamSource = source
        activeStreamNativeRes = nativeRes
        activeStreamIsAbr = false
        activeStreamLogo = poster
        isLiveStream = false
        isFullscreen = true
    }

    fun playSeriesEntryAt(playlist: List<SeriesEpisodeEntry>, index: Int) {
        val entry = playlist.getOrNull(index) ?: return
        val ep = entry.episode
        val epSynopsis = ep.synopsis.ifBlank { entry.seriesSynopsis }
        val fullSynopsis = buildString {
            append("${entry.seriesTitle} — Temporada ${entry.seasonNumber}, Episodio ${ep.num}: ${ep.title}")
            if (epSynopsis.isNotBlank()) {
                append("\n\n")
                append(epSynopsis)
            }
        }
        playVod(
            id = ep.id,
            url = ep.effectiveUrl,
            title = "${entry.seriesTitle} - T${entry.seasonNumber}:E${ep.num} ${ep.title}",
            category = "Series y Novelas",
            origin = entry.seriesOrigin,
            source = "VOD Series",
            nativeRes = "Auto",
            poster = entry.seriesPoster.ifBlank { null },
            synopsis = fullSynopsis,
            favType = FavoriteEntityType.SERIES,
            favId = entry.seriesId,
            episodePlaylist = playlist,
            episodeIndex = index
        )
    }

    fun playNextEpisode() {
        val p = playerController.exoPlayer
        if (p.hasNextMediaItem()) {
            p.seekToNextMediaItem()
            p.playWhenReady = true
            return
        }
        val nextIdx = activeEpisodeIndex + 1
        if (nextIdx in activeEpisodePlaylist.indices) {
            playSeriesEntryAt(activeEpisodePlaylist, nextIdx)
        }
    }

    fun playPreviousEpisode() {
        val p = playerController.exoPlayer
        if (p.hasPreviousMediaItem()) {
            p.seekToPreviousMediaItem()
            p.playWhenReady = true
            return
        }
        val prevIdx = activeEpisodeIndex - 1
        if (prevIdx in activeEpisodePlaylist.indices) {
            playSeriesEntryAt(activeEpisodePlaylist, prevIdx)
        }
    }

    fun cycleAspectMode() {
        val next = aspectMode.next()
        AppPreferencesStore.setAspectMode(context, next)
        Toast.makeText(context, "Pantalla: ${next.label}", Toast.LENGTH_SHORT).show()
    }

    fun loadSeriesDetail(item: SeriesIndexItem) {
        scope.launch {
            isLoadingSeriesDetail = true
            val detail = CatalogRepository.fetchSeriesDetail(httpClient, jsonParser, item)
            activeSeriesDetail = detail ?: SeriesDetailResponse(
                id = item.id,
                title = item.title,
                origin = item.effectiveCountry,
                synopsis = item.synopsis.ifBlank { "Sin episodios disponibles en este momento." },
                poster = item.poster,
                seasons = item.effectiveSeasons
            )
            isLoadingSeriesDetail = false
        }
    }

    fun triggerRefreshCatalog() {
        if (isRefreshing) return
        scope.launch {
            loadCatalog(forceRefresh = true)
        }
    }

    fun toggleHudBandwidth() {
        val next = !hudBandwidthEnabled
        hudBandwidthEnabled = next
        FavoritesManager.setHudBandwidthEnabled(context, next)
    }

    fun cycleSleepTimer() {
        sleepTimerMinutes = when (sleepTimerMinutes) {
            0 -> 30
            30 -> 60
            60 -> 90
            else -> 0
        }
    }

    if (isTelevision) {
        LeanbackTvScreen(
            playerController = playerController,
            playbackState = playbackState,
            telemetry = telemetry,
            isLoading = isLoading,
            isRefreshing = isRefreshing,
            isLoadingSeriesDetail = isLoadingSeriesDetail,
            catalogSourceLabel = catalogSourceLabel,
            plutoRegionCode = plutoRegionCode,
            plutoClientIp = plutoClientIp,
            hudBandwidthEnabled = hudBandwidthEnabled,
            sleepTimerMinutes = sleepTimerMinutes,
            sleepRemainingMin = sleepRemainingMin,
            epgByChannel = epgByChannel,
            epgCoveragePct = epgCoveragePct,
            v1RescuedCount = v1RescuedCount,
            resolutionCache = resolutionCache,
            channels = channels,
            movies = movies,
            seriesList = seriesList,
            searchCatalogIndex = searchCatalogIndex,
            activeSeriesDetail = activeSeriesDetail,
            selectedTab = selectedTab,
            selectedOrigin = selectedOrigin,
            selectedCategory = selectedCategory,
            searchQuery = searchQuery,
            favoriteChannelIds = favoriteChannelIds,
            favoriteMovieIds = favoriteMovieIds,
            favoriteSeriesIds = favoriteSeriesIds,
            recentChannelIds = recentChannelIds,
            hasPreviousChannel = previousChannelId != null || recentChannelIds.size >= 2,
            activeStreamId = activeStreamId.orEmpty(),
            activeStreamTitle = activeStreamTitle,
            activeStreamCategory = activeStreamCategory,
            activeStreamOrigin = activeStreamOrigin,
            activeStreamSource = activeStreamSource,
            activeStreamNativeRes = activeStreamNativeRes,
            activeStreamIsAbr = activeStreamIsAbr,
            activeStreamLogo = activeStreamLogo,
            activeChannel = activeChannel,
            isLiveStream = isLiveStream,
            isFullscreen = isFullscreen,
            streamSources = streamSources,
            activeSourceIndex = activeSourceIndex,
            isResolvingStream = isResolvingStream,
            statusNotice = statusNotice,
            customErrorMessage = customErrorMessage,
            isRestartedVod = isRestartedVodMode,
            activeVodSynopsis = activeVodSynopsis,
            aspectMode = aspectMode,
            activeVodFavoriteType = activeVodFavoriteType,
            activeVodFavoriteId = activeVodFavoriteId,
            hasPrevEpisode = !isLiveStream && !isRestartedVodMode && activeEpisodeIndex > 0,
            hasNextEpisode = !isLiveStream && !isRestartedVodMode && activeEpisodeIndex in 0 until (activeEpisodePlaylist.size - 1),
            nextEpisodeTitle = activeEpisodePlaylist.getOrNull(activeEpisodeIndex + 1)?.let {
                "T${it.seasonNumber}:E${it.episode.num} ${it.episode.title}"
            }.orEmpty(),
            imageLoader = imageLoader,
            onSelectTab = { tab ->
                if (tab == MainTab.REFRESH) {
                    triggerRefreshCatalog()
                } else {
                    selectedTab = tab
                    activeSeriesDetail = null
                }
            },
            onSelectOrigin = { selectedOrigin = it },
            onSelectCategory = { selectedCategory = it },
            onSearchQueryChange = { searchQuery = it },
            onStartVoiceSearch = { startVoiceSearch() },
            onToggleChannelFavorite = { chId ->
                favoriteChannelIds = FavoritesManager.toggleChannelFavorite(context, chId)
            },
            onToggleMovieFavorite = { mId ->
                favoriteMovieIds = FavoritesManager.toggleMovieFavorite(context, mId)
            },
            onToggleSeriesFavorite = { sId ->
                favoriteSeriesIds = FavoritesManager.toggleSeriesFavorite(context, sId)
            },
            onToggleHudBandwidth = { toggleHudBandwidth() },
            onCycleSleepTimer = { cycleSleepTimer() },
            onCycleAspectMode = { cycleAspectMode() },
            onRefreshCatalog = { triggerRefreshCatalog() },
            onPreviewChannelFocus = { ch -> onPreviewChannelFocus(ch) },
            onTuneChannel = { ch, sameOpensFs -> tuneChannel(ch, sameOpensFs) },
            onTuneAndFullscreen = { ch -> tuneChannel(ch, openFullscreenIfSame = false, forceFullscreen = true) },
            onSwitchPreviousChannel = { switchToPreviousChannel() },
            onZapRelative = { delta -> zapRelative(delta) },
            onSelectSource = { idx -> selectManualSource(idx) },
            onRestartMatchingVod = { match -> restartMatchingVod(match) },
            onReturnToLive = { returnToLiveFromRestartedVod() },
            onSkipPreviousEpisode = { playPreviousEpisode() },
            onSkipNextEpisode = { playNextEpisode() },
            onPlayVodWithSynopsis = { id, url, title, cat, origin, src, res, poster, synopsis, favType, favId ->
                playVod(id, url, title, cat, origin, src, res, poster, synopsis, favType, favId)
            },
            onPlayVod = { id, url, title, cat, origin, src, res, poster ->
                playVod(id, url, title, cat, origin, src, res, poster)
            },
            onPlaySeriesPlaylist = { playlist, idx ->
                playSeriesEntryAt(playlist, idx)
            },
            onSelectSeries = { item -> loadSeriesDetail(item) },
            onCloseSeriesDetail = { activeSeriesDetail = null },
            onSetFullscreen = { fs ->
                isFullscreen = fs
                if (!fs && (!isLiveStream || isRestartedVodMode)) {
                    isRestartedVodMode = false
                    activeStreamUrl = null
                    activeEpisodePlaylist = emptyList()
                    activeEpisodeIndex = -1
                    playerController.releaseDecodersForCatalogReturn()
                    AppRuntimeResources.purgeImageMemoryCache(context)
                }
            },
            onExitApp = { exitAppCleanly() }
        )
    } else {
        MobileScreen(
            playerController = playerController,
            exoPlayer = playerController.exoPlayer,
            playbackState = playbackState,
            telemetry = telemetry,
            hudBandwidthEnabled = hudBandwidthEnabled,
            epgByChannel = epgByChannel,
            resolutionCache = resolutionCache,
            isLoading = isLoading,
            isRefreshing = isRefreshing,
            channels = channels,
            movies = movies,
            seriesList = seriesList,
            searchCatalogIndex = searchCatalogIndex,
            activeSeriesDetail = activeSeriesDetail,
            selectedTab = selectedTab,
            selectedOrigin = selectedOrigin,
            selectedCategory = selectedCategory,
            searchQuery = searchQuery,
            favoriteChannelIds = favoriteChannelIds,
            favoriteMovieIds = favoriteMovieIds,
            favoriteSeriesIds = favoriteSeriesIds,
            recentChannelIds = recentChannelIds,
            activeStreamUrl = activeStreamUrl,
            activeStreamTitle = activeStreamTitle,
            activeChannel = activeChannel,
            isLiveStream = isLiveStream,
            isFullscreen = isFullscreen,
            isResolvingStream = isResolvingStream,
            statusNotice = statusNotice,
            customErrorMessage = customErrorMessage,
            imageLoader = imageLoader,
            onSelectTab = { tab ->
                if (tab == MainTab.REFRESH) {
                    triggerRefreshCatalog()
                } else {
                    selectedTab = tab
                    activeSeriesDetail = null
                }
            },
            onSelectOrigin = { selectedOrigin = it },
            onSelectCategory = { selectedCategory = it },
            onSearchQueryChange = { searchQuery = it },
            onStartVoiceSearch = { startVoiceSearch() },
            onToggleChannelFavorite = { chId ->
                favoriteChannelIds = FavoritesManager.toggleChannelFavorite(context, chId)
            },
            onToggleMovieFavorite = { mId ->
                favoriteMovieIds = FavoritesManager.toggleMovieFavorite(context, mId)
            },
            onToggleSeriesFavorite = { sId ->
                favoriteSeriesIds = FavoritesManager.toggleSeriesFavorite(context, sId)
            },
            onRefreshCatalog = { triggerRefreshCatalog() },
            onTuneChannel = { ch -> tuneChannel(ch, false) },
            onPlayVod = { id, url, title, cat, origin, src, res, poster ->
                playVod(id, url, title, cat, origin, src, res, poster)
            },
            onSelectSeries = { item -> loadSeriesDetail(item) },
            onCloseSeriesDetail = { activeSeriesDetail = null },
            onSetFullscreen = { fs ->
                isFullscreen = fs
                if (!fs && (!isLiveStream || isRestartedVodMode)) {
                    isRestartedVodMode = false
                    activeStreamUrl = null
                    playerController.releaseDecodersForCatalogReturn()
                    AppRuntimeResources.purgeImageMemoryCache(context)
                }
            }
        )
    }
}
