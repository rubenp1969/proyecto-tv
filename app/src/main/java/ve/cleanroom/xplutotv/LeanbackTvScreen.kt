@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class
)

package ve.cleanroom.xplutotv

import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import coil.ImageLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

private val BgObsidian = Color(0xFF080B12)
private val RailBg = Color(0xFF0F172A)
private val PanelBg = Color(0xFF111A2E)
private val CardBg = Color(0xFF17223B)
private val CardActiveBg = Color(0xFF213052)
private val FocusBorderCyan = Color(0xFF88D6F2)

private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")

private fun tvNormalizeText(raw: String): String {
    val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
    return decomposed.replace(DIACRITICS_REGEX, "").lowercase().trim()
}

@Composable
fun LeanbackTvScreen(
    playerController: ManagedPlayerController,
    playbackState: PlaybackUiState,
    telemetry: PlayerTelemetry,
    isLoading: Boolean,
    isRefreshing: Boolean,
    isLoadingSeriesDetail: Boolean,
    catalogSourceLabel: String,
    hudBandwidthEnabled: Boolean,
    sleepTimerMinutes: Int,
    sleepRemainingMin: Int,
    epgByChannel: Map<String, List<EpgProgram>>,
    epgCoveragePct: Double,
    v1RescuedCount: Int,
    resolutionCache: Map<String, String>,
    channels: List<ChannelItem>,
    movies: List<MovieItem>,
    seriesList: List<SeriesIndexItem>,
    searchCatalogIndex: SearchCatalogIndex = SearchCatalogIndex(),
    activeSeriesDetail: SeriesDetailResponse?,
    selectedTab: MainTab,
    selectedOrigin: String,
    selectedCategory: String,
    searchQuery: String,
    favoriteChannelIds: Set<String>,
    favoriteMovieIds: Set<String>,
    favoriteSeriesIds: Set<String>,
    recentChannelIds: List<String>,
    hasPreviousChannel: Boolean,
    activeStreamTitle: String,
    activeStreamCategory: String,
    activeStreamOrigin: String,
    activeStreamSource: String,
    activeStreamNativeRes: String,
    activeStreamIsAbr: Boolean,
    activeStreamLogo: String?,
    activeChannel: ChannelItem?,
    isLiveStream: Boolean,
    isFullscreen: Boolean,
    streamSources: List<StreamSourceCandidate> = emptyList(),
    activeSourceIndex: Int = 0,
    isResolvingStream: Boolean = false,
    statusNotice: String? = null,
    customErrorMessage: String? = null,
    isRestartedVod: Boolean = false,
    activeVodSynopsis: String = "",
    activeStreamId: String = "",
    aspectMode: VideoAspectMode = VideoAspectMode.ORIGINAL_4_3,
    activeVodFavoriteType: FavoriteEntityType? = null,
    activeVodFavoriteId: String? = null,
    hasPrevEpisode: Boolean = false,
    hasNextEpisode: Boolean = false,
    nextEpisodeTitle: String = "",
    imageLoader: ImageLoader,
    onSelectTab: (MainTab) -> Unit,
    onSelectOrigin: (String) -> Unit,
    onSelectCategory: (String) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onStartVoiceSearch: () -> Unit,
    onToggleChannelFavorite: (String) -> Unit,
    onToggleMovieFavorite: (String) -> Unit,
    onToggleSeriesFavorite: (String) -> Unit,
    onToggleHudBandwidth: () -> Unit,
    onCycleSleepTimer: () -> Unit,
    onCycleAspectMode: () -> Unit = {},
    onRefreshCatalog: () -> Unit,
    onPreviewChannelFocus: (ChannelItem) -> Unit,
    onTuneChannel: (ChannelItem, Boolean) -> Unit,
    onTuneAndFullscreen: (ChannelItem) -> Unit,
    onSwitchPreviousChannel: () -> Unit,
    onZapRelative: (Int) -> Unit,
    onSelectSource: (Int) -> Unit = {},
    onRestartMatchingVod: (VodRestartMatch) -> Unit = {},
    onReturnToLive: () -> Unit = {},
    onSkipPreviousEpisode: () -> Unit = {},
    onSkipNextEpisode: () -> Unit = {},
    onPlayVod: (id: String, url: String, title: String, category: String, origin: String, source: String, nativeRes: String, poster: String?) -> Unit,
    onPlayVodWithSynopsis: (id: String, url: String, title: String, category: String, origin: String, source: String, nativeRes: String, poster: String?, synopsis: String, favType: FavoriteEntityType?, favId: String?) -> Unit = { id, url, title, cat, origin, src, res, poster, _, _, _ ->
        onPlayVod(id, url, title, cat, origin, src, res, poster)
    },
    onPlaySeriesPlaylist: (playlist: List<SeriesEpisodeEntry>, index: Int) -> Unit = { _, _ -> },
    onSelectSeries: (SeriesIndexItem) -> Unit,
    onCloseSeriesDetail: () -> Unit,
    onSetFullscreen: (Boolean) -> Unit,
    onExitApp: () -> Unit
) {
    val context = LocalContext.current
    val exoPlayer = playerController.exoPlayer
    var osdTrigger by remember { mutableIntStateOf(0) }
    var showOsd by remember { mutableStateOf(true) }
    var isVodPaused by remember { mutableStateOf(false) }
    var currentPositionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var bufferedPositionMs by remember { mutableLongStateOf(0L) }

    var showDisplayOverlay by remember { mutableStateOf(false) }
    var showInfoOverlay by remember { mutableStateOf(false) }
    var showEpgOverlay by remember { mutableStateOf(false) }
    var showSpeedOverlay by remember { mutableStateOf(false) }
    var showCcOverlay by remember { mutableStateOf(false) }
    var lastBackHandledMs by remember { mutableLongStateOf(0L) }
    var rootBackPressMs by remember { mutableLongStateOf(0L) }

    val clockShort = rememberFormattedClock("HH:mm")
    val clockFull = rememberFormattedClock("HH:mm:ss")
    val spanishDateText = rememberSpanishDateString()
    val normQuery = remember(searchQuery) { tvNormalizeText(searchQuery) }
    var nowEpochSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1000L) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowEpochSec = System.currentTimeMillis() / 1000L
        }
    }

    val channelFocusRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    val quickActionFocusRequester = remember { FocusRequester() }
    var lastFocusedChannelIndex by remember { mutableIntStateOf(0) }
    var isQuickPanelFocused by remember { mutableStateOf(false) }
    var wasFullscreen by remember { mutableStateOf(false) }
    var wasOverlayOpen by remember { mutableStateOf(false) }

    val activeChannelPrograms = remember(activeChannel?.id, epgByChannel) {
        EpgRepository.resolveChannelEpg(activeChannel, epgByChannel)
    }
    val (currentActiveProgram, upcomingActivePrograms) = remember(activeChannelPrograms, nowEpochSec) {
        EpgRepository.currentAndUpcoming(activeChannelPrograms, nowEpochSec)
    }

    val visibleChannels = remember(channels, selectedOrigin, selectedCategory, favoriteChannelIds, normQuery) {
        channels.filter { ch ->
            val matchOrigin = selectedOrigin == "TODOS" || ch.effectiveCountry == selectedOrigin
            val matchCat = when (selectedCategory) {
                "Todas" -> true
                "★ Favoritos" -> ch.id in favoriteChannelIds
                else -> ch.cat == selectedCategory
            }
            val matchSearch = normQuery.isBlank() ||
                tvNormalizeText("${ch.name} ${ch.cat} ${ch.effectiveCountry} ${ch.effectiveSource}").contains(normQuery)
            matchOrigin && matchCat && matchSearch
        }
    }

    val categoriesWithCount = remember(channels, selectedOrigin, favoriteChannelIds, normQuery) {
        val base = channels.filter { ch ->
            (selectedOrigin == "TODOS" || ch.effectiveCountry == selectedOrigin) &&
                (normQuery.isBlank() || tvNormalizeText("${ch.name} ${ch.cat} ${ch.effectiveCountry} ${ch.effectiveSource}").contains(normQuery))
        }
        val counts = base.groupingBy { it.cat }.eachCount()
        val favCount = base.count { it.id in favoriteChannelIds }
        val ordered = CatalogConstants.CATEGORY_ORDER.filter { it !in setOf("Todas", "★ Favoritos") }
        val extras = counts.keys.filter { it !in ordered }.sorted()
        buildList {
            add("Todas" to base.size)
            add("★ Favoritos" to favCount)
            (ordered + extras).forEach { cat ->
                val c = counts[cat] ?: 0
                if (c > 0) add(cat to c)
            }
        }
    }

    val filteredMovies = remember(movies, selectedOrigin, selectedCategory, favoriteMovieIds, normQuery) {
        movies.filter { m ->
            val matchOrigin = selectedOrigin == "TODOS" || m.effectiveCountry == selectedOrigin
            val matchCat = when (selectedCategory) {
                "Todas" -> true
                "★ Favoritos" -> m.id in favoriteMovieIds
                "Cine Clásico", "Cine", "Documentales", "Infantil" -> m.effectiveGenre == selectedCategory
                else -> true
            }
            val matchSearch = normQuery.isBlank() ||
                tvNormalizeText("${m.title} ${m.effectiveGenre} ${m.effectiveCountry} ${m.synopsis} ${m.source}").contains(normQuery)
            matchOrigin && matchCat && matchSearch
        }
    }

    val filteredSeries = remember(seriesList, selectedOrigin, selectedCategory, favoriteSeriesIds, normQuery) {
        seriesList.filter { s ->
            val matchOrigin = selectedOrigin == "TODOS" || s.effectiveCountry == selectedOrigin
            val matchCat = when (selectedCategory) {
                "Todas" -> true
                "★ Favoritos" -> s.id in favoriteSeriesIds
                "Series y Novelas", "Infantil", "Documentales", "Cine Clásico" -> s.effectiveGenre == selectedCategory
                else -> true
            }
            val matchSearch = normQuery.isBlank() ||
                tvNormalizeText("${s.title} ${s.effectiveGenre} ${s.effectiveCountry} ${s.synopsis} ${s.source}").contains(normQuery)
            matchOrigin && matchCat && matchSearch
        }
    }

    val favChannels = remember(channels, favoriteChannelIds) { channels.filter { it.id in favoriteChannelIds } }
    val favMovies = remember(movies, favoriteMovieIds) { movies.filter { it.id in favoriteMovieIds } }
    val favSeries = remember(seriesList, favoriteSeriesIds) { seriesList.filter { it.id in favoriteSeriesIds } }

    val recentChannels = remember(channels, recentChannelIds) {
        val byId = channels.associateBy { it.id }
        recentChannelIds.mapNotNull { byId[it] }
    }

    val fullscreenFocusRequester = remember { FocusRequester() }
    val firstOsdButtonFocusRequester = remember { FocusRequester() }
    val playPauseFocusRequester = remember { FocusRequester() }
    var osdButtonsHaveFocus by remember { mutableStateOf(false) }
    var osdFocusRequestTick by remember { mutableIntStateOf(0) }
    val channelListState = rememberLazyListState()

    val matchingVodForCurrentEpg = remember(currentActiveProgram?.title, movies, seriesList, activeChannel?.id) {
        if (activeChannel != null) {
            CatalogRepository.findMatchingVodForEpg(currentActiveProgram, movies, seriesList)
        } else null
    }

    var showAutoNextCard by remember(activeStreamId) { mutableStateOf(false) }
    var autoNextCountdownSec by remember(activeStreamId) { mutableIntStateOf(15) }
    var autoNextDismissed by remember(activeStreamId) { mutableStateOf(false) }
    var rawExoPlaybackState by remember { mutableIntStateOf(Player.STATE_IDLE) }
    var playerHasPrevMedia by remember(activeStreamId, hasPrevEpisode) { mutableStateOf(hasPrevEpisode) }
    var playerHasNextMedia by remember(activeStreamId, hasNextEpisode) { mutableStateOf(hasNextEpisode) }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(exoPlayer, isFullscreen, isLiveStream, isRestartedVod, hasNextEpisode, activeStreamId) {
        if (!isFullscreen) {
            isVodPaused = false
            showAutoNextCard = false
            return@LaunchedEffect
        }
        while (isFullscreen) {
            if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                rawExoPlaybackState = exoPlayer.playbackState
                if (!isLiveStream || isRestartedVod) {
                    currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                    durationMs = exoPlayer.duration.coerceAtLeast(0L)
                    bufferedPositionMs = exoPlayer.bufferedPosition.coerceAtLeast(0L)
                    playerHasPrevMedia = exoPlayer.hasPreviousMediaItem() || hasPrevEpisode
                    playerHasNextMedia = exoPlayer.hasNextMediaItem() || hasNextEpisode
                    if (exoPlayer.playbackState == Player.STATE_READY) {
                        isVodPaused = !exoPlayer.isPlaying
                    }
                    if ((playerHasNextMedia || hasNextEpisode) && !isRestartedVod && !autoNextDismissed) {
                        val shouldShow = (durationMs > 15_000L && currentPositionMs > 0L && currentPositionMs >= durationMs - 15_000L) ||
                            rawExoPlaybackState == Player.STATE_ENDED
                        if (shouldShow && !showAutoNextCard) {
                            autoNextCountdownSec = 15
                            showAutoNextCard = true
                        }
                    }
                }
            }
            delay(if (!isLiveStream || isRestartedVod) 300L else 2000L)
        }
    }

    LaunchedEffect(showAutoNextCard, activeStreamId, isFullscreen) {
        if (showAutoNextCard && isFullscreen) {
            while (autoNextCountdownSec > 0 && showAutoNextCard && isFullscreen) {
                delay(1_000L)
                if (!isVodPaused && showAutoNextCard) {
                    autoNextCountdownSec -= 1
                }
            }
            if (autoNextCountdownSec <= 0 && showAutoNextCard && isFullscreen) {
                showAutoNextCard = false
                if (exoPlayer.hasNextMediaItem()) {
                    exoPlayer.seekToNextMediaItem()
                    exoPlayer.playWhenReady = true
                } else {
                    onSkipNextEpisode()
                }
            }
        }
    }

    val anyOverlayOpen = showDisplayOverlay || showInfoOverlay || showEpgOverlay || showSpeedOverlay || showCcOverlay

    val isVodNow = !isLiveStream || isRestartedVod

    LaunchedEffect(showOsd, isFullscreen, osdTrigger, activeStreamTitle, isVodPaused, anyOverlayOpen) {
        if (isFullscreen && showOsd) {
            if (!isVodPaused && !anyOverlayOpen) {
                delay(5_000L)
                showOsd = false
                osdButtonsHaveFocus = false
            }
        }
    }

    LaunchedEffect(showOsd, isFullscreen, anyOverlayOpen) {
        if (isFullscreen && !showOsd && !anyOverlayOpen) {
            osdButtonsHaveFocus = false
            delay(30L)
            runCatching { fullscreenFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(osdFocusRequestTick) {
        if (osdFocusRequestTick > 0 && isFullscreen && showOsd && !anyOverlayOpen) {
            delay(50L)
            if (isVodNow) {
                runCatching { playPauseFocusRequester.requestFocus() }
            } else {
                runCatching { firstOsdButtonFocusRequester.requestFocus() }
            }
        }
    }

    LaunchedEffect(showOsd, isFullscreen) {
        if (showOsd && isFullscreen && !anyOverlayOpen) {
            delay(50L)
            if (isVodNow) {
                runCatching { playPauseFocusRequester.requestFocus() }
            } else {
                runCatching { firstOsdButtonFocusRequester.requestFocus() }
            }
        }
    }

    LaunchedEffect(isFullscreen) {
        if (isFullscreen) {
            wasFullscreen = true
            osdButtonsHaveFocus = false
            runCatching { fullscreenFocusRequester.requestFocus() }
        } else if (wasFullscreen) {
            wasFullscreen = false
            osdButtonsHaveFocus = false
            delay(80L)
            if (selectedTab == MainTab.LIVE) {
                val idx = visibleChannels.indexOfFirst { it.id == activeChannel?.id }
                    .takeIf { it >= 0 } ?: lastFocusedChannelIndex
                runCatching { channelFocusRequesters[idx]?.requestFocus() }
            }
        }
    }

    LaunchedEffect(anyOverlayOpen) {
        if (anyOverlayOpen) {
            wasOverlayOpen = true
        } else if (wasOverlayOpen) {
            wasOverlayOpen = false
            delay(60L)
            if (isFullscreen) {
                osdButtonsHaveFocus = false
                osdTrigger++
                runCatching { fullscreenFocusRequester.requestFocus() }
            } else if (selectedTab == MainTab.LIVE) {
                runCatching { channelFocusRequesters[lastFocusedChannelIndex]?.requestFocus() }
            }
        }
    }

    LaunchedEffect(activeChannel?.id, visibleChannels) {
        val idx = visibleChannels.indexOfFirst { it.id == activeChannel?.id }
        if (idx >= 0) {
            lastFocusedChannelIndex = idx
            runCatching { channelListState.animateScrollToItem(idx) }
        }
    }

    // Único HierarchicalTvBackHandler determinista con anti-rebote de 200 ms
    BackHandler(enabled = true) {
        val now = System.currentTimeMillis()
        if (now - lastBackHandledMs < 200L) {
            return@BackHandler
        }
        lastBackHandledMs = now

        // 1. Cerrar overlays (Display -> Info -> EPG -> Selector Velocidad / Motor / CC)
        if (showDisplayOverlay) {
            showDisplayOverlay = false
            return@BackHandler
        }
        if (showInfoOverlay) {
            showInfoOverlay = false
            return@BackHandler
        }
        if (showEpgOverlay) {
            showEpgOverlay = false
            return@BackHandler
        }
        if (showSpeedOverlay) {
            showSpeedOverlay = false
            return@BackHandler
        }
        if (showCcOverlay) {
            showCcOverlay = false
            return@BackHandler
        }
        if (showAutoNextCard) {
            showAutoNextCard = false
            autoNextDismissed = true
            return@BackHandler
        }

        // 2. Cerrar OSD si isFullscreen && showOsd
        if (isFullscreen && showOsd) {
            showOsd = false
            osdButtonsHaveFocus = false
            runCatching { fullscreenFocusRequester.requestFocus() }
            return@BackHandler
        }

        // 3. Salir de isFullscreen (si era Restart VOD, llamar onReturnToLive)
        if (isFullscreen) {
            if (isRestartedVod) {
                onReturnToLive()
            }
            onSetFullscreen(false)
            return@BackHandler
        }

        // 4. Cerrar detalle de serie (activeSeriesDetail != null)
        if (activeSeriesDetail != null) {
            onCloseSeriesDetail()
            return@BackHandler
        }

        // 5. Si selectedTab == MainTab.SEARCH: si searchQuery.isNotBlank() limpiarlo; si no, volver a MainTab.LIVE
        if (selectedTab == MainTab.SEARCH) {
            if (searchQuery.isNotBlank()) {
                onSearchQueryChange("")
            } else {
                onSelectTab(MainTab.LIVE)
            }
            return@BackHandler
        }

        // 6. Si selectedTab != MainTab.LIVE: volver a MainTab.LIVE
        if (selectedTab != MainTab.LIVE) {
            onSelectTab(MainTab.LIVE)
            return@BackHandler
        }

        // 7. Si isQuickPanelFocused: ponerlo en false y devolver foco a la lista de canales
        if (isQuickPanelFocused) {
            isQuickPanelFocused = false
            runCatching { channelFocusRequesters[lastFocusedChannelIndex]?.requestFocus() }
            return@BackHandler
        }

        // 8. En raíz: doble pulsación con ventana estricta 400L..2200L ms para invocar requestCleanExit
        val elapsed = now - rootBackPressMs
        if (elapsed in 400L..2200L) {
            onExitApp()
        } else {
            rootBackPressMs = now
            Toast.makeText(context, "Pulsa Atrás de nuevo para salir", Toast.LENGTH_SHORT).show()
        }
    }

    val latestZap by rememberUpdatedState(onZapRelative)
    val latestIsFullscreen by rememberUpdatedState(isFullscreen)
    val latestIsLive by rememberUpdatedState(isLiveStream)
    var guidePreviewBounds by remember { mutableStateOf<Rect?>(null) }
    val density = LocalDensity.current
    val showGuidePlayerSlot = !isFullscreen && !isLoading && selectedTab == MainTab.LIVE && channels.isNotEmpty() && guidePreviewBounds != null

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(BgObsidian)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_CHANNEL_UP -> {
                        latestZap(-1)
                        osdTrigger++
                        true
                    }
                    KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                        latestZap(1)
                        osdTrigger++
                        true
                    }
                    else -> false
                }
            }
    ) {
        // Superficie ExoPlayer única y desacoplada en la raíz: nunca se destruye al navegar el menú o la guía
        val playerSurfaceModifier = when {
            isFullscreen -> Modifier
                .fillMaxSize()
                .zIndex(1f)
            showGuidePlayerSlot -> {
                val b = guidePreviewBounds!!
                Modifier
                    .offset { IntOffset(b.left.roundToInt(), b.top.roundToInt()) }
                    .size(with(density) { b.width.toDp() }, with(density) { b.height.toDp() })
                    .clip(RoundedCornerShape(12.dp))
                    .zIndex(2f)
            }
            else -> Modifier
                .offset { IntOffset(-200, -200) }
                .size(1.dp)
                .graphicsLayer { alpha = 0f }
                .zIndex(-1f)
        }
        Media3PlayerSurface(
            exoPlayer = exoPlayer,
            playbackState = playbackState,
            streamTitle = activeStreamTitle,
            streamMeta = activeStreamOrigin,
            isLive = if (isFullscreen) isLiveStream else true,
            useNativeController = false,
            hudBandwidthEnabled = hudBandwidthEnabled,
            telemetry = telemetry,
            isAbrSource = activeStreamIsAbr,
            clockText = clockShort,
            sleepRemainingMin = sleepRemainingMin,
            isFullscreen = isFullscreen,
            isResolvingStream = isResolvingStream,
            statusNotice = statusNotice,
            customErrorMessage = customErrorMessage,
            aspectMode = aspectMode,
            playerController = playerController,
            modifier = playerSurfaceModifier
        )

        if (isFullscreen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(2f)
                    .focusRequester(fullscreenFocusRequester)
                    .focusable()
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown || !latestIsFullscreen) return@onPreviewKeyEvent false
                        if (anyOverlayOpen) return@onPreviewKeyEvent false

                        // Cuando el OSD está visible, PROHIBIDO interceptar teclas a nivel contenedor:
                        // deben fluir libremente a los botones enfocables de la barra OSD.
                        if (showOsd) {
                            return@onPreviewKeyEvent false
                        }

                        val isVodMode = !latestIsLive || isRestartedVod

                        when (event.nativeKeyEvent.keyCode) {
                            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                showOsd = true
                                osdTrigger++
                                osdFocusRequestTick++
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_LEFT -> {
                                if (isVodMode) {
                                    val target = (exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L)
                                    exoPlayer.seekTo(target)
                                    currentPositionMs = target
                                    showOsd = true
                                    osdTrigger++
                                    osdFocusRequestTick++
                                    true
                                } else {
                                    showOsd = true
                                    osdTrigger++
                                    osdFocusRequestTick++
                                    true
                                }
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (isVodMode) {
                                    val maxDur = exoPlayer.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                                    val target = (exoPlayer.currentPosition + 10_000L).coerceAtMost(maxDur)
                                    exoPlayer.seekTo(target)
                                    currentPositionMs = target
                                    showOsd = true
                                    osdTrigger++
                                    osdFocusRequestTick++
                                    true
                                } else {
                                    showOsd = true
                                    osdTrigger++
                                    osdFocusRequestTick++
                                    true
                                }
                            }
                            KeyEvent.KEYCODE_DPAD_UP -> {
                                if (!isVodMode) {
                                    osdButtonsHaveFocus = false
                                    runCatching { fullscreenFocusRequester.requestFocus() }
                                    latestZap(-1)
                                    showOsd = true
                                    osdTrigger++
                                    true
                                } else {
                                    showOsd = true
                                    osdTrigger++
                                    osdFocusRequestTick++
                                    true
                                }
                            }
                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                if (!isVodMode) {
                                    osdButtonsHaveFocus = false
                                    runCatching { fullscreenFocusRequester.requestFocus() }
                                    latestZap(1)
                                    showOsd = true
                                    osdTrigger++
                                    true
                                } else {
                                    showOsd = true
                                    osdTrigger++
                                    osdFocusRequestTick++
                                    true
                                }
                            }
                            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                                if (exoPlayer.isPlaying) {
                                    exoPlayer.pause()
                                    isVodPaused = true
                                } else {
                                    exoPlayer.play()
                                    isVodPaused = false
                                }
                                showOsd = true
                                osdTrigger++
                                osdFocusRequestTick++
                                true
                            }
                            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                                if (isVodMode) {
                                    val target = (exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L)
                                    exoPlayer.seekTo(target)
                                    currentPositionMs = target
                                    showOsd = true
                                    osdTrigger++
                                    osdFocusRequestTick++
                                    true
                                } else false
                            }
                            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                                if (isVodMode) {
                                    val maxDur = exoPlayer.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                                    val target = (exoPlayer.currentPosition + 10_000L).coerceAtMost(maxDur)
                                    exoPlayer.seekTo(target)
                                    currentPositionMs = target
                                    showOsd = true
                                    osdTrigger++
                                    osdFocusRequestTick++
                                    true
                                } else false
                            }
                            else -> false
                        }
                    }
            ) {
                val chNumber = activeChannel?.let { ch ->
                    val idx = visibleChannels.indexOfFirst { it.id == ch.id }
                    if (idx >= 0) idx + 1 else null
                }
                val isCurrentItemFav = when {
                    activeChannel != null -> activeChannel.id in favoriteChannelIds
                    activeVodFavoriteType == FavoriteEntityType.SERIES && !activeVodFavoriteId.isNullOrBlank() ->
                        activeVodFavoriteId in favoriteSeriesIds
                    activeVodFavoriteType == FavoriteEntityType.MOVIES && !activeVodFavoriteId.isNullOrBlank() ->
                        activeVodFavoriteId in favoriteMovieIds
                    else -> false
                }

                MagisFullscreenOsd(
                    visible = showOsd && !anyOverlayOpen,
                    channelNumber = chNumber,
                    channelLogo = activeStreamLogo ?: activeChannel?.logo,
                    title = activeStreamTitle,
                    category = activeStreamCategory.ifBlank { if (isLiveStream) "TV en Vivo" else "VOD" },
                    origin = activeStreamOrigin,
                    sourceLabel = activeStreamSource,
                    beltLabel = activeChannel?.effectiveBelt.orEmpty(),
                    nativeRes = activeStreamNativeRes,
                    currentEpgProgram = currentActiveProgram,
                    upcomingEpgPrograms = upcomingActivePrograms,
                    telemetry = telemetry,
                    isLive = isLiveStream,
                    isPaused = isVodPaused,
                    isFavorite = isCurrentItemFav,
                    canRestartVod = matchingVodForCurrentEpg != null,
                    isRestartedVod = isRestartedVod,
                    sourcesCount = streamSources.size.coerceAtLeast(1),
                    activeSourceIndex = activeSourceIndex,
                    currentPositionMs = currentPositionMs,
                    durationMs = durationMs,
                    bufferedPositionMs = bufferedPositionMs,
                    spanishDateText = spanishDateText,
                    clockText = clockFull,
                    imageLoader = imageLoader,
                    firstButtonFocusRequester = firstOsdButtonFocusRequester,
                    playPauseFocusRequester = playPauseFocusRequester,
                    aspectMode = aspectMode,
                    onCycleAspectMode = {
                        osdTrigger++
                        onCycleAspectMode()
                    },
                    onSeekTo = { target ->
                        osdTrigger++
                        exoPlayer.seekTo(target)
                        currentPositionMs = target
                    },
                    onFirstButtonLeft = {
                        showOsd = false
                        osdButtonsHaveFocus = false
                    },
                    onButtonFocusMoved = {
                        osdButtonsHaveFocus = true
                        osdTrigger++
                    },
                    onOpenInfoSources = {
                        osdTrigger++
                        showInfoOverlay = true
                    },
                    onToggleFavorite = {
                        osdTrigger++
                        when {
                            activeChannel != null -> {
                                val wasFav = activeChannel.id in favoriteChannelIds
                                onToggleChannelFavorite(activeChannel.id)
                                Toast.makeText(
                                    context,
                                    if (wasFav) "Eliminado de Favoritos" else "★ Agregado a Favoritos",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            activeVodFavoriteType == FavoriteEntityType.SERIES && !activeVodFavoriteId.isNullOrBlank() -> {
                                val wasFav = activeVodFavoriteId in favoriteSeriesIds
                                onToggleSeriesFavorite(activeVodFavoriteId)
                                Toast.makeText(
                                    context,
                                    if (wasFav) "Serie eliminada de Favoritos" else "★ Serie agregada a Favoritos",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            activeVodFavoriteType == FavoriteEntityType.MOVIES && !activeVodFavoriteId.isNullOrBlank() -> {
                                val wasFav = activeVodFavoriteId in favoriteMovieIds
                                onToggleMovieFavorite(activeVodFavoriteId)
                                Toast.makeText(
                                    context,
                                    if (wasFav) "Película eliminada de Favoritos" else "★ Película agregada a Favoritos",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    },
                    onToggleRestartVodOrLive = {
                        osdTrigger++
                        if (isRestartedVod) {
                            onReturnToLive()
                        } else {
                            matchingVodForCurrentEpg?.let { match ->
                                onRestartMatchingVod(match)
                            }
                        }
                    },
                    hasPrevEpisode = !isLiveStream && !isRestartedVod && (exoPlayer.hasPreviousMediaItem() || playerHasPrevMedia),
                    hasNextEpisode = !isLiveStream && !isRestartedVod && (exoPlayer.hasNextMediaItem() || playerHasNextMedia),
                    onSkipPrevious = {
                        osdTrigger++
                        if (exoPlayer.hasPreviousMediaItem()) {
                            exoPlayer.seekToPreviousMediaItem()
                            exoPlayer.playWhenReady = true
                        } else {
                            onSkipPreviousEpisode()
                        }
                    },
                    onSkipNext = {
                        osdTrigger++
                        showAutoNextCard = false
                        if (exoPlayer.hasNextMediaItem()) {
                            exoPlayer.seekToNextMediaItem()
                            exoPlayer.playWhenReady = true
                        } else {
                            onSkipNextEpisode()
                        }
                    },
                    onReplay10 = {
                        osdTrigger++
                        val target = (currentPositionMs - 10_000L).coerceAtLeast(0L)
                        exoPlayer.seekTo(target)
                        currentPositionMs = target
                    },
                    onForward10 = {
                        osdTrigger++
                        val target = (currentPositionMs + 10_000L).coerceAtMost(durationMs)
                        exoPlayer.seekTo(target)
                        currentPositionMs = target
                    },
                    onTogglePlayPause = {
                        osdTrigger++
                        if (exoPlayer.isPlaying) {
                            exoPlayer.pause()
                            isVodPaused = true
                        } else {
                            exoPlayer.play()
                            isVodPaused = false
                        }
                    },
                    onOpenSpeedSelector = {
                        osdTrigger++
                        showSpeedOverlay = true
                    },
                    onToggleEngine = {
                        osdTrigger++
                        val nextMode = if (telemetry.engineMode == PlayerEngineMode.ENGINE_1_HW) PlayerEngineMode.ENGINE_2_COMPAT else PlayerEngineMode.ENGINE_1_HW
                        playerController.switchEngine(nextMode)
                        Toast.makeText(context, "Cambiando a ${nextMode.title}...", Toast.LENGTH_SHORT).show()
                    },
                    onOpenCcMenu = {
                        osdTrigger++
                        showCcOverlay = true
                    }
                )

                if (showAutoNextCard && (playerHasNextMedia || hasNextEpisode) && !anyOverlayOpen) {
                    val autoNextPlayFocus = remember { FocusRequester() }
                    LaunchedEffect(showAutoNextCard) {
                        delay(80L)
                        runCatching { autoNextPlayFocus.requestFocus() }
                    }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 36.dp, bottom = if (showOsd) 168.dp else 44.dp)
                            .widthIn(min = 320.dp, max = 420.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xF00B1220))
                            .border(2.dp, Color(0xFFFFD700), RoundedCornerShape(14.dp))
                            .padding(16.dp)
                    ) {
                        Text(
                            text = "Siguiente capítulo en: ${autoNextCountdownSec}s",
                            color = Color(0xFFFFD700),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        if (nextEpisodeTitle.isNotBlank()) {
                            Text(
                                text = nextEpisodeTitle,
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            TvActionButton(
                                label = "▶ Siguiente",
                                highlighted = true,
                                focusRequester = autoNextPlayFocus,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    showAutoNextCard = false
                                    if (exoPlayer.hasNextMediaItem()) {
                                        exoPlayer.seekToNextMediaItem()
                                        exoPlayer.playWhenReady = true
                                    } else {
                                        onSkipNextEpisode()
                                    }
                                }
                            )
                            TvActionButton(
                                label = "✕ Cancelar",
                                highlighted = false,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    showAutoNextCard = false
                                    autoNextDismissed = true
                                }
                            )
                        }
                    }
                }
            }
        } else {
            Row(modifier = Modifier.fillMaxSize()) {
                PlutoSidebarRail(
                    selectedTab = selectedTab,
                    isRefreshing = isRefreshing,
                    favCount = favChannels.size + favMovies.size + favSeries.size,
                    recentsCount = recentChannels.size,
                    liveCount = channels.size,
                    vodMoviesCount = movies.size,
                    vodSeriesCount = seriesList.size,
                    clockShort = clockShort,
                    onSelectTab = onSelectTab
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (selectedTab in setOf(MainTab.LIVE, MainTab.MOVIES, MainTab.SERIES)) {
                        CombinableCountryCategoryHeader(
                            selectedOrigin = selectedOrigin,
                            selectedCategory = selectedCategory,
                            categoriesWithCount = categoriesWithCount,
                            spanishDateText = spanishDateText,
                            clockShort = clockShort,
                            onSelectOrigin = onSelectOrigin,
                            onSelectCategory = onSelectCategory
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        if (isLoading && channels.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            }
                        } else {
                            when (selectedTab) {
                                MainTab.SEARCH -> {
                                    UnifiedSearchTvScreen(
                                        searchQuery = searchQuery,
                                        searchCatalogIndex = searchCatalogIndex,
                                        channels = channels,
                                        movies = movies,
                                        seriesList = seriesList,
                                        epgByChannel = epgByChannel,
                                        nowEpochSec = nowEpochSec,
                                        resolutionCache = resolutionCache,
                                        favoriteChannelIds = favoriteChannelIds,
                                        imageLoader = imageLoader,
                                        onSearchQueryChange = onSearchQueryChange,
                                        onStartVoiceSearch = onStartVoiceSearch,
                                        onSelectChannel = { ch -> onTuneAndFullscreen(ch) },
                                        onSelectMovie = { mov ->
                                            val y = if (mov.year > 0) " (${mov.year})" else ""
                                            onPlayVodWithSynopsis(
                                                mov.id,
                                                mov.effectiveUrl,
                                                "${mov.title}$y",
                                                mov.effectiveGenre,
                                                mov.effectiveCountry,
                                                mov.source,
                                                mov.res,
                                                mov.poster,
                                                mov.synopsis,
                                                FavoriteEntityType.MOVIES,
                                                mov.id
                                            )
                                        },
                                        onSelectSeries = { ser ->
                                            onSelectTab(MainTab.SERIES)
                                            onSelectSeries(ser)
                                        }
                                    )
                                }

                                MainTab.FAVORITES -> {
                                    MagisFavoritesLeanback(
                                        favChannels = favChannels,
                                        favMovies = favMovies,
                                        favSeries = favSeries,
                                        epgByChannel = epgByChannel,
                                        nowEpochSec = nowEpochSec,
                                        resolutionCache = resolutionCache,
                                        imageLoader = imageLoader,
                                        onTuneChannel = { ch -> onTuneAndFullscreen(ch) },
                                        onPlayMovie = { mov ->
                                            val y = if (mov.year > 0) " (${mov.year})" else ""
                                            onPlayVodWithSynopsis(
                                                mov.id,
                                                mov.effectiveUrl,
                                                "${mov.title}$y",
                                                mov.effectiveGenre,
                                                mov.effectiveCountry,
                                                mov.source,
                                                mov.res,
                                                mov.poster,
                                                mov.synopsis,
                                                FavoriteEntityType.MOVIES,
                                                mov.id
                                            )
                                        },
                                        onSelectSeries = { ser ->
                                            onSelectTab(MainTab.SERIES)
                                            onSelectSeries(ser)
                                        }
                                    )
                                }

                                MainTab.RECENTS -> {
                                    RecentsTvScreen(
                                        recentChannels = recentChannels,
                                        epgByChannel = epgByChannel,
                                        nowEpochSec = nowEpochSec,
                                        resolutionCache = resolutionCache,
                                        favoriteChannelIds = favoriteChannelIds,
                                        imageLoader = imageLoader,
                                        onTuneChannel = { ch -> onTuneAndFullscreen(ch) }
                                    )
                                }

                                MainTab.LIVE -> {
                                    PlutoLiveGuideLayout(
                                        playerController = playerController,
                                        playbackState = playbackState,
                                        telemetry = telemetry,
                                        hudBandwidthEnabled = hudBandwidthEnabled,
                                        sleepRemainingMin = sleepRemainingMin,
                                        clockShort = clockShort,
                                        isResolvingStream = isResolvingStream,
                                        statusNotice = statusNotice,
                                        customErrorMessage = customErrorMessage,
                                        aspectMode = aspectMode,
                                        visibleChannels = visibleChannels,
                                        epgByChannel = epgByChannel,
                                        nowEpochSec = nowEpochSec,
                                        currentActiveProgram = currentActiveProgram,
                                        upcomingActivePrograms = upcomingActivePrograms,
                                        activeChannel = activeChannel,
                                        activeStreamTitle = activeStreamTitle,
                                        activeStreamOrigin = activeStreamOrigin,
                                        activeStreamSource = activeStreamSource,
                                        activeStreamNativeRes = activeStreamNativeRes,
                                        activeStreamIsAbr = activeStreamIsAbr,
                                        favoriteChannelIds = favoriteChannelIds,
                                        hasPreviousChannel = hasPreviousChannel,
                                        resolutionCache = resolutionCache,
                                        channelListState = channelListState,
                                        channelFocusRequesters = channelFocusRequesters,
                                        quickActionFocusRequester = quickActionFocusRequester,
                                        lastFocusedChannelIndex = lastFocusedChannelIndex,
                                        imageLoader = imageLoader,
                                        onChannelFocused = { idx, ch ->
                                            lastFocusedChannelIndex = idx
                                            isQuickPanelFocused = false
                                            onPreviewChannelFocus(ch)
                                        },
                                        onQuickPanelFocusChanged = { isQuickPanelFocused = it },
                                        onJumpToQuickActions = {
                                            runCatching { quickActionFocusRequester.requestFocus() }
                                        },
                                        onRestoreChannelFocus = {
                                            runCatching { channelFocusRequesters[lastFocusedChannelIndex]?.requestFocus() }
                                        },
                                        onTuneChannel = onTuneChannel,
                                        onEnterFullscreen = { onSetFullscreen(true) },
                                        onToggleFavorite = {
                                            activeChannel?.let { onToggleChannelFavorite(it.id) }
                                        },
                                        onOpenEpg = { showEpgOverlay = true },
                                        onOpenDisplay = { showDisplayOverlay = true },
                                        onOpenInfoAudio = { showInfoOverlay = true },
                                        onSwitchPreviousChannel = onSwitchPreviousChannel,
                                        onGoToVod = { onSelectTab(MainTab.MOVIES) },
                                        onPreviewBoundsChanged = { rect -> guidePreviewBounds = rect }
                                    )
                                }

                                MainTab.MOVIES -> {
                                    MagisMoviesLeanback(
                                        movies = filteredMovies,
                                        selectedOrigin = selectedOrigin,
                                        favoriteMovieIds = favoriteMovieIds,
                                        imageLoader = imageLoader,
                                        onToggleMovieFavorite = onToggleMovieFavorite,
                                        onPlayMovie = { movie ->
                                            val yearSuffix = if (movie.year > 0) " (${movie.year})" else ""
                                            onPlayVodWithSynopsis(
                                                movie.id,
                                                movie.effectiveUrl,
                                                "${movie.title}$yearSuffix",
                                                movie.effectiveGenre,
                                                movie.effectiveCountry,
                                                movie.source,
                                                movie.res,
                                                movie.poster,
                                                movie.synopsis,
                                                FavoriteEntityType.MOVIES,
                                                movie.id
                                            )
                                        }
                                    )
                                }

                                MainTab.SERIES -> {
                                    MagisSeriesLeanback(
                                        seriesList = filteredSeries,
                                        activeSeriesDetail = activeSeriesDetail,
                                        isLoadingSeriesDetail = isLoadingSeriesDetail,
                                        favoriteSeriesIds = favoriteSeriesIds,
                                        imageLoader = imageLoader,
                                        onSelectSeries = onSelectSeries,
                                        onCloseDetail = onCloseSeriesDetail,
                                        onToggleSeriesFavorite = onToggleSeriesFavorite,
                                        onPlaySeriesPlaylist = { playlist, idx ->
                                            onPlaySeriesPlaylist(playlist, idx)
                                        }
                                    )
                                }

                                MainTab.STATUS -> {
                                    StatusDashboardTvScreen(
                                        catalogSourceLabel = catalogSourceLabel,
                                        spanishDateText = spanishDateText,
                                        liveClockText = clockFull,
                                        telemetry = telemetry,
                                        hudBandwidthEnabled = hudBandwidthEnabled,
                                        sleepTimerMinutes = sleepTimerMinutes,
                                        epgCoveragePct = epgCoveragePct,
                                        v1RescuedCount = v1RescuedCount,
                                        channels = channels,
                                        moviesCount = movies.size,
                                        seriesCount = seriesList.size,
                                        favCount = favChannels.size + favMovies.size + favSeries.size,
                                        recentsCount = recentChannels.size,
                                        onToggleHudBandwidth = onToggleHudBandwidth,
                                        onCycleSleepTimer = onCycleSleepTimer,
                                        onRefreshCatalog = onRefreshCatalog
                                    )
                                }

                                MainTab.REFRESH -> Unit
                            }
                        }
                    }
                }
            }
        }

        // Overlay [🖥️ Display]
        Box(modifier = Modifier.fillMaxSize().zIndex(3f)) {
            DisplayOverlayPanel(
            visible = showDisplayOverlay,
            title = activeStreamTitle,
            sourceLabel = activeStreamSource,
            countryLabel = activeStreamOrigin,
            nativeRes = activeStreamNativeRes,
            currentEpgProgram = currentActiveProgram,
            telemetry = telemetry,
            hudBandwidthEnabled = hudBandwidthEnabled,
            sleepTimerMinutes = sleepTimerMinutes,
            spanishDateText = spanishDateText,
            liveClockText = clockFull,
            onToggleHudBandwidth = onToggleHudBandwidth,
            onCycleSleepTimer = onCycleSleepTimer,
            onSelectQuality = { h -> playerController.selectVideoQuality(h) },
            onClose = { showDisplayOverlay = false }
        )

        // Overlay [📅 Parrilla EPG]
        EpgScheduleOverlay(
            visible = showEpgOverlay,
            channelName = activeStreamTitle.ifBlank { "Guía EPG" },
            programs = activeChannelPrograms,
            onClose = { showEpgOverlay = false }
        )

        // Overlay [ℹ️ Info / Fuentes / Audio]
        TrackAndInfoOverlay(
            visible = showInfoOverlay,
            title = activeStreamTitle,
            category = activeStreamCategory,
            source = activeStreamSource,
            country = activeStreamOrigin,
            beltLabel = activeChannel?.effectiveBelt.orEmpty(),
            extendedSynopsis = currentActiveProgram?.desc?.takeIf { it.isNotBlank() } ?: activeVodSynopsis,
            epgMetaLine = currentActiveProgram?.let { "${EpgRepository.formatRange(it)} • ${it.title}" }.orEmpty(),
            sources = streamSources,
            activeSourceIndex = activeSourceIndex,
            telemetry = telemetry,
            onSelectSource = { idx -> onSelectSource(idx) },
            onSelectQuality = { h -> playerController.selectVideoQuality(h) },
            onSelectAudio = { opt -> playerController.selectAudioTrack(opt) },
            onAuditAudio = { playerController.auditAndSelectAudioTrack(context) },
            onSelectSubtitle = { opt -> playerController.selectSubtitleTrack(opt) },
            onClose = { showInfoOverlay = false }
        )

        // Overlay [⏱ Velocidad VOD]
        SpeedSelectorOverlay(
            visible = showSpeedOverlay,
            currentSpeed = telemetry.playbackSpeed,
            onSelectSpeed = { spd ->
                playerController.setPlaybackSpeed(spd)
            },
            onClose = { showSpeedOverlay = false }
        )

        // Overlay [💬 Subtítulos CC]
        CcSelectionOverlay(
            visible = showCcOverlay,
            subtitleTracks = telemetry.subtitleTracks,
            isTranslateCcActive = telemetry.isTranslateCcActive,
            onSelectSubtitle = { opt ->
                playerController.selectSubtitleTrack(opt)
            },
            onToggleTranslateCc = { enabled ->
                playerController.setTranslateCcEnabled(enabled)
            },
            onClose = { showCcOverlay = false }
        )
        }
    }
}

@Composable
private fun PlutoSidebarRail(
    selectedTab: MainTab,
    isRefreshing: Boolean,
    favCount: Int,
    recentsCount: Int,
    liveCount: Int,
    vodMoviesCount: Int,
    vodSeriesCount: Int,
    clockShort: String,
    onSelectTab: (MainTab) -> Unit
) {
    Column(
        modifier = Modifier
            .width(198.dp)
            .fillMaxHeight()
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF0E1629), RailBg)
                )
            )
            .padding(horizontal = 10.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.focusRestorer()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "XPLUTO TV",
                    color = Color(0xFFFFD700),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = "v2.6.1",
                    color = MaterialTheme.colorScheme.secondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            MainTab.entries.forEach { tab ->
                val active = selectedTab == tab
                var focused by remember { mutableStateOf(false) }
                val scale by animateFloatAsState(if (focused) 1.06f else 1f, label = "railScale")

                val badge = when (tab) {
                    MainTab.FAVORITES -> if (favCount > 0) " ($favCount)" else ""
                    MainTab.RECENTS -> if (recentsCount > 0) " ($recentsCount)" else ""
                    MainTab.LIVE -> if (liveCount > 0) " ($liveCount)" else ""
                    MainTab.MOVIES -> if (vodMoviesCount > 0) " ($vodMoviesCount)" else ""
                    MainTab.SERIES -> if (vodSeriesCount > 0) " ($vodSeriesCount)" else ""
                    MainTab.REFRESH -> if (isRefreshing) "…" else ""
                    else -> ""
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(RoundedCornerShape(9.dp))
                        .background(
                            when {
                                active -> Color(0xFFFFD700)
                                focused -> CardActiveBg
                                else -> CardBg
                            }
                        )
                        .border(
                            width = if (focused) 2.5.dp else 0.dp,
                            color = if (focused) FocusBorderCyan else Color.Transparent,
                            shape = RoundedCornerShape(9.dp)
                        )
                        .onFocusChanged { focused = it.isFocused }
                        .focusable()
                        .clickable { onSelectTab(tab) }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(text = tab.icon, fontSize = 13.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "${tab.title}$badge",
                        color = if (active) Color.Black else Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Column(modifier = Modifier.padding(horizontal = 6.dp)) {
            if (clockShort.isNotBlank()) {
                Text(
                    text = "🕒 $clockShort",
                    color = Color(0xFFFFD700),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            Text(
                text = "EPG • ABR • Watchdog",
                color = Color(0xFF78909C),
                fontSize = 10.sp
            )
        }
    }
}

@Composable
private fun CombinableCountryCategoryHeader(
    selectedOrigin: String,
    selectedCategory: String,
    categoriesWithCount: List<Pair<String, Int>>,
    spanishDateText: String,
    clockShort: String,
    onSelectOrigin: (String) -> Unit,
    onSelectCategory: (String) -> Unit
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(PanelBg)
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "PAÍS:",
                color = MaterialTheme.colorScheme.secondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold
            )
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                modifier = Modifier
                    .weight(1f)
                    .focusRestorer()
            ) {
                items(CatalogConstants.COUNTRY_FILTERS, key = { "c-$it" }) { country ->
                    FilterChipItem(
                        label = country,
                        selected = selectedOrigin == country,
                        accent = MaterialTheme.colorScheme.secondary,
                        onClick = { onSelectOrigin(country) }
                    )
                }
            }
            if (clockShort.isNotBlank()) {
                Text(
                    text = "$spanishDateText • $clockShort",
                    color = Color(0xFF90A4AE),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "CATEGORÍA:",
                color = Color(0xFFFFD700),
                fontSize = 10.sp,
                fontWeight = FontWeight.ExtraBold
            )
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                modifier = Modifier
                    .weight(1f)
                    .focusRestorer()
            ) {
                items(categoriesWithCount, key = { "cat-${it.first}" }) { (cat, count) ->
                    FilterChipItem(
                        label = "$cat ($count)",
                        selected = selectedCategory == cat,
                        accent = Color(0xFFFFD700),
                        onClick = { onSelectCategory(cat) }
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterChipItem(
    label: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "chipScale")
    Box(
        modifier = Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(6.dp))
            .background(
                when {
                    selected -> accent
                    focused -> CardActiveBg
                    else -> CardBg
                }
            )
            .border(
                width = if (focused) 2.5.dp else 0.dp,
                color = if (focused) FocusBorderCyan else Color.Transparent,
                shape = RoundedCornerShape(6.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else Color.White,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun PlutoLiveGuideLayout(
    playerController: ManagedPlayerController,
    playbackState: PlaybackUiState,
    telemetry: PlayerTelemetry,
    hudBandwidthEnabled: Boolean,
    sleepRemainingMin: Int,
    clockShort: String,
    isResolvingStream: Boolean,
    statusNotice: String?,
    customErrorMessage: String?,
    aspectMode: VideoAspectMode = VideoAspectMode.ORIGINAL_4_3,
    visibleChannels: List<ChannelItem>,
    epgByChannel: Map<String, List<EpgProgram>>,
    nowEpochSec: Long,
    currentActiveProgram: EpgProgram?,
    upcomingActivePrograms: List<EpgProgram>,
    activeChannel: ChannelItem?,
    activeStreamTitle: String,
    activeStreamOrigin: String,
    activeStreamSource: String,
    activeStreamNativeRes: String,
    activeStreamIsAbr: Boolean,
    favoriteChannelIds: Set<String>,
    hasPreviousChannel: Boolean,
    resolutionCache: Map<String, String>,
    channelListState: LazyListState,
    channelFocusRequesters: MutableMap<Int, FocusRequester>,
    quickActionFocusRequester: FocusRequester,
    lastFocusedChannelIndex: Int,
    imageLoader: ImageLoader,
    onChannelFocused: (Int, ChannelItem) -> Unit,
    onQuickPanelFocusChanged: (Boolean) -> Unit,
    onJumpToQuickActions: () -> Unit,
    onRestoreChannelFocus: () -> Unit,
    onTuneChannel: (ChannelItem, Boolean) -> Unit,
    onEnterFullscreen: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenEpg: () -> Unit,
    onOpenDisplay: () -> Unit,
    onOpenInfoAudio: () -> Unit,
    onSwitchPreviousChannel: () -> Unit,
    onGoToVod: () -> Unit,
    onPreviewBoundsChanged: (Rect) -> Unit = {}
) {
    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Columna izquierda: Lista de canales con badge de resolución, EPG "Ahora:" + mini barra de progreso
        Column(
            modifier = Modifier
                .width(428.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(12.dp))
                .background(PanelBg)
                .padding(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "GUÍA EN VIVO (► ACCIONES RÁPIDAS)",
                    color = MaterialTheme.colorScheme.secondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = "${visibleChannels.size} señales",
                    color = Color(0xFF90A4AE),
                    fontSize = 11.sp
                )
            }

            if (visibleChannels.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Sin canales para esta combinación País/Categoría",
                        color = Color(0xFF90A4AE),
                        fontSize = 13.sp
                    )
                }
            } else {
                LazyColumn(
                    state = channelListState,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier.focusRestorer()
                ) {
                    itemsIndexed(visibleChannels, key = { _, ch -> ch.id }) { idx, channel ->
                        val isPlaying = activeChannel?.id == channel.id
                        val isFav = channel.id in favoriteChannelIds
                        val displayRes = resolutionCache[channel.id] ?: channel.res
                        val chProgs = EpgRepository.resolveChannelEpg(channel, epgByChannel)
                        val (nowProg, _) = EpgRepository.currentAndUpcoming(chProgs, nowEpochSec)
                        val req = remember(idx) { channelFocusRequesters.getOrPut(idx) { FocusRequester() } }
                        var focused by remember { mutableStateOf(false) }
                        val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "chScale")

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer { scaleX = scale; scaleY = scale }
                                .clip(RoundedCornerShape(9.dp))
                                .background(
                                    when {
                                        isPlaying -> CardActiveBg
                                        focused -> Color(0xFF1C2944)
                                        else -> CardBg
                                    }
                                )
                                .border(
                                    width = if (focused) 2.5.dp else if (isPlaying) 1.dp else 0.dp,
                                    color = when {
                                        focused -> FocusBorderCyan
                                        isPlaying -> MaterialTheme.colorScheme.secondary
                                        else -> Color.Transparent
                                    },
                                    shape = RoundedCornerShape(9.dp)
                                )
                                .focusRequester(req)
                                .onFocusChanged {
                                    focused = it.isFocused
                                    if (it.isFocused) {
                                        onChannelFocused(idx, channel)
                                    }
                                }
                                .onPreviewKeyEvent { ev ->
                                    if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                                        onJumpToQuickActions()
                                        true
                                    } else false
                                }
                                .focusable()
                                .clickable { onTuneChannel(channel, isPlaying) }
                                .padding(horizontal = 9.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = (idx + 1).toString().padStart(3, '0'),
                                color = if (isPlaying) Color(0xFFFFD700) else Color(0xFF78909C),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(28.dp)
                            )

                            ChannelLogoBox(
                                logoUrl = channel.logo,
                                channelName = channel.name,
                                imageLoader = imageLoader,
                                sizeDp = 32
                            )

                            Spacer(modifier = Modifier.width(8.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${channel.name} ($displayRes)",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = if (isPlaying) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (nowProg != null) {
                                    Text(
                                        text = "Ahora: ${nowProg.title}",
                                        color = Color(0xFFFFD700),
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(2.5.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                            .background(Color(0xFF28354E))
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(EpgRepository.progressFraction(nowProg, nowEpochSec))
                                                .fillMaxHeight()
                                                .background(Color(0xFFFFD700))
                                        )
                                    }
                                } else {
                                    val beltSuffix = if (channel.effectiveBelt != channel.effectiveSource) " • ${channel.effectiveBelt}" else ""
                                    Text(
                                        text = "${channel.cat} • ${channel.effectiveSource}$beltSuffix",
                                        color = Color(0xFF90A4AE),
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            if (channel.backup_urls.isNotEmpty()) {
                                BackupCountBadge(count = channel.backup_urls.size)
                                Spacer(modifier = Modifier.width(4.dp))
                            }
                            if (isFav) {
                                Text(
                                    text = "★",
                                    color = Color(0xFFFFD700),
                                    fontSize = 13.sp,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                            }
                            if (isPlaying) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFFE53935))
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                            }
                            OriginBadge(origin = channel.effectiveCountry)
                        }
                    }
                }
            }
        }

        // Columna derecha: Previsualización 16:9 + EPG Actual + Panel de Acciones Rápidas (►)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, Color(0xFF253047), RoundedCornerShape(12.dp))
                    .onGloballyPositioned { coords ->
                        onPreviewBoundsChanged(coords.boundsInRoot())
                    }
            )

            val isFav = activeChannel != null && activeChannel.id in favoriteChannelIds
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(PanelBg)
                    .onFocusChanged { onQuickPanelFocusChanged(it.hasFocus) }
                    .onPreviewKeyEvent { ev ->
                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                            onRestoreChannelFocus()
                            true
                        } else false
                    }
                    .padding(11.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0xFFE53935))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("EN VIVO", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = activeStreamTitle.ifBlank { "Selecciona un canal" },
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        OriginBadge(origin = "${telemetry.liveResolution.ifBlank { activeStreamNativeRes }} • ${activeStreamSource.ifBlank { "FAST" }}")
                    }

                    if (currentActiveProgram != null) {
                        val pct = EpgRepository.progressFraction(currentActiveProgram, nowEpochSec)
                        Text(
                            text = "${EpgRepository.formatRange(currentActiveProgram)} • ${currentActiveProgram.title}",
                            color = Color(0xFFFFD700),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (upcomingActivePrograms.isNotEmpty()) {
                            val nextStr = upcomingActivePrograms.take(2).joinToString("  •  ") {
                                "${EpgRepository.formatLocalTime(it.start)} ${it.title}"
                            }
                            Text(
                                text = "Luego: $nextStr",
                                color = Color(0xFF90A4AE),
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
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
                    } else {
                        Text(
                            text = "Nativa: $activeStreamNativeRes  •  ↓ ${telemetry.rxSpeedText}  •  ◄ Volver a canal #${lastFocusedChannelIndex + 1}",
                            color = Color(0xFF90A4AE),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Fila 1 de acciones rápidas: Pantalla Completa, Favorito, Parrilla EPG
                Row(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    QuickActionButton(
                        label = "▶ Pantalla Completa",
                        primary = true,
                        focusRequester = quickActionFocusRequester,
                        modifier = Modifier.weight(1.3f),
                        onClick = onEnterFullscreen
                    )
                    QuickActionButton(
                        label = if (isFav) "★ Quitar" else "☆ Favorito",
                        primary = false,
                        modifier = Modifier.weight(0.95f),
                        onClick = onToggleFavorite
                    )
                    QuickActionButton(
                        label = "📅 Parrilla EPG",
                        primary = false,
                        modifier = Modifier.weight(1.05f),
                        onClick = onOpenEpg
                    )
                }

                // Fila 2 de acciones rápidas: Display, Info/Audio, Anterior, Ver VOD
                Row(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    QuickActionButton(
                        label = "🖥️ Display",
                        primary = false,
                        modifier = Modifier.weight(1f),
                        onClick = onOpenDisplay
                    )
                    QuickActionButton(
                        label = "ℹ️ Audio",
                        primary = false,
                        modifier = Modifier.weight(0.95f),
                        onClick = onOpenInfoAudio
                    )
                    QuickActionButton(
                        label = "↩ Anterior",
                        primary = false,
                        enabled = hasPreviousChannel,
                        modifier = Modifier.weight(1f),
                        onClick = onSwitchPreviousChannel
                    )
                    QuickActionButton(
                        label = "🎬 Ver VOD",
                        primary = false,
                        modifier = Modifier.weight(1f),
                        onClick = onGoToVod
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickActionButton(
    label: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "qaScale")
    val baseMod = if (focusRequester != null) modifier.focusRequester(focusRequester) else modifier

    Box(
        contentAlignment = Alignment.Center,
        modifier = baseMod
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    !enabled -> Color(0xFF131A2B)
                    focused -> Color(0xFFFFD700)
                    primary -> Color(0xFF283552)
                    else -> CardBg
                }
            )
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = if (focused) FocusBorderCyan else if (primary) Color(0xFFFFD700) else Color(0xFF2B3A57),
                shape = RoundedCornerShape(8.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable(enabled = enabled)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            color = when {
                !enabled -> Color(0xFF546E7A)
                focused -> Color.Black
                else -> Color.White
            },
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun UnifiedSearchTvScreen(
    searchQuery: String,
    searchCatalogIndex: SearchCatalogIndex,
    channels: List<ChannelItem>,
    movies: List<MovieItem>,
    seriesList: List<SeriesIndexItem>,
    epgByChannel: Map<String, List<EpgProgram>>,
    nowEpochSec: Long,
    resolutionCache: Map<String, String>,
    favoriteChannelIds: Set<String>,
    imageLoader: ImageLoader,
    onSearchQueryChange: (String) -> Unit,
    onStartVoiceSearch: () -> Unit,
    onSelectChannel: (ChannelItem) -> Unit,
    onSelectMovie: (MovieItem) -> Unit,
    onSelectSeries: (SeriesIndexItem) -> Unit
) {
    var localQuery by remember(searchQuery) { mutableStateOf(searchQuery) }
    var searchResult by remember(searchCatalogIndex, searchQuery) {
        mutableStateOf<SearchFilterResult>(searchCatalogIndex.filter(searchQuery))
    }

    LaunchedEffect(localQuery, searchCatalogIndex) {
        snapshotFlow { localQuery }
            .mapLatest { it.trim() }
            .distinctUntilChanged()
            .debounce(300L)
            .mapLatest { q ->
                withContext(Dispatchers.Default) {
                    searchCatalogIndex.filter(q)
                }
            }
            .flowOn(Dispatchers.Default)
            .collect { res ->
                searchResult = res
            }
    }

    val matchingChannels = searchResult.channels
    val matchingMovies = searchResult.movies
    val matchingSeries = searchResult.series
    val normQ = remember(localQuery) { tvNormalizeText(localQuery) }

    val matchingEpgPrograms = remember(matchingChannels, epgByChannel, normQ, nowEpochSec) {
        if (normQ.isBlank()) emptyList()
        else buildList {
            for (ch in matchingChannels) {
                val progs = EpgRepository.resolveChannelEpg(ch, epgByChannel)
                    .filter { it.end >= nowEpochSec && tvNormalizeText("${it.title} ${it.desc}").contains(normQ) }
                for (p in progs.take(2)) {
                    add(ch to p)
                }
                if (size >= 25) break
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            var fieldFocused by remember { mutableStateOf(false) }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(PanelBg)
                    .border(
                        width = if (fieldFocused) 2.dp else 1.dp,
                        color = if (fieldFocused) Color(0xFFFFD700) else Color(0xFF283552),
                        shape = RoundedCornerShape(10.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text("🔍", fontSize = 16.sp)
                Spacer(modifier = Modifier.width(10.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (localQuery.isEmpty()) {
                        Text(
                            text = "Buscar sin tildes en TV en Vivo, Programación EPG, Películas VOD y Series...",
                            color = Color(0xFF78909C),
                            fontSize = 13.sp
                        )
                    }
                    BasicTextField(
                        value = localQuery,
                        onValueChange = {
                            localQuery = it
                            onSearchQueryChange(it)
                        },
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                        cursorBrush = SolidColor(Color(0xFFFFD700)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { fieldFocused = it.isFocused }
                    )
                }
            }
            TvActionButton(
                label = "🎤 Dictar",
                highlighted = true,
                onClick = onStartVoiceSearch
            )
            if (searchQuery.isNotBlank()) {
                TvActionButton(
                    label = "Limpiar",
                    highlighted = false,
                    onClick = { onSearchQueryChange("") }
                )
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (matchingEpgPrograms.isNotEmpty()) {
                item(key = "s-epg-hdr") {
                    Text(
                        text = "PROGRAMAS EN GUÍA EPG (${matchingEpgPrograms.size})",
                        color = Color(0xFFFFD700),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                item(key = "s-epg-row") {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        modifier = Modifier.focusRestorer()
                    ) {
                        items(matchingEpgPrograms, key = { "${it.first.id}-${it.second.start}-${it.second.title}" }) { (ch, prog) ->
                            var focused by remember { mutableStateOf(false) }
                            val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "epgCardScale")
                            Column(
                                modifier = Modifier
                                    .width(230.dp)
                                    .graphicsLayer { scaleX = scale; scaleY = scale }
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (focused) CardActiveBg else CardBg)
                                    .border(
                                        width = if (focused) 2.5.dp else 1.dp,
                                        color = if (focused) FocusBorderCyan else Color(0xFF283552),
                                        shape = RoundedCornerShape(10.dp)
                                    )
                                    .onFocusChanged { focused = it.isFocused }
                                    .focusable()
                                    .clickable { onSelectChannel(ch) }
                                    .padding(10.dp)
                            ) {
                                Text(
                                    text = "${EpgRepository.formatRange(prog)} • ${ch.name}",
                                    color = MaterialTheme.colorScheme.secondary,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(3.dp))
                                Text(
                                    text = prog.title,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (prog.desc.isNotBlank()) {
                                    Text(
                                        text = prog.desc,
                                        color = Color(0xFF90A4AE),
                                        fontSize = 10.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "s-ch-hdr") {
                Text(
                    text = "TV EN VIVO (${matchingChannels.size})",
                    color = MaterialTheme.colorScheme.secondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            item(key = "s-ch-row") {
                if (matchingChannels.isEmpty()) {
                    Text("Sin canales coincidentes", color = Color(0xFF78909C), fontSize = 12.sp)
                } else {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        modifier = Modifier.focusRestorer()
                    ) {
                        items(matchingChannels, key = { it.id }) { ch ->
                            val res = resolutionCache[ch.id] ?: ch.res
                            val (nowProg, _) = EpgRepository.currentAndUpcoming(
                                EpgRepository.resolveChannelEpg(ch, epgByChannel),
                                nowEpochSec
                            )
                            CompactChannelCard(
                                channel = ch,
                                displayRes = res,
                                nowTitle = nowProg?.title.orEmpty(),
                                isFav = ch.id in favoriteChannelIds,
                                imageLoader = imageLoader,
                                onClick = { onSelectChannel(ch) }
                            )
                        }
                    }
                }
            }

            item(key = "s-mov-hdr") {
                Text(
                    text = "PELÍCULAS VOD (${matchingMovies.size})",
                    color = Color(0xFFFFD700),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            item(key = "s-mov-row") {
                if (matchingMovies.isEmpty()) {
                    Text("Sin películas coincidentes", color = Color(0xFF78909C), fontSize = 12.sp)
                } else {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        modifier = Modifier.focusRestorer()
                    ) {
                        items(matchingMovies, key = { it.id }) { mov ->
                            val y = if (mov.year > 0) " (${mov.year})" else ""
                            LeanbackPosterCard(
                                title = "${mov.title}$y",
                                origin = mov.effectiveCountry,
                                sourceBadge = "${mov.source} • ${mov.res}",
                                posterUrl = mov.poster,
                                imageLoader = imageLoader,
                                onFocused = {},
                                onClick = { onSelectMovie(mov) }
                            )
                        }
                    }
                }
            }

            item(key = "s-ser-hdr") {
                Text(
                    text = "SERIES VOD (${matchingSeries.size})",
                    color = Color(0xFFFFD700),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            item(key = "s-ser-row") {
                if (matchingSeries.isEmpty()) {
                    Text("Sin series coincidentes", color = Color(0xFF78909C), fontSize = 12.sp)
                } else {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                        modifier = Modifier.focusRestorer()
                    ) {
                        items(matchingSeries, key = { it.id }) { ser ->
                            LeanbackPosterCard(
                                title = ser.title,
                                origin = ser.effectiveCountry,
                                sourceBadge = ser.source,
                                posterUrl = ser.poster,
                                imageLoader = imageLoader,
                                onFocused = {},
                                onClick = { onSelectSeries(ser) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentsTvScreen(
    recentChannels: List<ChannelItem>,
    epgByChannel: Map<String, List<EpgProgram>>,
    nowEpochSec: Long,
    resolutionCache: Map<String, String>,
    favoriteChannelIds: Set<String>,
    imageLoader: ImageLoader,
    onTuneChannel: (ChannelItem) -> Unit
) {
    if (recentChannels.isEmpty()) {
        LeanbackEmptyState(
            title = "Sin canales recientes todavía",
            subtitle = "Sintoniza cualquier canal desde TV en Vivo y los últimos 10 aparecerán aquí."
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "ÚLTIMOS ${recentChannels.size} CANALES VISTOS",
            color = Color(0xFFFFD700),
            fontSize = 13.sp,
            fontWeight = FontWeight.ExtraBold
        )
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(recentChannels, key = { "rec-${it.id}" }) { ch ->
                val res = resolutionCache[ch.id] ?: ch.res
                val (nowProg, _) = EpgRepository.currentAndUpcoming(
                    EpgRepository.resolveChannelEpg(ch, epgByChannel),
                    nowEpochSec
                )
                var focused by remember { mutableStateOf(false) }
                val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "recRowScale")
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (focused) CardActiveBg else CardBg)
                        .border(
                            width = if (focused) 2.5.dp else 0.dp,
                            color = if (focused) FocusBorderCyan else Color.Transparent,
                            shape = RoundedCornerShape(10.dp)
                        )
                        .onFocusChanged { focused = it.isFocused }
                        .focusable()
                        .clickable { onTuneChannel(ch) }
                        .padding(12.dp)
                ) {
                    ChannelLogoBox(ch.logo, ch.name, imageLoader, 38)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${ch.name} ($res)",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (nowProg != null) "Ahora: ${nowProg.title} • ${ch.effectiveSource}" else "${ch.cat} • ${ch.effectiveSource} • ${ch.effectiveCountry}",
                            color = if (nowProg != null) Color(0xFFFFD700) else Color(0xFF90A4AE),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (ch.id in favoriteChannelIds) {
                        Text("★", color = Color(0xFFFFD700), fontSize = 15.sp)
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    OriginBadge(origin = res)
                }
            }
        }
    }
}

@Composable
private fun StatusDashboardTvScreen(
    catalogSourceLabel: String,
    spanishDateText: String,
    liveClockText: String,
    telemetry: PlayerTelemetry,
    hudBandwidthEnabled: Boolean,
    sleepTimerMinutes: Int,
    epgCoveragePct: Double,
    v1RescuedCount: Int,
    channels: List<ChannelItem>,
    moviesCount: Int,
    seriesCount: Int,
    favCount: Int,
    recentsCount: Int,
    onToggleHudBandwidth: () -> Unit,
    onCycleSleepTimer: () -> Unit,
    onRefreshCatalog: () -> Unit
) {
    val bySource = remember(channels) {
        channels.groupingBy { it.effectiveSource }.eachCount().entries.sortedByDescending { it.value }
    }
    val byBelt = remember(channels) {
        channels.groupingBy { it.effectiveBelt }.eachCount().entries.sortedByDescending { it.value }
    }
    val withBackupsCount = remember(channels) {
        channels.count { it.backup_urls.isNotEmpty() }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "st-header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PanelBg)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "📊 ESTADO XPLUTO TV v2.6.1",
                        color = Color(0xFFFFD700),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "$spanishDateText  •  $liveClockText",
                        color = MaterialTheme.colorScheme.secondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvActionButton(
                        label = if (hudBandwidthEnabled) "HUD Red: ON" else "HUD Red: OFF",
                        highlighted = hudBandwidthEnabled,
                        onClick = onToggleHudBandwidth
                    )
                    TvActionButton(
                        label = if (sleepTimerMinutes <= 0) "⏲️ Apagado: Off" else "⏲️ ${sleepTimerMinutes}m",
                        highlighted = sleepTimerMinutes > 0,
                        onClick = onCycleSleepTimer
                    )
                    TvActionButton(
                        label = "🔄 Actualizar",
                        highlighted = false,
                        onClick = onRefreshCatalog
                    )
                }
            }
        }

        item(key = "st-metrics") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                StatusCard(
                    title = "Red & ABR en Vivo",
                    value = "↓ ${telemetry.rxSpeedText}",
                    sub = "Est: ${telemetry.estimatedBandwidthMbps} • ${telemetry.liveResolution}",
                    modifier = Modifier.weight(1f)
                )
                StatusCard(
                    title = "Modo FTA / Satelital",
                    value = "Señales Abiertas",
                    sub = "Solo FTA y TDT en español • Rescate v1: $v1RescuedCount",
                    modifier = Modifier.weight(1f)
                )
                StatusCard(
                    title = "Catálogo y EPG Real",
                    value = "${channels.size} TV • $moviesCount Cine",
                    sub = "$seriesCount Series • $favCount Fav • EPG ${epgCoveragePct.toInt()}%",
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item(key = "st-source-origin") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PanelBg)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "CANALES EN VIVO POR PLATAFORMA FAST (${channels.size}) • CON RESPALDO ($withBackupsCount) • RECIENTES ($recentsCount)",
                    color = MaterialTheme.colorScheme.secondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = catalogSourceLabel,
                    color = Color(0xFF90A4AE),
                    fontSize = 11.sp
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(bySource, key = { it.key }) { (src, count) ->
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(CardBg)
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text(src, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            Text("$count canales", color = Color(0xFFFFD700), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "DISTRIBUCIÓN POR CINTURÓN SATELITAL / PLATAFORMA",
                    color = Color(0xFFFFD700),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(byBelt, key = { "belt-${it.key}" }) { (belt, count) ->
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(CardBg)
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(belt, color = MaterialTheme.colorScheme.secondary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text("$count canales", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCard(title: String, value: String, sub: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(PanelBg)
            .padding(14.dp)
    ) {
        Text(title, color = Color(0xFF90A4AE), fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Spacer(modifier = Modifier.height(4.dp))
        Text(value, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
        Spacer(modifier = Modifier.height(2.dp))
        Text(sub, color = MaterialTheme.colorScheme.secondary, fontSize = 11.sp, maxLines = 1)
    }
}

@Composable
private fun CompactChannelCard(
    channel: ChannelItem,
    displayRes: String,
    nowTitle: String,
    isFav: Boolean,
    imageLoader: ImageLoader,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "compactChScale")
    Column(
        modifier = Modifier
            .width(192.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) CardActiveBg else CardBg)
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = if (focused) FocusBorderCyan else Color(0xFF25324B),
                shape = RoundedCornerShape(10.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ChannelLogoBox(channel.logo, channel.name, imageLoader, 36)
            OriginBadge(origin = displayRes)
            if (channel.backup_urls.isNotEmpty()) {
                BackupCountBadge(count = channel.backup_urls.size)
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = "${channel.name} ($displayRes)",
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = if (nowTitle.isNotBlank()) "Ahora: $nowTitle" else "${channel.effectiveSource} • ${channel.effectiveCountry}${if (isFav) " • ★" else ""}",
            color = if (nowTitle.isNotBlank() || isFav) Color(0xFFFFD700) else Color(0xFF90A4AE),
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MagisMoviesLeanback(
    movies: List<MovieItem>,
    selectedOrigin: String,
    favoriteMovieIds: Set<String>,
    imageLoader: ImageLoader,
    onToggleMovieFavorite: (String) -> Unit,
    onPlayMovie: (MovieItem) -> Unit
) {
    if (movies.isEmpty()) {
        LeanbackEmptyState(
            title = "Sin películas VOD en este filtro ($selectedOrigin)",
            subtitle = "Cambia el país a TODOS o categoría a Todas para ver Cine Clásico VOD."
        )
        return
    }

    var spotlightMovie by remember(movies) { mutableStateOf(movies.first()) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val yearLabel = if (spotlightMovie.year > 0) "${spotlightMovie.year}" else "Clásico"
        val durSuffix = if (spotlightMovie.effectiveDuration > 0) " • ${spotlightMovie.effectiveDuration} min" else ""
        LeanbackVodSpotlightBanner(
            title = spotlightMovie.title,
            yearLabel = yearLabel,
            category = "${spotlightMovie.effectiveGenre}$durSuffix",
            origin = spotlightMovie.effectiveCountry,
            sourceLabel = "${spotlightMovie.source} • ${spotlightMovie.res}",
            posterUrl = spotlightMovie.poster,
            synopsis = spotlightMovie.synopsis.ifBlank { "Presiona OK sobre la carátula para iniciar la reproducción." },
            isFavorite = spotlightMovie.id in favoriteMovieIds,
            imageLoader = imageLoader,
            primaryButtonLabel = "▶ Reproducir",
            onPrimaryClick = { onPlayMovie(spotlightMovie) },
            onToggleFavorite = { onToggleMovieFavorite(spotlightMovie.id) }
        )

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 165.dp),
            contentPadding = PaddingValues(start = 56.dp, end = 56.dp, top = 32.dp, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .focusRestorer()
        ) {
            items(movies, key = { it.id }) { movie ->
                val yTag = if (movie.year > 0) " (${movie.year})" else ""
                LeanbackPosterCard(
                    title = "${movie.title}$yTag",
                    origin = movie.effectiveCountry,
                    sourceBadge = if (movie.id in favoriteMovieIds) "★ ${movie.effectiveGenre} • ${movie.res}" else "${movie.effectiveGenre} • ${movie.res}",
                    posterUrl = movie.poster,
                    imageLoader = imageLoader,
                    fillGridWidth = true,
                    onFocused = { spotlightMovie = movie },
                    onClick = { onPlayMovie(movie) }
                )
            }
        }
    }
}

@Composable
private fun MagisSeriesLeanback(
    seriesList: List<SeriesIndexItem>,
    activeSeriesDetail: SeriesDetailResponse?,
    isLoadingSeriesDetail: Boolean,
    favoriteSeriesIds: Set<String>,
    imageLoader: ImageLoader,
    onSelectSeries: (SeriesIndexItem) -> Unit,
    onCloseDetail: () -> Unit,
    onToggleSeriesFavorite: (String) -> Unit,
    onPlaySeriesPlaylist: (playlist: List<SeriesEpisodeEntry>, index: Int) -> Unit
) {
    if (isLoadingSeriesDetail) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Color(0xFFFFD700))
                Spacer(modifier = Modifier.height(10.dp))
                Text("Cargando temporadas y episodios...", color = Color(0xFFB0BEC5), fontSize = 13.sp)
            }
        }
        return
    }

    if (activeSeriesDetail != null) {
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PanelBg)
                    .padding(12.dp)
            ) {
                if (activeSeriesDetail.poster.isNotBlank()) {
                    AsyncImage(
                        model = activeSeriesDetail.poster,
                        imageLoader = imageLoader,
                        contentDescription = activeSeriesDetail.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .width(74.dp)
                            .height(106.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = activeSeriesDetail.title,
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        OriginBadge(origin = activeSeriesDetail.origin)
                    }
                    if (activeSeriesDetail.synopsis.isNotBlank()) {
                        Text(
                            text = activeSeriesDetail.synopsis,
                            color = Color(0xFFB0BEC5),
                            fontSize = 12.sp,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvActionButton(label = "← Volver", highlighted = true, onClick = onCloseDetail)
                        val isFav = activeSeriesDetail.id in favoriteSeriesIds
                        TvActionButton(
                            label = if (isFav) "★ En Favoritos" else "☆ Agregar a Favoritos",
                            highlighted = isFav,
                            onClick = { onToggleSeriesFavorite(activeSeriesDetail.id) }
                        )
                    }
                }
            }

            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                activeSeriesDetail.seasons.forEach { season ->
                    val seasonPlaylist = season.episodes.sortedBy { it.num }.map { ep ->
                        SeriesEpisodeEntry(
                            seriesId = activeSeriesDetail.id,
                            seriesTitle = activeSeriesDetail.title,
                            seriesOrigin = activeSeriesDetail.origin,
                            seriesSynopsis = activeSeriesDetail.synopsis,
                            seriesPoster = activeSeriesDetail.poster,
                            seasonNumber = season.season,
                            episode = ep
                        )
                    }
                    item(key = "tv-season-${season.season}") {
                        Text(
                            text = "TEMPORADA ${season.season}",
                            color = Color(0xFFFFD700),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                        )
                    }
                    items(seasonPlaylist.size, key = { idx -> "${season.season}-${seasonPlaylist[idx].episode.id}" }) { idx ->
                        val ep = seasonPlaylist[idx].episode
                        var focused by remember { mutableStateOf(false) }
                        val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "epRowScale")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer { scaleX = scale; scaleY = scale }
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (focused) CardActiveBg else CardBg)
                                .border(
                                    width = if (focused) 2.5.dp else 0.dp,
                                    color = if (focused) FocusBorderCyan else Color.Transparent,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .onFocusChanged { focused = it.isFocused }
                                .focusable()
                                .clickable {
                                    onPlaySeriesPlaylist(seasonPlaylist, idx)
                                }
                                .padding(12.dp)
                        ) {
                            Text(
                                text = "E${ep.num}  •  ${ep.title}",
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
        return
    }

    if (seriesList.isEmpty()) {
        LeanbackEmptyState(
            title = "Catálogo VOD de Series vacío en este filtro",
            subtitle = "Cambia el país a TODOS o presiona Actualizar para cargar Series Archive.org VOD."
        )
        return
    }

    var spotlightSeries by remember(seriesList) { mutableStateOf(seriesList.first()) }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val serYearLabel = if (spotlightSeries.year > 0) "${spotlightSeries.year}" else "Serie"
        LeanbackVodSpotlightBanner(
            title = spotlightSeries.title,
            yearLabel = serYearLabel,
            category = spotlightSeries.effectiveGenre,
            origin = spotlightSeries.effectiveCountry,
            sourceLabel = "${spotlightSeries.source} • ${spotlightSeries.res}",
            posterUrl = spotlightSeries.poster,
            synopsis = spotlightSeries.synopsis.ifBlank { "Presiona OK sobre una serie para explorar temporadas y episodios." },
            isFavorite = spotlightSeries.id in favoriteSeriesIds,
            imageLoader = imageLoader,
            primaryButtonLabel = "Ver episodios",
            onPrimaryClick = { onSelectSeries(spotlightSeries) },
            onToggleFavorite = { onToggleSeriesFavorite(spotlightSeries.id) }
        )

        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 165.dp),
            contentPadding = PaddingValues(start = 56.dp, end = 56.dp, top = 32.dp, bottom = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .focusRestorer()
        ) {
            items(seriesList, key = { it.id }) { series ->
                val yTag = if (series.year > 0) " (${series.year})" else ""
                LeanbackPosterCard(
                    title = "${series.title}$yTag",
                    origin = series.effectiveCountry,
                    sourceBadge = if (series.id in favoriteSeriesIds) "★ ${series.effectiveGenre}" else "${series.effectiveGenre} • ${series.source}",
                    posterUrl = series.poster,
                    imageLoader = imageLoader,
                    fillGridWidth = true,
                    onFocused = { spotlightSeries = series },
                    onClick = { onSelectSeries(series) }
                )
            }
        }
    }
}

@Composable
private fun MagisFavoritesLeanback(
    favChannels: List<ChannelItem>,
    favMovies: List<MovieItem>,
    favSeries: List<SeriesIndexItem>,
    epgByChannel: Map<String, List<EpgProgram>>,
    nowEpochSec: Long,
    resolutionCache: Map<String, String>,
    imageLoader: ImageLoader,
    onTuneChannel: (ChannelItem) -> Unit,
    onPlayMovie: (MovieItem) -> Unit,
    onSelectSeries: (SeriesIndexItem) -> Unit
) {
    if (favChannels.isEmpty() && favMovies.isEmpty() && favSeries.isEmpty()) {
        LeanbackEmptyState(
            title = "Tu sección ★ Favoritos está vacía",
            subtitle = "Marca canales, películas o series con [★ Favorito] y se guardarán por ID estable."
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (favChannels.isNotEmpty()) {
            item(key = "fav-live-hdr") {
                Text(
                    text = "CANALES FAVORITOS (${favChannels.size})",
                    color = Color(0xFFFFD700),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            item(key = "fav-live-row") {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    modifier = Modifier.focusRestorer()
                ) {
                    items(favChannels, key = { it.id }) { ch ->
                        val res = resolutionCache[ch.id] ?: ch.res
                        val (nowProg, _) = EpgRepository.currentAndUpcoming(
                            EpgRepository.resolveChannelEpg(ch, epgByChannel),
                            nowEpochSec
                        )
                        CompactChannelCard(
                            channel = ch,
                            displayRes = res,
                            nowTitle = nowProg?.title.orEmpty(),
                            isFav = true,
                            imageLoader = imageLoader,
                            onClick = { onTuneChannel(ch) }
                        )
                    }
                }
            }
        }

        if (favMovies.isNotEmpty()) {
            item(key = "fav-mov-hdr") {
                Text(
                    text = "PELÍCULAS VOD FAVORITAS (${favMovies.size})",
                    color = Color(0xFFFFD700),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            item(key = "fav-mov-row") {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                    modifier = Modifier.focusRestorer()
                ) {
                    items(favMovies, key = { it.id }) { mov ->
                        LeanbackPosterCard(
                            title = mov.title,
                            origin = mov.effectiveCountry,
                            sourceBadge = "★ ${mov.source}",
                            posterUrl = mov.poster,
                            imageLoader = imageLoader,
                            onFocused = {},
                            onClick = { onPlayMovie(mov) }
                        )
                    }
                }
            }
        }

        if (favSeries.isNotEmpty()) {
            item(key = "fav-ser-hdr") {
                Text(
                    text = "SERIES VOD FAVORITAS (${favSeries.size})",
                    color = Color(0xFFFFD700),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            item(key = "fav-ser-row") {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                    modifier = Modifier.focusRestorer()
                ) {
                    items(favSeries, key = { it.id }) { ser ->
                        LeanbackPosterCard(
                            title = ser.title,
                            origin = ser.effectiveCountry,
                            sourceBadge = "★ ${ser.source}",
                            posterUrl = ser.poster,
                            imageLoader = imageLoader,
                            onFocused = {},
                            onClick = { onSelectSeries(ser) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LeanbackVodSpotlightBanner(
    title: String,
    yearLabel: String = "",
    category: String,
    origin: String,
    sourceLabel: String,
    posterUrl: String,
    synopsis: String,
    isFavorite: Boolean,
    imageLoader: ImageLoader,
    primaryButtonLabel: String,
    onPrimaryClick: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                Brush.horizontalGradient(
                    colors = listOf(Color(0xFF17223B), PanelBg)
                )
            )
            .padding(12.dp)
    ) {
        if (posterUrl.isNotBlank()) {
            AsyncImage(
                model = posterUrl,
                imageLoader = imageLoader,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(78.dp)
                    .height(114.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0D121D))
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OriginBadge(origin = origin)
                if (yearLabel.isNotBlank()) {
                    OriginBadge(origin = "Año: $yearLabel")
                }
                Text(
                    text = category,
                    color = MaterialTheme.colorScheme.secondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                if (sourceLabel.isNotBlank()) {
                    Text(
                        text = "• $sourceLabel",
                        color = Color(0xFFFFD700),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = title,
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = synopsis,
                color = Color(0xFFB0BEC5),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(7.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvActionButton(label = primaryButtonLabel, highlighted = true, onClick = onPrimaryClick)
                TvActionButton(
                    label = if (isFavorite) "★ En Favoritos" else "☆ Favorito",
                    highlighted = isFavorite,
                    onClick = onToggleFavorite
                )
            }
        }
    }
}

@Composable
private fun LeanbackPosterCard(
    title: String,
    origin: String,
    sourceBadge: String,
    posterUrl: String,
    imageLoader: ImageLoader,
    fillGridWidth: Boolean = false,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "posterScale")
    val sizeMod = if (fillGridWidth) Modifier.fillMaxWidth() else Modifier.width(165.dp)

    Column(
        modifier = sizeMod
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) CardActiveBg else CardBg)
            .border(
                width = 2.5.dp,
                color = if (focused) FocusBorderCyan else Color.Transparent,
                shape = RoundedCornerShape(10.dp)
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .focusable()
            .clickable(onClick = onClick)
            .padding(6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(7.dp))
                .background(Color(0xFF0D121D))
        ) {
            AsyncImage(
                model = posterUrl,
                imageLoader = imageLoader,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
            ) {
                OriginBadge(origin = origin)
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = title,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = if (focused) TextOverflow.Clip else TextOverflow.Ellipsis,
            modifier = if (focused) {
                Modifier
                    .fillMaxWidth()
                    .basicMarquee(iterations = Int.MAX_VALUE)
            } else {
                Modifier.fillMaxWidth()
            }
        )
        if (sourceBadge.isNotBlank()) {
            Text(
                text = sourceBadge,
                color = MaterialTheme.colorScheme.secondary,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun LeanbackEmptyState(title: String, subtitle: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(12.dp))
            .background(PanelBg)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = title,
                color = Color(0xFFFFD700),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = subtitle,
                color = Color(0xFFB0BEC5),
                fontSize = 13.sp
            )
        }
    }
}

@Composable
fun ChannelLogoBox(
    logoUrl: String,
    channelName: String,
    imageLoader: ImageLoader,
    sizeDp: Int
) {
    val initials = remember(channelName) {
        channelName.trim().split(Regex("\\s+")).take(2)
            .mapNotNull { it.firstOrNull()?.uppercaseChar() }
            .joinToString("")
            .ifEmpty { "TV" }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(sizeDp.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(Color(0xFF0D1320))
            .padding(3.dp)
    ) {
        Text(
            text = initials,
            color = Color(0xFF607D8B),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
        if (logoUrl.isNotBlank()) {
            AsyncImage(
                model = logoUrl,
                imageLoader = imageLoader,
                contentDescription = channelName,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun OriginBadge(origin: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFF1F2D3D))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = origin,
            color = MaterialTheme.colorScheme.secondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun BackupCountBadge(count: Int) {
    if (count <= 0) return
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFF16324A))
            .border(1.dp, Color(0x6600E5FF), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp)
    ) {
        Text(
            text = "+$count",
            color = Color(0xFF00E5FF),
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}
