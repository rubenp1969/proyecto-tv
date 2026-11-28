package ve.cleanroom.xplutotv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import coil.ImageLoader
import coil.compose.AsyncImage
import java.util.Locale

@Composable
fun MobileScreen(
    exoPlayer: ExoPlayer,
    playerController: ManagedPlayerController? = null,
    searchCatalogIndex: SearchCatalogIndex = SearchCatalogIndex(),
    playbackState: PlaybackUiState,
    telemetry: PlayerTelemetry,
    hudBandwidthEnabled: Boolean,
    epgByChannel: Map<String, List<EpgProgram>>,
    resolutionCache: Map<String, String>,
    isLoading: Boolean,
    isRefreshing: Boolean,
    channels: List<ChannelItem>,
    movies: List<MovieItem>,
    seriesList: List<SeriesIndexItem>,
    activeSeriesDetail: SeriesDetailResponse?,
    selectedTab: MainTab,
    selectedOrigin: String,
    selectedCategory: String,
    searchQuery: String,
    favoriteChannelIds: Set<String>,
    favoriteMovieIds: Set<String>,
    favoriteSeriesIds: Set<String>,
    recentChannelIds: List<String>,
    activeStreamUrl: String?,
    activeStreamTitle: String,
    activeChannel: ChannelItem?,
    isLiveStream: Boolean,
    isFullscreen: Boolean,
    isResolvingStream: Boolean = false,
    statusNotice: String? = null,
    customErrorMessage: String? = null,
    imageLoader: ImageLoader,
    onSelectTab: (MainTab) -> Unit,
    onSelectOrigin: (String) -> Unit,
    onSelectCategory: (String) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onStartVoiceSearch: () -> Unit,
    onToggleChannelFavorite: (String) -> Unit,
    onToggleMovieFavorite: (String) -> Unit,
    onToggleSeriesFavorite: (String) -> Unit,
    onRefreshCatalog: () -> Unit,
    onTuneChannel: (ChannelItem) -> Unit,
    onPlayVod: (id: String, url: String, title: String, category: String, origin: String, source: String, nativeRes: String, poster: String?) -> Unit,
    onSelectSeries: (SeriesIndexItem) -> Unit,
    onCloseSeriesDetail: () -> Unit,
    onSetFullscreen: (Boolean) -> Unit
) {
    val q = searchQuery.trim().lowercase()
    val clockShort = rememberFormattedClock("HH:mm")
    val nowSec = System.currentTimeMillis() / 1000L

    val originFilteredChannels = remember(channels, selectedOrigin, q) {
        channels.filter { ch ->
            (selectedOrigin == "TODOS" || ch.effectiveCountry == selectedOrigin) &&
                (q.isBlank() || "${ch.name} ${ch.cat} ${ch.effectiveCountry} ${ch.effectiveSource}".lowercase().contains(q))
        }
    }
    val categories = remember(originFilteredChannels) {
        listOf("Todas", "★ Favoritos") + originFilteredChannels.map { it.cat }.distinct()
    }
    val visibleChannels = remember(originFilteredChannels, selectedCategory, favoriteChannelIds) {
        when (selectedCategory) {
            "Todas" -> originFilteredChannels
            "★ Favoritos" -> originFilteredChannels.filter { it.id in favoriteChannelIds }
            else -> originFilteredChannels.filter { it.cat == selectedCategory }
        }
    }
    val filteredMovies = remember(movies, selectedOrigin, q) {
        movies.filter { m ->
            (selectedOrigin == "TODOS" || m.effectiveCountry == selectedOrigin) &&
                (q.isBlank() || "${m.title} ${m.effectiveGenre} ${m.effectiveCountry}".lowercase().contains(q))
        }
    }
    val filteredSeries = remember(seriesList, selectedOrigin, q) {
        seriesList.filter { s ->
            (selectedOrigin == "TODOS" || s.effectiveCountry == selectedOrigin) &&
                (q.isBlank() || "${s.title} ${s.effectiveGenre} ${s.effectiveCountry}".lowercase().contains(q))
        }
    }

    BackHandler(enabled = isFullscreen) {
        onSetFullscreen(false)
    }

    if (isFullscreen) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            Media3PlayerSurface(
                exoPlayer = exoPlayer,
                playbackState = playbackState,
                streamTitle = activeStreamTitle,
                streamMeta = activeChannel?.effectiveCountry.orEmpty(),
                isLive = isLiveStream,
                useNativeController = true,
                hudBandwidthEnabled = hudBandwidthEnabled,
                telemetry = telemetry,
                isAbrSource = activeChannel?.abr ?: false,
                clockText = clockShort,
                isFullscreen = true,
                isResolvingStream = isResolvingStream,
                statusNotice = statusNotice,
                customErrorMessage = customErrorMessage,
                playerController = playerController,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.7f))
                    .clickable { onSetFullscreen(false) }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("Salir", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .navigationBarsPadding()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
        ) {
            Media3PlayerSurface(
                exoPlayer = exoPlayer,
                playbackState = playbackState,
                streamTitle = activeStreamTitle,
                streamMeta = activeChannel?.effectiveCountry.orEmpty(),
                isLive = isLiveStream,
                useNativeController = true,
                hudBandwidthEnabled = hudBandwidthEnabled,
                telemetry = telemetry,
                isAbrSource = activeChannel?.abr ?: false,
                clockText = clockShort,
                isFullscreen = false,
                isResolvingStream = isResolvingStream,
                statusNotice = statusNotice,
                customErrorMessage = customErrorMessage,
                playerController = playerController,
                modifier = Modifier.fillMaxSize()
            )
            if (!activeStreamUrl.isNullOrBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .clickable { onSetFullscreen(true) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("Ampliar", color = MaterialTheme.colorScheme.primary, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (!isLiveStream && !activeStreamUrl.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF131A29))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF1E283D))
                        .clickable {
                            val target = (exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L)
                            exoPlayer.seekTo(target)
                        }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text("⏪ -10s", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.primary)
                        .clickable {
                            if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                        }
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(if (exoPlayer.isPlaying) "⏸ Pausa" else "▶ Play", color = Color.Black, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF1E283D))
                        .clickable {
                            val target = (exoPlayer.currentPosition + 10_000L).coerceAtMost(exoPlayer.duration)
                            exoPlayer.seekTo(target)
                        }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text("⏩ +10s", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (telemetry.playbackSpeed != 1.0f) MaterialTheme.colorScheme.secondary else Color(0xFF1E283D))
                        .clickable {
                            val speeds = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                            val nextIdx = (speeds.indexOf(telemetry.playbackSpeed) + 1) % speeds.size
                            playerController?.setPlaybackSpeed(speeds[nextIdx])
                        }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(
                        String.format(Locale.US, "%.1fx", telemetry.playbackSpeed),
                        color = if (telemetry.playbackSpeed != 1.0f) Color.Black else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (telemetry.engineMode == PlayerEngineMode.ENGINE_2_COMPAT) MaterialTheme.colorScheme.secondary else Color(0xFF1E283D))
                        .clickable {
                            val nextMode = if (telemetry.engineMode == PlayerEngineMode.ENGINE_1_HW) PlayerEngineMode.ENGINE_2_COMPAT else PlayerEngineMode.ENGINE_1_HW
                            playerController?.switchEngine(nextMode)
                        }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(telemetry.engineMode.badge, color = if (telemetry.engineMode == PlayerEngineMode.ENGINE_2_COMPAT) Color.Black else Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (telemetry.isTranslateCcActive) Color(0xFF00E676) else Color(0xFF1E283D))
                        .clickable {
                            playerController?.setTranslateCcEnabled(!telemetry.isTranslateCcActive)
                        }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(if (telemetry.isTranslateCcActive) "CC (ES)" else "CC", color = if (telemetry.isTranslateCcActive) Color.Black else Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF1D2332))
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    if (searchQuery.isEmpty()) {
                        Text("Buscar canal, película o serie...", color = Color(0xFF78909C), fontSize = 12.sp)
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF252A38))
                        .clickable(onClick = onStartVoiceSearch)
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text("🎤", fontSize = 13.sp)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF252A38))
                        .clickable(enabled = !isRefreshing, onClick = onRefreshCatalog)
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = if (isRefreshing) "..." else "↻",
                        color = MaterialTheme.colorScheme.secondary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(MainTab.entries.filter { it != MainTab.REFRESH }, key = { it.name }) { tab ->
                    val selected = selectedTab == tab
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) MaterialTheme.colorScheme.primary else Color(0xFF252A38))
                            .clickable { onSelectTab(tab) }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = "${tab.icon} ${tab.title}",
                            color = if (selected) Color.Black else Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(CatalogConstants.COUNTRY_FILTERS, key = { it }) { origin ->
                    val active = selectedOrigin == origin
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(if (active) MaterialTheme.colorScheme.secondary else Color(0xFF1E222D))
                            .clickable { onSelectOrigin(origin) }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = origin,
                            color = if (active) Color.Black else Color.LightGray,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            if (selectedTab == MainTab.LIVE && categories.size > 1) {
                Spacer(modifier = Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(categories, key = { it }) { cat ->
                        val active = selectedCategory == cat
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (active) Color(0xFF2C2410) else Color(0xFF1A1E28))
                                .border(
                                    width = if (active) 1.dp else 0.dp,
                                    color = if (active) MaterialTheme.colorScheme.primary else Color.Transparent,
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .clickable { onSelectCategory(cat) }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = cat,
                                color = if (active) MaterialTheme.colorScheme.primary else Color(0xFFB0BEC5),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            if (isLoading && channels.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            } else {
                when (selectedTab) {
                    MainTab.LIVE, MainTab.SEARCH, MainTab.STATUS -> {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(visibleChannels, key = { it.id }) { channel ->
                                val isPlaying = activeChannel?.id == channel.id
                                val isFav = channel.id in favoriteChannelIds
                                val res = resolutionCache[channel.id] ?: channel.res
                                val (nowProg, _) = EpgRepository.currentAndUpcoming(
                                    EpgRepository.resolveChannelEpg(channel, epgByChannel),
                                    nowSec
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surface)
                                        .border(
                                            width = if (isPlaying) 1.5.dp else 0.dp,
                                            color = if (isPlaying) MaterialTheme.colorScheme.primary else Color.Transparent,
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                        .clickable { onTuneChannel(channel) }
                                        .padding(10.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        ChannelLogoBox(
                                            logoUrl = channel.logo,
                                            channelName = channel.name,
                                            imageLoader = imageLoader,
                                            sizeDp = 34
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column {
                                            Text(
                                                text = "${channel.name} ($res)",
                                                color = Color.White,
                                                fontWeight = FontWeight.Medium,
                                                fontSize = 14.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = if (nowProg != null) "Ahora: ${nowProg.title}" else "${channel.cat} • ${channel.effectiveSource}",
                                                color = if (nowProg != null) MaterialTheme.colorScheme.primary else Color(0xFF90A4AE),
                                                fontSize = 11.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                    if (channel.backup_urls.isNotEmpty()) {
                                        BackupCountBadge(count = channel.backup_urls.size)
                                        Spacer(modifier = Modifier.width(6.dp))
                                    }
                                    Text(
                                        text = if (isFav) "★" else "☆",
                                        color = MaterialTheme.colorScheme.primary,
                                        fontSize = 16.sp,
                                        modifier = Modifier
                                            .clickable { onToggleChannelFavorite(channel.id) }
                                            .padding(horizontal = 8.dp)
                                    )
                                    OriginBadge(origin = channel.effectiveCountry)
                                }
                            }
                        }
                    }

                    MainTab.MOVIES -> {
                        if (filteredMovies.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Sin películas VOD disponibles", color = Color(0xFF90A4AE))
                            }
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 115.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(filteredMovies, key = { it.id }) { movie ->
                                    val yTag = if (movie.year > 0) " (${movie.year})" else ""
                                    MobileVodCard(
                                        title = "${movie.title}$yTag",
                                        origin = movie.effectiveCountry,
                                        posterUrl = movie.poster,
                                        isFav = movie.id in favoriteMovieIds,
                                        imageLoader = imageLoader,
                                        onToggleFav = { onToggleMovieFavorite(movie.id) },
                                        onClick = {
                                            onPlayVod(movie.id, movie.effectiveUrl, movie.title, movie.effectiveGenre, movie.effectiveCountry, movie.source, movie.res, movie.poster)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    MainTab.SERIES -> {
                        if (activeSeriesDetail != null) {
                            Column(modifier = Modifier.fillMaxSize()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Button(onClick = onCloseSeriesDetail) { Text("Volver") }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(activeSeriesDetail.title, color = Color.White, fontWeight = FontWeight.Bold)
                                }
                                if (activeSeriesDetail.synopsis.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = activeSeriesDetail.synopsis,
                                        color = Color(0xFFB0BEC5),
                                        fontSize = 12.sp,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    activeSeriesDetail.seasons.forEach { season ->
                                        item(key = "mob-s-${season.season}") {
                                            Text(
                                                text = "Temporada ${season.season}",
                                                color = MaterialTheme.colorScheme.primary,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                        items(season.episodes, key = { it.id }) { ep ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(MaterialTheme.colorScheme.surface)
                                                    .clickable {
                                                        onPlayVod(
                                                            ep.id,
                                                            ep.effectiveUrl,
                                                            "${activeSeriesDetail.title} - T${season.season}:E${ep.num}",
                                                            "Series y Novelas",
                                                            activeSeriesDetail.origin,
                                                            "VOD Series",
                                                            "Auto",
                                                            activeSeriesDetail.poster
                                                        )
                                                    }
                                                    .padding(10.dp)
                                            ) {
                                                Text("E${ep.num} - ${ep.title}", color = Color.White)
                                            }
                                        }
                                    }
                                }
                            }
                        } else if (filteredSeries.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Sin series VOD disponibles", color = Color(0xFF90A4AE))
                            }
                        } else {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = 115.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(filteredSeries, key = { it.id }) { series ->
                                    MobileVodCard(
                                        title = series.title,
                                        origin = series.effectiveCountry,
                                        posterUrl = series.poster,
                                        isFav = series.id in favoriteSeriesIds,
                                        imageLoader = imageLoader,
                                        onToggleFav = { onToggleSeriesFavorite(series.id) },
                                        onClick = { onSelectSeries(series) }
                                    )
                                }
                            }
                        }
                    }

                    MainTab.FAVORITES -> {
                        val favChannels = channels.filter { it.id in favoriteChannelIds }
                        if (favChannels.isEmpty()) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Sin favoritos guardados aún", color = Color(0xFF90A4AE))
                            }
                        } else {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(favChannels, key = { it.id }) { ch ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(MaterialTheme.colorScheme.surface)
                                            .clickable { onTuneChannel(ch) }
                                            .padding(10.dp)
                                    ) {
                                        ChannelLogoBox(ch.logo, ch.name, imageLoader, 34)
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text("${ch.name} (${resolutionCache[ch.id] ?: ch.res})", color = Color.White, modifier = Modifier.weight(1f))
                                        OriginBadge(origin = ch.effectiveCountry)
                                    }
                                }
                            }
                        }
                    }

                    MainTab.RECENTS -> {
                        val byId = channels.associateBy { it.id }
                        val recs = recentChannelIds.mapNotNull { byId[it] }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(recs, key = { "mrec-${it.id}" }) { ch ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surface)
                                        .clickable { onTuneChannel(ch) }
                                        .padding(10.dp)
                                ) {
                                    ChannelLogoBox(ch.logo, ch.name, imageLoader, 34)
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text("${ch.name} (${resolutionCache[ch.id] ?: ch.res})", color = Color.White, modifier = Modifier.weight(1f))
                                    OriginBadge(origin = ch.effectiveCountry)
                                }
                            }
                        }
                    }

                    MainTab.REFRESH -> Unit
                }
            }
        }
    }
}

@Composable
private fun MobileVodCard(
    title: String,
    origin: String,
    posterUrl: String,
    isFav: Boolean,
    imageLoader: ImageLoader,
    onToggleFav: () -> Unit,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(6.dp))
        ) {
            AsyncImage(
                model = posterUrl,
                imageLoader = imageLoader,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                OriginBadge(origin = origin)
            }
            Text(
                text = if (isFav) "★" else "☆",
                color = MaterialTheme.colorScheme.primary,
                fontSize = 15.sp,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .clickable(onClick = onToggleFav)
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = title,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
