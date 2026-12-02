@file:OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.ui.ExperimentalComposeUiApi::class
)

package ve.cleanroom.xplutotv

import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext
import java.text.Normalizer
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val BgObsidian = Color(0xFF070A11)
private val PanelBg = Color(0xFF101727)
private val CardBg = Color(0xFF16181E)
private val CardActiveBg = Color(0xFF252A34)
private val EpgInactiveBg = Color(0xFF16181E)
private val EpgFocusedBg = Color(0xFF252A34)
private val EpgMutedText = Color(0xFFA0A0A0)
private val FocusBorderCyan = Color(0xFF88D6F2)
private val AccentGold = Color(0xFFFFD700)

private val DIACRITICS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
private val TECH_NOISE_REGEX = Regex(
    """(?i)(?:\s*Programas\s+Usados:.*$|\s*Remasterizada\s+usando\s+el\s+video\s+original.*?(?:\.|$)|\s*\b(?:Virtualdub|Avisynth|Apowersoft(?:\s+Video\s+Converter)?|Goldwave|MkvToolnix|XviD|DivX|DVDRip|BRRip|HDRip|x264|H264)\b[^.]*\.?)"""
)

private fun tvNormalizeText(raw: String): String {
    val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
    return decomposed.replace(DIACRITICS_REGEX, "").lowercase().trim()
}

private fun cleanCommercialText(raw: String): String {
    return raw.replace(TECH_NOISE_REGEX, "")
        .replace(Regex("""\s+"""), " ")
        .trim(' ', '.', '-', '•')
}

private data class VodHeroState(
    val id: String,
    val title: String,
    val yearLabel: String,
    val durationLabel: String,
    val genre: String,
    val origin: String,
    val posterUrl: String,
    val synopsis: String,
    val isFavorite: Boolean,
    val isSeries: Boolean,
    val movie: MovieItem? = null,
    val series: SeriesIndexItem? = null
)

private enum class TvRailKind {
    SEARCH,
    LIVE,
    MOVIES,
    SERIES,
    SETTINGS
}

private data class TvRailEntry(
    val kind: TvRailKind,
    val tab: MainTab,
    val label: String
)

private val TV_RAIL_ENTRIES = listOf(
    TvRailEntry(TvRailKind.SEARCH, MainTab.SEARCH, "Buscar"),
    TvRailEntry(TvRailKind.LIVE, MainTab.LIVE, "TV en Vivo"),
    TvRailEntry(TvRailKind.MOVIES, MainTab.MOVIES, "Películas VOD"),
    TvRailEntry(TvRailKind.SERIES, MainTab.SERIES, "Series VOD"),
    TvRailEntry(TvRailKind.SETTINGS, MainTab.STATUS, "Ajustes")
)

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
    var showAlAireMiniGuide by remember { mutableStateOf(false) }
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
    var lastFocusedChannelIndex by remember { mutableIntStateOf(0) }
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
                tvNormalizeText("${ch.name} ${ch.cat} ${ch.effectiveCountry}").contains(normQuery)
            matchOrigin && matchCat && matchSearch
        }
    }

    val categoriesWithCount = remember(channels, selectedOrigin, favoriteChannelIds, normQuery) {
        val base = channels.filter { ch ->
            (selectedOrigin == "TODOS" || ch.effectiveCountry == selectedOrigin) &&
                (normQuery.isBlank() || tvNormalizeText("${ch.name} ${ch.cat} ${ch.effectiveCountry}").contains(normQuery))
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
                tvNormalizeText("${m.title} ${m.effectiveGenre} ${m.effectiveCountry} ${m.synopsis}").contains(normQuery)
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
                tvNormalizeText("${s.title} ${s.effectiveGenre} ${s.effectiveCountry} ${s.synopsis}").contains(normQuery)
            matchOrigin && matchCat && matchSearch
        }
    }

    val favChannels = remember(channels, favoriteChannelIds) { channels.filter { it.id in favoriteChannelIds } }
    val favMovies = remember(movies, favoriteMovieIds) { movies.filter { it.id in favoriteMovieIds } }
    val favSeries = remember(seriesList, favoriteSeriesIds) { seriesList.filter { it.id in favoriteSeriesIds } }

    // StateFlow inmediato para el Hero VOD superior sin recargar pantalla
    val movieHeroMutableFlow = remember { MutableStateFlow<VodHeroState?>(null) }
    val movieHeroStateFlow: StateFlow<VodHeroState?> = remember { movieHeroMutableFlow.asStateFlow() }
    val seriesHeroMutableFlow = remember { MutableStateFlow<VodHeroState?>(null) }
    val seriesHeroStateFlow: StateFlow<VodHeroState?> = remember { seriesHeroMutableFlow.asStateFlow() }

    LaunchedEffect(filteredMovies, favoriteMovieIds) {
        val current = movieHeroMutableFlow.value?.movie
        val target = if (current != null && filteredMovies.any { it.id == current.id }) {
            filteredMovies.first { it.id == current.id }
        } else {
            filteredMovies.firstOrNull()
        }
        movieHeroMutableFlow.value = target?.toHeroState(isFav = target.id in favoriteMovieIds)
    }

    LaunchedEffect(filteredSeries, favoriteSeriesIds) {
        val current = seriesHeroMutableFlow.value?.series
        val target = if (current != null && filteredSeries.any { it.id == current.id }) {
            filteredSeries.first { it.id == current.id }
        } else {
            filteredSeries.firstOrNull()
        }
        seriesHeroMutableFlow.value = target?.toHeroState(isFav = target.id in favoriteSeriesIds)
    }

    val fullscreenFocusRequester = remember { FocusRequester() }
    val firstOsdButtonFocusRequester = remember { FocusRequester() }
    val playPauseFocusRequester = remember { FocusRequester() }
    val alAireFirstFocusRequester = remember { FocusRequester() }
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
            showAlAireMiniGuide = false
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

    LaunchedEffect(showOsd, isFullscreen, osdTrigger, activeStreamTitle, isVodPaused, anyOverlayOpen, showAlAireMiniGuide) {
        if (isFullscreen && showOsd) {
            if (!isVodPaused && !anyOverlayOpen && !showAlAireMiniGuide) {
                delay(5_000L)
                showOsd = false
                osdButtonsHaveFocus = false
            }
        }
    }

    LaunchedEffect(showOsd, isFullscreen, anyOverlayOpen, showAlAireMiniGuide) {
        if (isFullscreen && !showOsd && !anyOverlayOpen && !showAlAireMiniGuide) {
            osdButtonsHaveFocus = false
            delay(30L)
            runCatching { fullscreenFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(showAlAireMiniGuide, isFullscreen) {
        if (isFullscreen && showAlAireMiniGuide) {
            delay(60L)
            runCatching { alAireFirstFocusRequester.requestFocus() }
        }
    }

    LaunchedEffect(osdFocusRequestTick) {
        if (osdFocusRequestTick > 0 && isFullscreen && showOsd && !anyOverlayOpen && !showAlAireMiniGuide) {
            delay(50L)
            if (isVodNow) {
                runCatching { playPauseFocusRequester.requestFocus() }
            } else {
                runCatching { firstOsdButtonFocusRequester.requestFocus() }
            }
        }
    }

    LaunchedEffect(showOsd, isFullscreen) {
        if (showOsd && isFullscreen && !anyOverlayOpen && !showAlAireMiniGuide) {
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
            showAlAireMiniGuide = false
            runCatching { fullscreenFocusRequester.requestFocus() }
        } else if (wasFullscreen) {
            wasFullscreen = false
            osdButtonsHaveFocus = false
            showAlAireMiniGuide = false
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

    BackHandler(enabled = true) {
        val now = System.currentTimeMillis()
        if (now - lastBackHandledMs < 200L) return@BackHandler
        lastBackHandledMs = now

        if (showDisplayOverlay) { showDisplayOverlay = false; return@BackHandler }
        if (showInfoOverlay) { showInfoOverlay = false; return@BackHandler }
        if (showEpgOverlay) { showEpgOverlay = false; return@BackHandler }
        if (showSpeedOverlay) { showSpeedOverlay = false; return@BackHandler }
        if (showCcOverlay) { showCcOverlay = false; return@BackHandler }
        if (showAutoNextCard) { showAutoNextCard = false; autoNextDismissed = true; return@BackHandler }

        if (isFullscreen && showAlAireMiniGuide) {
            showAlAireMiniGuide = false
            runCatching { fullscreenFocusRequester.requestFocus() }
            return@BackHandler
        }

        if (isFullscreen && showOsd) {
            showOsd = false
            osdButtonsHaveFocus = false
            runCatching { fullscreenFocusRequester.requestFocus() }
            return@BackHandler
        }

        if (isFullscreen) {
            if (isRestartedVod) onReturnToLive()
            onSetFullscreen(false)
            return@BackHandler
        }

        if (activeSeriesDetail != null) {
            onCloseSeriesDetail()
            return@BackHandler
        }

        if (selectedTab == MainTab.SEARCH) {
            if (searchQuery.isNotBlank()) onSearchQueryChange("") else onSelectTab(MainTab.LIVE)
            return@BackHandler
        }

        if (selectedTab != MainTab.LIVE) {
            onSelectTab(MainTab.LIVE)
            return@BackHandler
        }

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
        // Superficie ExoPlayer única desacoplada en la raíz (persiste viva al navegar guía, menús y fullscreen)
        val playerSurfaceModifier = when {
            isFullscreen -> Modifier
                .fillMaxSize()
                .zIndex(1f)
            showGuidePlayerSlot -> {
                val b = guidePreviewBounds!!
                Modifier
                    .offset { IntOffset(b.left.roundToInt(), b.top.roundToInt()) }
                    .size(with(density) { b.width.toDp() }, with(density) { b.height.toDp() })
                    .clip(RoundedCornerShape(14.dp))
                    .zIndex(2f)
            }
            else -> Modifier
                .offset { IntOffset(-240, -240) }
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
            hudBandwidthEnabled = false,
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

                        if (showAlAireMiniGuide) {
                            return@onPreviewKeyEvent when (event.nativeKeyEvent.keyCode) {
                                KeyEvent.KEYCODE_DPAD_UP -> {
                                    showAlAireMiniGuide = false
                                    runCatching { fullscreenFocusRequester.requestFocus() }
                                    true
                                }
                                else -> false
                            }
                        }

                        if (showOsd) {
                            if (event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && latestIsLive && !isRestartedVod) {
                                showOsd = false
                                osdButtonsHaveFocus = false
                                showAlAireMiniGuide = true
                                return@onPreviewKeyEvent true
                            }
                            return@onPreviewKeyEvent false
                        }

                        val isVodMode = !latestIsLive || isRestartedVod

                        when (event.nativeKeyEvent.keyCode) {
                            KeyEvent.KEYCODE_DPAD_DOWN -> {
                                if (!isVodMode && channels.isNotEmpty()) {
                                    showAlAireMiniGuide = true
                                    true
                                } else {
                                    showOsd = true
                                    osdTrigger++
                                    osdFocusRequestTick++
                                    true
                                }
                            }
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
                                }
                                showOsd = true
                                osdTrigger++
                                osdFocusRequestTick++
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (isVodMode) {
                                    val maxDur = exoPlayer.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                                    val target = (exoPlayer.currentPosition + 10_000L).coerceAtMost(maxDur)
                                    exoPlayer.seekTo(target)
                                    currentPositionMs = target
                                }
                                showOsd = true
                                osdTrigger++
                                osdFocusRequestTick++
                                true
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
                    visible = showOsd && !anyOverlayOpen && !showAlAireMiniGuide,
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
                            matchingVodForCurrentEpg?.let { match -> onRestartMatchingVod(match) }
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
                    onToggleEngine = {},
                    onOpenCcMenu = {
                        osdTrigger++
                        showCcOverlay = true
                    }
                )

                // MINI-GUÍA TRANSLÚCIDA "AL AIRE" EN PANTALLA COMPLETA (D-Pad Abajo)
                AlAireMiniGuideOverlay(
                    visible = showAlAireMiniGuide && !anyOverlayOpen,
                    channels = visibleChannels.ifEmpty { channels },
                    activeChannel = activeChannel,
                    epgByChannel = epgByChannel,
                    nowEpochSec = nowEpochSec,
                    favoriteChannelIds = favoriteChannelIds,
                    imageLoader = imageLoader,
                    firstFocusRequester = alAireFirstFocusRequester,
                    onSelectChannel = { ch ->
                        showAlAireMiniGuide = false
                        onTuneAndFullscreen(ch)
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
                            .border(2.dp, AccentGold, RoundedCornerShape(14.dp))
                            .padding(16.dp)
                    ) {
                        Text(
                            text = "Siguiente capítulo en: ${autoNextCountdownSec}s",
                            color = AccentGold,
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
            // CONTENIDO PRINCIPAL CON MARGEN DE 56.dp PARA EL RIEL FLOTANTE
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 56.dp, end = 16.dp, top = 10.dp, bottom = 10.dp)
                    .zIndex(1f)
            ) {
                if (isLoading && channels.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = AccentGold)
                    }
                } else {
                    when (selectedTab) {
                        MainTab.SEARCH -> {
                            UnifiedSearchTvScreen(
                                searchQuery = searchQuery,
                                searchCatalogIndex = searchCatalogIndex,
                                epgByChannel = epgByChannel,
                                nowEpochSec = nowEpochSec,
                                favoriteChannelIds = favoriteChannelIds,
                                imageLoader = imageLoader,
                                onSearchQueryChange = onSearchQueryChange,
                                onStartVoiceSearch = onStartVoiceSearch,
                                onSelectChannel = { ch -> onTuneAndFullscreen(ch) },
                                onSelectMovie = { movie ->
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
                                        cleanCommercialText(movie.synopsis),
                                        FavoriteEntityType.MOVIES,
                                        movie.id
                                    )
                                },
                                onSelectSeries = onSelectSeries
                            )
                        }

                        MainTab.LIVE, MainTab.FAVORITES, MainTab.RECENTS -> {
                            TwoZoneLiveEpgLayout(
                                visibleChannels = visibleChannels,
                                categoriesWithCount = categoriesWithCount,
                                selectedOrigin = selectedOrigin,
                                selectedCategory = selectedCategory,
                                epgByChannel = epgByChannel,
                                nowEpochSec = nowEpochSec,
                                currentActiveProgram = currentActiveProgram,
                                upcomingActivePrograms = upcomingActivePrograms,
                                activeChannel = activeChannel,
                                activeStreamTitle = activeStreamTitle,
                                activeStreamOrigin = activeStreamOrigin,
                                favoriteChannelIds = favoriteChannelIds,
                                channelListState = channelListState,
                                channelFocusRequesters = channelFocusRequesters,
                                imageLoader = imageLoader,
                                spanishDateText = spanishDateText,
                                clockShort = clockShort,
                                onSelectCategory = onSelectCategory,
                                onSelectOrigin = onSelectOrigin,
                                onChannelFocused = { idx, ch ->
                                    lastFocusedChannelIndex = idx
                                    onPreviewChannelFocus(ch)
                                },
                                onTuneChannel = onTuneChannel,
                                onEnterFullscreen = { onSetFullscreen(true) },
                                onToggleFavorite = {
                                    activeChannel?.let { onToggleChannelFavorite(it.id) }
                                },
                                onOpenEpg = { showEpgOverlay = true },
                                onOpenDetails = { showInfoOverlay = true },
                                onPreviewBoundsChanged = { rect -> guidePreviewBounds = rect }
                            )
                        }

                        MainTab.MOVIES -> {
                            TwoZoneVodMoviesScreen(
                                movies = filteredMovies,
                                favoriteMovieIds = favoriteMovieIds,
                                heroStateFlow = movieHeroStateFlow,
                                imageLoader = imageLoader,
                                onHeroFocused = { movie ->
                                    movieHeroMutableFlow.value = movie.toHeroState(movie.id in favoriteMovieIds)
                                },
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
                                        cleanCommercialText(movie.synopsis),
                                        FavoriteEntityType.MOVIES,
                                        movie.id
                                    )
                                }
                            )
                        }

                        MainTab.SERIES -> {
                            TwoZoneVodSeriesScreen(
                                seriesList = filteredSeries,
                                activeSeriesDetail = activeSeriesDetail,
                                isLoadingSeriesDetail = isLoadingSeriesDetail,
                                favoriteSeriesIds = favoriteSeriesIds,
                                heroStateFlow = seriesHeroStateFlow,
                                imageLoader = imageLoader,
                                onHeroFocused = { ser ->
                                    seriesHeroMutableFlow.value = ser.toHeroState(ser.id in favoriteSeriesIds)
                                },
                                onSelectSeries = onSelectSeries,
                                onCloseDetail = onCloseSeriesDetail,
                                onToggleSeriesFavorite = onToggleSeriesFavorite,
                                onPlaySeriesPlaylist = onPlaySeriesPlaylist
                            )
                        }

                        MainTab.STATUS -> {
                            CommercialSettingsTvScreen(
                                selectedOrigin = selectedOrigin,
                                aspectMode = aspectMode,
                                sleepTimerMinutes = sleepTimerMinutes,
                                isRefreshing = isRefreshing,
                                channelsCount = channels.size,
                                moviesCount = movies.size,
                                seriesCount = seriesList.size,
                                favoritesCount = favChannels.size + favMovies.size + favSeries.size,
                                spanishDateText = spanishDateText,
                                clockFull = clockFull,
                                onSelectOrigin = onSelectOrigin,
                                onCycleAspectMode = onCycleAspectMode,
                                onCycleSleepTimer = onCycleSleepTimer,
                                onRefreshCatalog = onRefreshCatalog
                            )
                        }

                        MainTab.REFRESH -> Unit
                    }
                }
            }

            // RIEL LATERAL ULTRAFINO FLOTANTE (56.dp solo iconos -> se expande al mover D-Pad al borde izquierdo)
            FloatingIconSidebarRail(
                selectedTab = selectedTab,
                isRefreshing = isRefreshing,
                onSelectTab = onSelectTab,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .zIndex(4f)
            )
        }

        // Overlays modales en capa superior
        Box(modifier = Modifier.fillMaxSize().zIndex(5f)) {
            DisplayOverlayPanel(
                visible = showDisplayOverlay,
                title = activeStreamTitle,
                sourceLabel = activeStreamSource,
                countryLabel = activeStreamOrigin,
                nativeRes = activeStreamNativeRes,
                currentEpgProgram = currentActiveProgram,
                telemetry = telemetry,
                hudBandwidthEnabled = false,
                sleepTimerMinutes = sleepTimerMinutes,
                spanishDateText = spanishDateText,
                liveClockText = clockFull,
                onToggleHudBandwidth = {},
                onCycleSleepTimer = onCycleSleepTimer,
                onSelectQuality = { h -> playerController.selectVideoQuality(h) },
                onClose = { showDisplayOverlay = false }
            )

            EpgScheduleOverlay(
                visible = showEpgOverlay,
                channelName = activeStreamTitle.ifBlank { "Programación" },
                programs = activeChannelPrograms,
                onClose = { showEpgOverlay = false }
            )

            TrackAndInfoOverlay(
                visible = showInfoOverlay,
                title = activeStreamTitle,
                category = activeStreamCategory,
                source = activeStreamSource,
                country = activeStreamOrigin,
                beltLabel = activeChannel?.effectiveBelt.orEmpty(),
                extendedSynopsis = cleanCommercialText(
                    currentActiveProgram?.desc?.takeIf { it.isNotBlank() } ?: activeVodSynopsis
                ),
                epgMetaLine = currentActiveProgram?.let { "${EpgRepository.formatRange(it)} • ${it.title}" }.orEmpty(),
                sources = streamSources,
                activeSourceIndex = activeSourceIndex,
                telemetry = telemetry,
                onSelectSource = onSelectSource,
                onSelectQuality = { h -> playerController.selectVideoQuality(h) },
                onSelectAudio = { opt -> playerController.selectAudioTrack(opt) },
                onAuditAudio = { playerController.auditAndSelectAudioTrack(context) },
                onSelectSubtitle = { opt -> playerController.selectSubtitleTrack(opt) },
                onClose = { showInfoOverlay = false }
            )

            SpeedSelectorOverlay(
                visible = showSpeedOverlay,
                currentSpeed = telemetry.playbackSpeed,
                onSelectSpeed = { spd -> playerController.setPlaybackSpeed(spd) },
                onClose = { showSpeedOverlay = false }
            )

            CcSelectionOverlay(
                visible = showCcOverlay,
                subtitleTracks = telemetry.subtitleTracks,
                isTranslateCcActive = telemetry.isTranslateCcActive,
                onSelectSubtitle = { opt -> playerController.selectSubtitleTrack(opt) },
                onToggleTranslateCc = { enabled -> playerController.setTranslateCcEnabled(enabled) },
                onClose = { showCcOverlay = false }
            )
        }
    }
}

private fun MovieItem.toHeroState(isFav: Boolean): VodHeroState {
    val dur = effectiveDuration
    return VodHeroState(
        id = id,
        title = cleanCommercialText(title),
        yearLabel = if (year > 0) "$year" else "Cine",
        durationLabel = if (dur > 0) "${dur} min" else "",
        genre = effectiveGenre,
        origin = effectiveCountry,
        posterUrl = poster,
        synopsis = cleanCommercialText(synopsis).ifBlank {
            "Disfruta de esta producción disponible bajo demanda."
        },
        isFavorite = isFav,
        isSeries = false,
        movie = this
    )
}

private fun SeriesIndexItem.toHeroState(isFav: Boolean): VodHeroState {
    val epsCount = effectiveSeasons.sumOf { it.episodes.size }
    return VodHeroState(
        id = id,
        title = cleanCommercialText(title),
        yearLabel = if (year > 0) "$year" else "Serie",
        durationLabel = if (epsCount > 0) "$epsCount episodios" else "",
        genre = effectiveGenre,
        origin = effectiveCountry,
        posterUrl = poster,
        synopsis = cleanCommercialText(synopsis).ifBlank {
            "Selecciona esta serie para explorar sus temporadas y capítulos."
        },
        isFavorite = isFav,
        isSeries = true,
        series = this
    )
}

@Composable
private fun FloatingIconSidebarRail(
    selectedTab: MainTab,
    isRefreshing: Boolean,
    onSelectTab: (MainTab) -> Unit,
    modifier: Modifier = Modifier
) {
    var railHasFocus by remember { mutableStateOf(false) }
    val railWidth by animateDpAsState(if (railHasFocus) 212.dp else 56.dp, label = "railWidth")

    Column(
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .width(railWidth)
            .fillMaxHeight()
            .background(
                if (railHasFocus) {
                    Brush.horizontalGradient(
                        colors = listOf(Color(0xF5070B14), Color(0xDC0B111F), Color.Transparent)
                    )
                } else {
                    Brush.horizontalGradient(
                        colors = listOf(Color(0x88070B14), Color.Transparent)
                    )
                }
            )
            .onFocusChanged { railHasFocus = it.hasFocus }
            .padding(vertical = 20.dp, horizontal = 8.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .focusRestorer()
        ) {
            TV_RAIL_ENTRIES.forEach { entry ->
                val active = when (entry.tab) {
                    MainTab.LIVE -> selectedTab in setOf(MainTab.LIVE, MainTab.FAVORITES, MainTab.RECENTS)
                    else -> selectedTab == entry.tab
                }
                var focused by remember { mutableStateOf(false) }
                val scale by animateFloatAsState(if (focused) 1.08f else 1f, label = "railItemScale")

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (railHasFocus) Arrangement.Start else Arrangement.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .shadow(
                            elevation = if (focused) 10.dp else 0.dp,
                            shape = RoundedCornerShape(8.dp),
                            ambientColor = FocusBorderCyan,
                            spotColor = FocusBorderCyan
                        )
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            when {
                                focused -> EpgFocusedBg
                                active -> Color(0x44FFD700)
                                else -> Color(0x5516181E)
                            }
                        )
                        .border(
                            width = if (focused) 2.5.dp else 0.dp,
                            color = if (focused) FocusBorderCyan else Color.Transparent,
                            shape = RoundedCornerShape(8.dp)
                        )
                        .onFocusChanged { focused = it.isFocused }
                        .focusable()
                        .clickable { onSelectTab(entry.tab) }
                        .padding(horizontal = if (railHasFocus) 10.dp else 0.dp)
                ) {
                    RailVectorIcon(
                        kind = entry.kind,
                        tint = when {
                            focused -> FocusBorderCyan
                            active -> AccentGold
                            else -> Color(0xFFCFD8DC)
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    if (railHasFocus) {
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = if (entry.kind == TvRailKind.SETTINGS && isRefreshing) "${entry.label}…" else entry.label,
                            color = if (focused) Color.White else if (active) AccentGold else Color(0xFFE0E6ED),
                            fontSize = 13.sp,
                            fontWeight = if (active || focused) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RailVectorIcon(kind: TvRailKind, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.10f, cap = StrokeCap.Round)
        when (kind) {
            TvRailKind.SEARCH -> {
                val r = w * 0.28f
                val cx = w * 0.42f
                val cy = h * 0.42f
                drawCircle(color = tint, radius = r, center = Offset(cx, cy), style = stroke)
                drawLine(
                    color = tint,
                    start = Offset(cx + r * 0.72f, cy + r * 0.72f),
                    end = Offset(w * 0.86f, h * 0.86f),
                    strokeWidth = w * 0.11f,
                    cap = StrokeCap.Round
                )
            }
            TvRailKind.LIVE -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.10f, h * 0.22f),
                    size = Size(w * 0.80f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.10f, w * 0.10f),
                    style = stroke
                )
                drawLine(
                    color = tint,
                    start = Offset(w * 0.34f, h * 0.88f),
                    end = Offset(w * 0.66f, h * 0.88f),
                    strokeWidth = w * 0.10f,
                    cap = StrokeCap.Round
                )
                drawCircle(color = Color(0xFFE53935), radius = w * 0.08f, center = Offset(w * 0.76f, h * 0.36f))
            }
            TvRailKind.MOVIES -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.14f),
                    size = Size(w * 0.76f, h * 0.72f),
                    cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
                    style = stroke
                )
                drawLine(color = tint, start = Offset(w * 0.12f, h * 0.36f), end = Offset(w * 0.88f, h * 0.36f), strokeWidth = w * 0.09f)
                drawLine(color = tint, start = Offset(w * 0.34f, h * 0.14f), end = Offset(w * 0.24f, h * 0.36f), strokeWidth = w * 0.08f)
                drawLine(color = tint, start = Offset(w * 0.62f, h * 0.14f), end = Offset(w * 0.52f, h * 0.36f), strokeWidth = w * 0.08f)
            }
            TvRailKind.SERIES -> {
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.22f, h * 0.14f),
                    size = Size(w * 0.66f, h * 0.54f),
                    cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
                    style = stroke
                )
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.12f, h * 0.30f),
                    size = Size(w * 0.66f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.08f, w * 0.08f),
                    style = stroke
                )
            }
            TvRailKind.SETTINGS -> {
                val cx = w * 0.5f
                val cy = h * 0.5f
                drawCircle(color = tint, radius = w * 0.18f, center = Offset(cx, cy), style = stroke)
                drawCircle(color = tint, radius = w * 0.34f, center = Offset(cx, cy), style = stroke)
                for (i in 0 until 6) {
                    val ang = (i * 60.0) * Math.PI / 180.0
                    val sx = cx + (w * 0.34f * cos(ang)).toFloat()
                    val sy = cy + (h * 0.34f * sin(ang)).toFloat()
                    val ex = cx + (w * 0.45f * cos(ang)).toFloat()
                    val ey = cy + (h * 0.45f * sin(ang)).toFloat()
                    drawLine(color = tint, start = Offset(sx, sy), end = Offset(ex, ey), strokeWidth = w * 0.10f, cap = StrokeCap.Round)
                }
            }
        }
    }
}

/**
 * ZONA SUPERIOR (45%) + ZONA INFERIOR EPG DE 3 PANELES (55%) PARA TV EN VIVO
 */
@Composable
private fun TwoZoneLiveEpgLayout(
    visibleChannels: List<ChannelItem>,
    categoriesWithCount: List<Pair<String, Int>>,
    selectedOrigin: String,
    selectedCategory: String,
    epgByChannel: Map<String, List<EpgProgram>>,
    nowEpochSec: Long,
    currentActiveProgram: EpgProgram?,
    upcomingActivePrograms: List<EpgProgram>,
    activeChannel: ChannelItem?,
    activeStreamTitle: String,
    activeStreamOrigin: String,
    favoriteChannelIds: Set<String>,
    channelListState: LazyListState,
    channelFocusRequesters: MutableMap<Int, FocusRequester>,
    imageLoader: ImageLoader,
    spanishDateText: String,
    clockShort: String,
    onSelectCategory: (String) -> Unit,
    onSelectOrigin: (String) -> Unit,
    onChannelFocused: (Int, ChannelItem) -> Unit,
    onTuneChannel: (ChannelItem, Boolean) -> Unit,
    onEnterFullscreen: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenEpg: () -> Unit,
    onOpenDetails: () -> Unit,
    onPreviewBoundsChanged: (Rect) -> Unit
) {
    val epgTimelineState = rememberLazyListState()

    // Sincronizar desplazamiento vertical del panel de bloques EPG con la columna de canales
    LaunchedEffect(channelListState.firstVisibleItemIndex, channelListState.firstVisibleItemScrollOffset) {
        runCatching {
            epgTimelineState.scrollToItem(
                channelListState.firstVisibleItemIndex,
                channelListState.firstVisibleItemScrollOffset
            )
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // ZONA SUPERIOR (Top 45%): Video ExoPlayer 16:9 + Información de señal en vivo
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.45f)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(14.dp))
                    .border(1.dp, Color(0xFF24314A), RoundedCornerShape(14.dp))
                    .onGloballyPositioned { coords -> onPreviewBoundsChanged(coords.boundsInRoot()) }
            )

            Column(
                verticalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(Color(0xFF131C30), PanelBg)
                        )
                    )
                    .padding(16.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0xFFE53935))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text("EN VIVO", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                            }
                            if (activeStreamOrigin.isNotBlank()) {
                                OriginBadge(origin = activeStreamOrigin)
                            }
                            activeChannel?.cat?.takeIf { it.isNotBlank() }?.let {
                                OriginBadge(origin = it)
                            }
                        }
                        Text(
                            text = "$spanishDateText • $clockShort",
                            color = Color(0xFF90A4AE),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        activeChannel?.let {
                            ChannelLogoBox(it.logo, it.name, imageLoader, 42)
                        }
                        Text(
                            text = activeStreamTitle.ifBlank { "Selecciona un canal" },
                            color = Color.White,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (currentActiveProgram != null) {
                        val pct = EpgRepository.progressFraction(currentActiveProgram, nowEpochSec)
                        Text(
                            text = "${EpgRepository.formatRange(currentActiveProgram)}  •  ${currentActiveProgram.title}",
                            color = AccentGold,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (currentActiveProgram.desc.isNotBlank()) {
                            Text(
                                text = cleanCommercialText(currentActiveProgram.desc),
                                color = Color(0xFFB0BEC5),
                                fontSize = 12.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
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
                                    .background(AccentGold)
                            )
                        }
                    } else {
                        Text(
                            text = upcomingActivePrograms.firstOrNull()?.let {
                                "A continuación (${EpgRepository.formatLocalTime(it.start)}): ${it.title}"
                            } ?: "Programación abierta en emisión continua • Presiona OK para ver en pantalla completa",
                            color = Color(0xFFB0BEC5),
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                val isFav = activeChannel != null && activeChannel.id in favoriteChannelIds
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TvHeroButton(
                        label = "▶ Pantalla Completa",
                        primary = true,
                        onClick = onEnterFullscreen
                    )
                    TvHeroButton(
                        label = if (isFav) "★ Favorito" else "☆ Favorito",
                        primary = false,
                        onClick = onToggleFavorite
                    )
                    TvHeroButton(
                        label = "📅 Programación",
                        primary = false,
                        onClick = onOpenEpg
                    )
                    TvHeroButton(
                        label = "ℹ️ Detalles",
                        primary = false,
                        onClick = onOpenDetails
                    )
                }
            }
        }

        // ZONA INFERIOR (Bottom 55%): EPG de 3 paneles horizontales
        // Panel 1: Categorías | Panel 2: Canales (número + logo) | Panel 3: Bloques horizontales EPG
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.55f)
        ) {
            // PANEL 1: COLUMNA DE CATEGORÍAS
            Column(
                modifier = Modifier
                    .width(196.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PanelBg)
                    .padding(8.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "CATEGORÍAS",
                        color = AccentGold,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp
                    )
                    // Selector compacto de país cíclico
                    var countryBtnFocused by remember { mutableStateOf(false) }
                    val cScale by animateFloatAsState(if (countryBtnFocused) 1.10f else 1f, label = "countryChip")
                    Box(
                        modifier = Modifier
                            .graphicsLayer { scaleX = cScale; scaleY = cScale }
                            .shadow(
                                elevation = if (countryBtnFocused) 10.dp else 0.dp,
                                shape = RoundedCornerShape(8.dp),
                                ambientColor = FocusBorderCyan,
                                spotColor = FocusBorderCyan
                            )
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (countryBtnFocused) EpgFocusedBg else EpgInactiveBg)
                            .border(
                                width = if (countryBtnFocused) 2.5.dp else 0.dp,
                                color = if (countryBtnFocused) FocusBorderCyan else Color.Transparent,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .onFocusChanged { countryBtnFocused = it.isFocused }
                            .focusable()
                            .clickable {
                                val list = CatalogConstants.COUNTRY_FILTERS
                                val next = list[(list.indexOf(selectedOrigin) + 1).coerceAtLeast(0) % list.size]
                                onSelectOrigin(next)
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = if (selectedOrigin == "TODOS") "🌍 TODOS" else selectedOrigin,
                            color = MaterialTheme.colorScheme.secondary,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .focusRestorer()
                ) {
                    items(categoriesWithCount, key = { "epg-cat-${it.first}" }) { (cat, count) ->
                        val selected = selectedCategory == cat
                        var focused by remember { mutableStateOf(false) }
                        val scale by animateFloatAsState(if (focused) 1.04f else 1f, label = "catRowScale")
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer { scaleX = scale; scaleY = scale }
                                .shadow(
                                    elevation = if (focused) 10.dp else 0.dp,
                                    shape = RoundedCornerShape(8.dp),
                                    ambientColor = FocusBorderCyan,
                                    spotColor = FocusBorderCyan
                                )
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    when {
                                        focused -> EpgFocusedBg
                                        selected -> AccentGold
                                        else -> EpgInactiveBg
                                    }
                                )
                                .border(
                                    width = if (focused) 2.5.dp else 0.dp,
                                    color = if (focused) FocusBorderCyan else Color.Transparent,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .onFocusChanged {
                                    focused = it.isFocused
                                    if (it.isFocused && !selected) {
                                        onSelectCategory(cat)
                                    }
                                }
                                .focusable()
                                .clickable { onSelectCategory(cat) }
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = cat,
                                color = if (selected && !focused) Color.Black else if (focused) Color.White else EpgMutedText,
                                fontSize = 12.sp,
                                fontWeight = if (selected || focused) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "$count",
                                color = if (selected && !focused) Color(0xFF1F2937) else EpgMutedText,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // PANEL 2: COLUMNA DE CANALES (Número + Logo)
            Column(
                modifier = Modifier
                    .width(276.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PanelBg)
                    .padding(8.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "CANALES",
                        color = MaterialTheme.colorScheme.secondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = "${visibleChannels.size} señales",
                        color = Color(0xFF90A4AE),
                        fontSize = 10.sp
                    )
                }

                if (visibleChannels.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Sin canales", color = Color(0xFF78909C), fontSize = 12.sp)
                    }
                } else {
                    LazyColumn(
                        state = channelListState,
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .focusRestorer()
                    ) {
                        itemsIndexed(visibleChannels, key = { _, ch -> "ch-${ch.id}" }) { idx, channel ->
                            val isPlaying = activeChannel?.id == channel.id
                            val isFav = channel.id in favoriteChannelIds
                            val req = remember(idx) { channelFocusRequesters.getOrPut(idx) { FocusRequester() } }
                            var focused by remember { mutableStateOf(false) }
                            val scale by animateFloatAsState(if (focused) 1.03f else 1f, label = "epgChScale")

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp)
                                    .graphicsLayer { scaleX = scale; scaleY = scale }
                                    .shadow(
                                        elevation = if (focused) 10.dp else 0.dp,
                                        shape = RoundedCornerShape(14.dp),
                                        ambientColor = FocusBorderCyan,
                                        spotColor = FocusBorderCyan
                                    )
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(
                                        when {
                                            focused -> EpgFocusedBg
                                            isPlaying -> Color(0xFF1D222D)
                                            else -> EpgInactiveBg
                                        }
                                    )
                                    .border(
                                        width = if (focused) 2.5.dp else 0.dp,
                                        color = if (focused) FocusBorderCyan else Color.Transparent,
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    .focusRequester(req)
                                    .onFocusChanged {
                                        focused = it.isFocused
                                        if (it.isFocused) onChannelFocused(idx, channel)
                                    }
                                    .focusable()
                                    .clickable { onTuneChannel(channel, isPlaying) }
                                    .padding(horizontal = 8.dp)
                            ) {
                                Text(
                                    text = (idx + 1).toString().padStart(3, '0'),
                                    color = if (isPlaying || focused) AccentGold else Color(0xFF78909C),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(28.dp)
                                )
                                ChannelLogoBox(
                                    logoUrl = channel.logo,
                                    channelName = channel.name,
                                    imageLoader = imageLoader,
                                    sizeDp = 34
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = channel.name,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = if (isPlaying || focused) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                if (isFav) {
                                    Text("★", color = AccentGold, fontSize = 11.sp, modifier = Modifier.padding(start = 4.dp))
                                }
                                if (isPlaying) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFFE53935))
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // PANEL 3: BLOQUES HORIZONTALES DE PROGRAMACIÓN (EPG TIMELINE)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PanelBg)
                    .padding(8.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "PROGRAMACIÓN EN CURSO Y PRÓXIMOS BLOQUES",
                        color = AccentGold,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp
                    )
                    Text(
                        text = "Hoy • $clockShort",
                        color = Color(0xFF90A4AE),
                        fontSize = 10.sp
                    )
                }

                if (visibleChannels.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("Sin bloques horarios", color = Color(0xFF78909C), fontSize = 12.sp)
                    }
                } else {
                    LazyColumn(
                        state = epgTimelineState,
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .focusRestorer()
                    ) {
                        itemsIndexed(visibleChannels, key = { _, ch -> "epg-row-${ch.id}" }) { _, channel ->
                            val isPlaying = activeChannel?.id == channel.id
                            val chProgs = EpgRepository.resolveChannelEpg(channel, epgByChannel)
                            val (nowProg, nextProgs) = EpgRepository.currentAndUpcoming(chProgs, nowEpochSec)

                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp)
                                    .focusRestorer()
                            ) {
                                if (nowProg == null && nextProgs.isEmpty()) {
                                    item(key = "live-block-${channel.id}") {
                                        EpgScheduleBlock(
                                            timeRange = "En vivo",
                                            title = "${channel.name} • ${channel.cat}",
                                            progress = if (isPlaying) 1f else 0f,
                                            isCurrent = true,
                                            isPlayingChannel = isPlaying,
                                            widthDp = 280,
                                            onClick = { onTuneChannel(channel, isPlaying) }
                                        )
                                    }
                                } else {
                                    if (nowProg != null) {
                                        item(key = "now-${channel.id}-${nowProg.start}") {
                                            EpgScheduleBlock(
                                                timeRange = EpgRepository.formatRange(nowProg),
                                                title = nowProg.title,
                                                progress = EpgRepository.progressFraction(nowProg, nowEpochSec),
                                                isCurrent = true,
                                                isPlayingChannel = isPlaying,
                                                widthDp = 230,
                                                onClick = { onTuneChannel(channel, isPlaying) }
                                            )
                                        }
                                    }
                                    items(nextProgs, key = { p -> "next-${channel.id}-${p.start}-${p.title}" }) { prog ->
                                        EpgScheduleBlock(
                                            timeRange = EpgRepository.formatRange(prog),
                                            title = prog.title,
                                            progress = 0f,
                                            isCurrent = false,
                                            isPlayingChannel = false,
                                            widthDp = 195,
                                            onClick = { onTuneChannel(channel, isPlaying) }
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
}

@Composable
private fun EpgScheduleBlock(
    timeRange: String,
    title: String,
    progress: Float,
    isCurrent: Boolean,
    isPlayingChannel: Boolean,
    widthDp: Int,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.04f else 1f, label = "epgBlockScale")

    Column(
        verticalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier
            .width(widthDp.dp)
            .fillMaxHeight()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(
                elevation = if (focused) 10.dp else 0.dp,
                shape = RoundedCornerShape(8.dp),
                ambientColor = FocusBorderCyan,
                spotColor = FocusBorderCyan
            )
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) EpgFocusedBg else EpgInactiveBg)
            .border(
                width = if (focused) 2.5.dp else 0.dp,
                color = if (focused) FocusBorderCyan else Color.Transparent,
                shape = RoundedCornerShape(8.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = timeRange,
            color = if (focused) FocusBorderCyan else if (isCurrent) AccentGold else EpgMutedText,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
        Text(
            text = title,
            color = if (focused || isPlayingChannel) Color.White else EpgMutedText,
            fontSize = 12.sp,
            fontWeight = if (isCurrent || focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (isCurrent && progress > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(0xFF28354E))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .background(AccentGold)
                )
            }
        }
    }
}

/**
 * ZONA SUPERIOR HERO (45% + StateFlow) + ZONA INFERIOR CARRUSELES 2:3 (55%) PARA PELÍCULAS VOD
 */
@Composable
private fun TwoZoneVodMoviesScreen(
    movies: List<MovieItem>,
    favoriteMovieIds: Set<String>,
    heroStateFlow: StateFlow<VodHeroState?>,
    imageLoader: ImageLoader,
    onHeroFocused: (MovieItem) -> Unit,
    onToggleMovieFavorite: (String) -> Unit,
    onPlayMovie: (MovieItem) -> Unit
) {
    if (movies.isEmpty()) {
        LeanbackEmptyState(
            title = "Sin películas disponibles",
            subtitle = "Explora la pestaña Ajustes para restaurar el filtro de región a TODOS."
        )
        return
    }

    val hero by heroStateFlow.collectAsState()
    val rows = remember(movies, favoriteMovieIds) {
        buildList {
            val favs = movies.filter { it.id in favoriteMovieIds }
            if (favs.isNotEmpty()) add("★ Tus Favoritas" to favs)
            add("Películas Destacadas" to movies.take(25))
            movies.groupBy { it.effectiveGenre }
                .entries
                .sortedByDescending { it.value.size }
                .forEach { (genre, list) ->
                    if (list.isNotEmpty()) add(genre to list)
                }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // ZONA SUPERIOR (45%): Hero Section reactivo por StateFlow
        VodHeroSection(
            hero = hero,
            imageLoader = imageLoader,
            primaryLabel = "▶ Reproducir",
            onPrimaryClick = { hero?.movie?.let(onPlayMovie) },
            onToggleFavorite = { hero?.id?.let(onToggleMovieFavorite) },
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.45f)
        )

        // ZONA INFERIOR (55%): Carruseles horizontales LazyRow de pósteres verticales 2:3
        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(24.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.55f)
                .focusRestorer()
        ) {
            items(rows, key = { "mov-shelf-${it.first}" }) { (rowTitle, itemsList) ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = rowTitle,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 20.dp)
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                        modifier = Modifier.focusRestorer()
                    ) {
                        items(itemsList, key = { "${rowTitle}-${it.id}" }) { movie ->
                            val yTag = if (movie.year > 0) " (${movie.year})" else ""
                            LeanbackPosterCard(
                                title = "${cleanCommercialText(movie.title)}$yTag",
                                origin = movie.effectiveCountry,
                                sourceBadge = if (movie.id in favoriteMovieIds) "★ ${movie.effectiveGenre}" else movie.effectiveGenre,
                                posterUrl = movie.poster,
                                imageLoader = imageLoader,
                                onFocused = { onHeroFocused(movie) },
                                onClick = { onPlayMovie(movie) }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * ZONA SUPERIOR HERO (45% + StateFlow) + ZONA INFERIOR CARRUSELES 2:3 (55%) PARA SERIES VOD
 */
@Composable
private fun TwoZoneVodSeriesScreen(
    seriesList: List<SeriesIndexItem>,
    activeSeriesDetail: SeriesDetailResponse?,
    isLoadingSeriesDetail: Boolean,
    favoriteSeriesIds: Set<String>,
    heroStateFlow: StateFlow<VodHeroState?>,
    imageLoader: ImageLoader,
    onHeroFocused: (SeriesIndexItem) -> Unit,
    onSelectSeries: (SeriesIndexItem) -> Unit,
    onCloseDetail: () -> Unit,
    onToggleSeriesFavorite: (String) -> Unit,
    onPlaySeriesPlaylist: (playlist: List<SeriesEpisodeEntry>, index: Int) -> Unit
) {
    if (isLoadingSeriesDetail) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = AccentGold)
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
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PanelBg)
                    .padding(14.dp)
            ) {
                if (activeSeriesDetail.poster.isNotBlank()) {
                    AsyncImage(
                        model = activeSeriesDetail.poster,
                        imageLoader = imageLoader,
                        contentDescription = activeSeriesDetail.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .width(74.dp)
                            .height(111.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = cleanCommercialText(activeSeriesDetail.title),
                            color = Color.White,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        OriginBadge(origin = activeSeriesDetail.origin)
                    }
                    if (activeSeriesDetail.synopsis.isNotBlank()) {
                        Text(
                            text = cleanCommercialText(activeSeriesDetail.synopsis),
                            color = Color(0xFFB0BEC5),
                            fontSize = 12.sp,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvHeroButton(label = "← Volver", primary = true, onClick = onCloseDetail)
                        val isFav = activeSeriesDetail.id in favoriteSeriesIds
                        TvHeroButton(
                            label = if (isFav) "★ En Favoritos" else "☆ Favorito",
                            primary = false,
                            onClick = { onToggleSeriesFavorite(activeSeriesDetail.id) }
                        )
                    }
                }
            }

            LazyColumn(
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.focusRestorer()
            ) {
                activeSeriesDetail.seasons.forEach { season ->
                    val seasonPlaylist = season.episodes.sortedBy { it.num }.map { ep ->
                        SeriesEpisodeEntry(
                            seriesId = activeSeriesDetail.id,
                            seriesTitle = cleanCommercialText(activeSeriesDetail.title),
                            seriesOrigin = activeSeriesDetail.origin,
                            seriesSynopsis = cleanCommercialText(activeSeriesDetail.synopsis),
                            seriesPoster = activeSeriesDetail.poster,
                            seasonNumber = season.season,
                            episode = ep
                        )
                    }
                    item(key = "tv-season-${season.season}") {
                        Text(
                            text = "TEMPORADA ${season.season}",
                            color = AccentGold,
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
                                .shadow(
                                    elevation = if (focused) 10.dp else 0.dp,
                                    shape = RoundedCornerShape(14.dp),
                                    ambientColor = FocusBorderCyan,
                                    spotColor = FocusBorderCyan
                                )
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (focused) EpgFocusedBg else EpgInactiveBg)
                                .border(
                                    width = if (focused) 2.5.dp else 0.dp,
                                    color = if (focused) FocusBorderCyan else Color.Transparent,
                                    shape = RoundedCornerShape(14.dp)
                                )
                                .onFocusChanged { focused = it.isFocused }
                                .focusable()
                                .clickable { onPlaySeriesPlaylist(seasonPlaylist, idx) }
                                .padding(12.dp)
                        ) {
                            Text(
                                text = "E${ep.num}  •  ${cleanCommercialText(ep.title)}",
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
            title = "Sin series disponibles",
            subtitle = "Explora Ajustes para restaurar el filtro de región a TODOS."
        )
        return
    }

    val hero by heroStateFlow.collectAsState()
    val rows = remember(seriesList, favoriteSeriesIds) {
        buildList {
            val favs = seriesList.filter { it.id in favoriteSeriesIds }
            if (favs.isNotEmpty()) add("★ Tus Series Favoritas" to favs)
            add("Series Recomendadas" to seriesList.take(25))
            seriesList.groupBy { it.effectiveGenre }
                .entries
                .sortedByDescending { it.value.size }
                .forEach { (genre, list) ->
                    if (list.isNotEmpty()) add(genre to list)
                }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        VodHeroSection(
            hero = hero,
            imageLoader = imageLoader,
            primaryLabel = "▶ Ver Episodios",
            onPrimaryClick = { hero?.series?.let(onSelectSeries) },
            onToggleFavorite = { hero?.id?.let(onToggleSeriesFavorite) },
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.45f)
        )

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(24.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(0.55f)
                .focusRestorer()
        ) {
            items(rows, key = { "ser-shelf-${it.first}" }) { (rowTitle, itemsList) ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = rowTitle,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(start = 20.dp)
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                        modifier = Modifier.focusRestorer()
                    ) {
                        items(itemsList, key = { "${rowTitle}-${it.id}" }) { ser ->
                            val yTag = if (ser.year > 0) " (${ser.year})" else ""
                            LeanbackPosterCard(
                                title = "${cleanCommercialText(ser.title)}$yTag",
                                origin = ser.effectiveCountry,
                                sourceBadge = if (ser.id in favoriteSeriesIds) "★ ${ser.effectiveGenre}" else ser.effectiveGenre,
                                posterUrl = ser.poster,
                                imageLoader = imageLoader,
                                onFocused = { onHeroFocused(ser) },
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
private fun VodHeroSection(
    hero: VodHeroState?,
    imageLoader: ImageLoader,
    primaryLabel: String,
    onPrimaryClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF0D1424))
    ) {
        if (hero != null) {
            if (hero.posterUrl.isNotBlank()) {
                AsyncImage(
                    model = hero.posterUrl,
                    imageLoader = imageLoader,
                    contentDescription = hero.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Gradiente horizontal + inferior oscuro tipo Pluto TV Hero
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(Color(0xF5070A11), Color(0xCC070A11), Color(0x55070A11))
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0x99070A11), BgObsidian)
                        )
                    )
            )

            Column(
                verticalArrangement = Arrangement.Bottom,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 18.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OriginBadge(origin = hero.yearLabel)
                    if (hero.durationLabel.isNotBlank()) {
                        OriginBadge(origin = hero.durationLabel)
                    }
                    OriginBadge(origin = hero.genre)
                    if (hero.origin.isNotBlank() && hero.origin != "Otros") {
                        OriginBadge(origin = hero.origin)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = hero.title,
                    color = Color.White,
                    fontSize = 32.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(0.75f)
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = hero.synopsis,
                    color = Color(0xFFD5DCE4),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(0.72f)
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvHeroButton(label = primaryLabel, primary = true, onClick = onPrimaryClick)
                    TvHeroButton(
                        label = if (hero.isFavorite) "★ En Favoritos" else "☆ Favorito",
                        primary = false,
                        onClick = onToggleFavorite
                    )
                }
            }
        }
    }
}

@Composable
private fun TvHeroButton(
    label: String,
    primary: Boolean,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "heroBtnScale")
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(
                elevation = if (focused) 10.dp else 0.dp,
                shape = RoundedCornerShape(8.dp),
                ambientColor = FocusBorderCyan,
                spotColor = FocusBorderCyan
            )
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    focused -> EpgFocusedBg
                    primary -> Color(0xFF283A5E)
                    else -> EpgInactiveBg
                }
            )
            .border(
                width = if (focused) 2.5.dp else 0.dp,
                color = if (focused) FocusBorderCyan else Color.Transparent,
                shape = RoundedCornerShape(8.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

/**
 * MINI-GUÍA TRANSLÚCIDA "AL AIRE" EN PANTALLA COMPLETA (Activada con D-Pad Abajo)
 */
@Composable
private fun AlAireMiniGuideOverlay(
    visible: Boolean,
    channels: List<ChannelItem>,
    activeChannel: ChannelItem?,
    epgByChannel: Map<String, List<EpgProgram>>,
    nowEpochSec: Long,
    favoriteChannelIds: Set<String>,
    imageLoader: ImageLoader,
    firstFocusRequester: FocusRequester,
    onSelectChannel: (ChannelItem) -> Unit
) {
    AnimatedVisibility(
        visible = visible && channels.isNotEmpty(),
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
        modifier = Modifier.fillMaxSize()
    ) {
        val listState = rememberLazyListState()
        val activeIndex = remember(channels, activeChannel?.id) {
            channels.indexOfFirst { it.id == activeChannel?.id }.coerceAtLeast(0)
        }
        LaunchedEffect(visible, activeIndex) {
            if (visible && channels.isNotEmpty()) {
                runCatching { listState.scrollToItem(activeIndex) }
                delay(40L)
                runCatching { firstFocusRequester.requestFocus() }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0xCC060912), Color(0xEB060912))
                        )
                    )
                    .padding(horizontal = 28.dp, vertical = 18.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFE53935))
                        )
                        Text(
                            text = "AL AIRE",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.sp
                        )
                        Text(
                            text = "• ${channels.size} canales disponibles",
                            color = AccentGold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = "◄/► Explorar • OK Sintonizar • ▲ / Atrás Cerrar",
                        color = Color(0xFFB0BEC5),
                        fontSize = 11.sp
                    )
                }

                LazyRow(
                    state = listState,
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRestorer()
                ) {
                    itemsIndexed(channels, key = { _, ch -> "alaire-${ch.id}" }) { idx, ch ->
                        val isPlaying = ch.id == activeChannel?.id
                        val isFav = ch.id in favoriteChannelIds
                        val (nowProg, _) = EpgRepository.currentAndUpcoming(
                            EpgRepository.resolveChannelEpg(ch, epgByChannel),
                            nowEpochSec
                        )
                        val cardModifier = if (idx == activeIndex) Modifier.focusRequester(firstFocusRequester) else Modifier
                        AlAireChannelCard(
                            channelNumber = idx + 1,
                            channel = ch,
                            nowTitle = nowProg?.title.orEmpty(),
                            isPlaying = isPlaying,
                            isFav = isFav,
                            imageLoader = imageLoader,
                            modifier = cardModifier,
                            onClick = { onSelectChannel(ch) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AlAireChannelCard(
    channelNumber: Int,
    channel: ChannelItem,
    nowTitle: String,
    isPlaying: Boolean,
    isFav: Boolean,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "alAireScale")

    Column(
        verticalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .width(210.dp)
            .height(98.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(
                elevation = if (focused) 10.dp else 0.dp,
                shape = RoundedCornerShape(14.dp),
                ambientColor = FocusBorderCyan,
                spotColor = FocusBorderCyan
            )
            .clip(RoundedCornerShape(14.dp))
            .background(
                when {
                    focused -> EpgFocusedBg
                    isPlaying -> Color(0xE61D2330)
                    else -> Color(0xE616181E)
                }
            )
            .border(
                width = if (focused) 2.5.dp else 0.dp,
                color = if (focused) FocusBorderCyan else Color.Transparent,
                shape = RoundedCornerShape(14.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChannelLogoBox(channel.logo, channel.name, imageLoader, 34)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${channelNumber.toString().padStart(3, '0')} • ${channel.cat}",
                    color = if (isPlaying) AccentGold else MaterialTheme.colorScheme.secondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Text(
                    text = channel.name,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (isFav) {
                Text("★", color = AccentGold, fontSize = 12.sp)
            }
        }
        Text(
            text = if (nowTitle.isNotBlank()) "Ahora: $nowTitle" else "${channel.effectiveCountry} • En vivo",
            color = if (nowTitle.isNotBlank()) AccentGold else Color(0xFFB0BEC5),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun UnifiedSearchTvScreen(
    searchQuery: String,
    searchCatalogIndex: SearchCatalogIndex,
    epgByChannel: Map<String, List<EpgProgram>>,
    nowEpochSec: Long,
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
        mutableStateOf(searchCatalogIndex.filter(searchQuery))
    }

    LaunchedEffect(localQuery, searchCatalogIndex) {
        snapshotFlow { localQuery }
            .mapLatest { it.trim() }
            .distinctUntilChanged()
            .debounce(300L)
            .mapLatest { q ->
                withContext(Dispatchers.Default) { searchCatalogIndex.filter(q) }
            }
            .flowOn(Dispatchers.Default)
            .collect { res -> searchResult = res }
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
                for (p in progs.take(2)) add(ch to p)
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
                    .shadow(
                        elevation = if (fieldFocused) 10.dp else 0.dp,
                        shape = RoundedCornerShape(14.dp),
                        ambientColor = FocusBorderCyan,
                        spotColor = FocusBorderCyan
                    )
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (fieldFocused) EpgFocusedBg else EpgInactiveBg)
                    .border(
                        width = if (fieldFocused) 2.5.dp else 0.dp,
                        color = if (fieldFocused) FocusBorderCyan else Color.Transparent,
                        shape = RoundedCornerShape(14.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text("🔍", fontSize = 16.sp)
                Spacer(modifier = Modifier.width(10.dp))
                Box(modifier = Modifier.weight(1f)) {
                    if (localQuery.isEmpty()) {
                        Text(
                            text = "Buscar canales, programación, películas o series...",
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
                        cursorBrush = SolidColor(AccentGold),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { fieldFocused = it.isFocused }
                    )
                }
            }
            TvActionButton(label = "🎤 Dictar", highlighted = true, onClick = onStartVoiceSearch)
            if (searchQuery.isNotBlank()) {
                TvActionButton(label = "Limpiar", highlighted = false, onClick = { onSearchQueryChange("") })
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f).focusRestorer(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            if (matchingEpgPrograms.isNotEmpty()) {
                item(key = "s-epg-hdr") {
                    Text(
                        text = "PROGRAMAS EN GUÍA (${matchingEpgPrograms.size})",
                        color = AccentGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                item(key = "s-epg-row") {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                        modifier = Modifier.focusRestorer()
                    ) {
                        items(matchingEpgPrograms, key = { "${it.first.id}-${it.second.start}-${it.second.title}" }) { (ch, prog) ->
                            var focused by remember { mutableStateOf(false) }
                            val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "epgCardScale")
                            Column(
                                modifier = Modifier
                                    .width(230.dp)
                                    .graphicsLayer { scaleX = scale; scaleY = scale }
                                    .shadow(
                                        elevation = if (focused) 10.dp else 0.dp,
                                        shape = RoundedCornerShape(14.dp),
                                        ambientColor = FocusBorderCyan,
                                        spotColor = FocusBorderCyan
                                    )
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (focused) EpgFocusedBg else EpgInactiveBg)
                                    .border(
                                        width = if (focused) 2.5.dp else 0.dp,
                                        color = if (focused) FocusBorderCyan else Color.Transparent,
                                        shape = RoundedCornerShape(14.dp)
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
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                        modifier = Modifier.focusRestorer()
                    ) {
                        items(matchingChannels, key = { it.id }) { ch ->
                            val (nowProg, _) = EpgRepository.currentAndUpcoming(
                                EpgRepository.resolveChannelEpg(ch, epgByChannel),
                                nowEpochSec
                            )
                            CompactChannelCard(
                                channel = ch,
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
                    text = "PELÍCULAS (${matchingMovies.size})",
                    color = AccentGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            item(key = "s-mov-row") {
                if (matchingMovies.isEmpty()) {
                    Text("Sin películas coincidentes", color = Color(0xFF78909C), fontSize = 12.sp)
                } else {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                        modifier = Modifier.focusRestorer()
                    ) {
                        items(matchingMovies, key = { it.id }) { mov ->
                            val y = if (mov.year > 0) " (${mov.year})" else ""
                            LeanbackPosterCard(
                                title = "${cleanCommercialText(mov.title)}$y",
                                origin = mov.effectiveCountry,
                                sourceBadge = mov.effectiveGenre,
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
                    text = "SERIES (${matchingSeries.size})",
                    color = AccentGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
            item(key = "s-ser-row") {
                if (matchingSeries.isEmpty()) {
                    Text("Sin series coincidentes", color = Color(0xFF78909C), fontSize = 12.sp)
                } else {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                        modifier = Modifier.focusRestorer()
                    ) {
                        items(matchingSeries, key = { it.id }) { ser ->
                            LeanbackPosterCard(
                                title = cleanCommercialText(ser.title),
                                origin = ser.effectiveCountry,
                                sourceBadge = ser.effectiveGenre,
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
private fun CommercialSettingsTvScreen(
    selectedOrigin: String,
    aspectMode: VideoAspectMode,
    sleepTimerMinutes: Int,
    isRefreshing: Boolean,
    channelsCount: Int,
    moviesCount: Int,
    seriesCount: Int,
    favoritesCount: Int,
    spanishDateText: String,
    clockFull: String,
    onSelectOrigin: (String) -> Unit,
    onCycleAspectMode: () -> Unit,
    onCycleSleepTimer: () -> Unit,
    onRefreshCatalog: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .focusRestorer(),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        item(key = "set-header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PanelBg)
                    .padding(18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Ajustes",
                        color = Color.White,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "$spanishDateText  •  $clockFull",
                        color = MaterialTheme.colorScheme.secondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                OriginBadge(origin = "XPluto TV v2.6.3")
            }
        }

        item(key = "set-controls") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SettingsActionTile(
                    title = "Relación de Aspecto",
                    value = aspectMode.label,
                    hint = "Alternar formato de pantalla",
                    modifier = Modifier.weight(1f),
                    onClick = onCycleAspectMode
                )
                SettingsActionTile(
                    title = "Temporizador de Apagado",
                    value = if (sleepTimerMinutes <= 0) "Desactivado" else "${sleepTimerMinutes} minutos",
                    hint = "Programar apagado automático",
                    modifier = Modifier.weight(1f),
                    onClick = onCycleSleepTimer
                )
                SettingsActionTile(
                    title = "Guía y Catálogo",
                    value = if (isRefreshing) "Actualizando..." else "Actualizar ahora",
                    hint = "$channelsCount canales • $moviesCount películas • $seriesCount series",
                    modifier = Modifier.weight(1f),
                    onClick = onRefreshCatalog
                )
            }
        }

        item(key = "set-region") {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PanelBg)
                    .padding(16.dp)
            ) {
                Text(
                    text = "REGIÓN PREFERIDA",
                    color = AccentGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier.focusRestorer()
                ) {
                    items(CatalogConstants.COUNTRY_FILTERS, key = { "set-c-$it" }) { country ->
                        val selected = selectedOrigin == country
                        var focused by remember { mutableStateOf(false) }
                        val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "regChip")
                        Box(
                            modifier = Modifier
                                .graphicsLayer { scaleX = scale; scaleY = scale }
                                .shadow(
                                    elevation = if (focused) 10.dp else 0.dp,
                                    shape = RoundedCornerShape(8.dp),
                                    ambientColor = FocusBorderCyan,
                                    spotColor = FocusBorderCyan
                                )
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (focused) EpgFocusedBg else if (selected) AccentGold else EpgInactiveBg)
                                .border(
                                    width = if (focused) 2.5.dp else 0.dp,
                                    color = if (focused) FocusBorderCyan else Color.Transparent,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .onFocusChanged { focused = it.isFocused }
                                .focusable()
                                .clickable { onSelectOrigin(country) }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = country,
                                color = if (selected) Color.Black else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }

        item(key = "set-summary") {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SummaryInfoTile(title = "Canales en Vivo", value = "$channelsCount", modifier = Modifier.weight(1f))
                SummaryInfoTile(title = "Películas VOD", value = "$moviesCount", modifier = Modifier.weight(1f))
                SummaryInfoTile(title = "Series VOD", value = "$seriesCount", modifier = Modifier.weight(1f))
                SummaryInfoTile(title = "Tus Favoritos", value = "$favoritesCount", modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SettingsActionTile(
    title: String,
    value: String,
    hint: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.05f else 1f, label = "setTileScale")
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(
                elevation = if (focused) 10.dp else 0.dp,
                shape = RoundedCornerShape(14.dp),
                ambientColor = FocusBorderCyan,
                spotColor = FocusBorderCyan
            )
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) EpgFocusedBg else EpgInactiveBg)
            .border(
                width = if (focused) 2.5.dp else 0.dp,
                color = if (focused) FocusBorderCyan else Color.Transparent,
                shape = RoundedCornerShape(14.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Text(title, color = Color(0xFF90A4AE), fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Text(value, color = AccentGold, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
        Text(hint, color = Color(0xFFCFD8DC), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SummaryInfoTile(title: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(PanelBg)
            .padding(14.dp)
    ) {
        Text(title, color = Color(0xFF90A4AE), fontSize = 11.sp, fontWeight = FontWeight.Medium)
        Spacer(modifier = Modifier.height(4.dp))
        Text(value, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
private fun CompactChannelCard(
    channel: ChannelItem,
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
            .shadow(
                elevation = if (focused) 10.dp else 0.dp,
                shape = RoundedCornerShape(14.dp),
                ambientColor = FocusBorderCyan,
                spotColor = FocusBorderCyan
            )
            .clip(RoundedCornerShape(14.dp))
            .background(if (focused) EpgFocusedBg else EpgInactiveBg)
            .border(
                width = if (focused) 2.5.dp else 0.dp,
                color = if (focused) FocusBorderCyan else Color.Transparent,
                shape = RoundedCornerShape(14.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .clickable(onClick = onClick)
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ChannelLogoBox(channel.logo, channel.name, imageLoader, 36)
            OriginBadge(origin = channel.cat)
        }
        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = channel.name,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = if (nowTitle.isNotBlank()) "Ahora: $nowTitle" else "${channel.effectiveCountry}${if (isFav) " • ★" else ""}",
            color = if (nowTitle.isNotBlank() || isFav) AccentGold else Color(0xFF90A4AE),
            fontSize = 10.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LeanbackPosterCard(
    title: String,
    origin: String,
    sourceBadge: String,
    posterUrl: String,
    imageLoader: ImageLoader,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.10f else 1f, label = "posterScale")

    Box(
        modifier = Modifier
            .width(150.dp)
            .height(225.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(
                elevation = if (focused) 10.dp else 0.dp,
                shape = RoundedCornerShape(14.dp),
                ambientColor = FocusBorderCyan,
                spotColor = FocusBorderCyan
            )
            .clip(RoundedCornerShape(14.dp))
            .background(EpgInactiveBg)
            .border(
                width = if (focused) 2.5.dp else 0.dp,
                color = if (focused) FocusBorderCyan else Color.Transparent,
                shape = RoundedCornerShape(14.dp)
            )
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
            .focusable()
            .clickable(onClick = onClick)
    ) {
        AsyncImage(
            model = posterUrl,
            imageLoader = imageLoader,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun LeanbackEmptyState(title: String, subtitle: String) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(14.dp))
            .background(PanelBg)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = title,
                color = AccentGold,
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
            .clip(RoundedCornerShape(10.dp))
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
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1F2D3D))
            .padding(horizontal = 7.dp, vertical = 2.dp)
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
