package com.freedishtv.android

import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.freedishtv.android.domain.model.PlayerStatus
import com.freedishtv.android.ui.components.ChannelGuideSection
import com.freedishtv.android.ui.components.HeaderBar
import com.freedishtv.android.ui.components.PersistentPlayerView
import com.freedishtv.android.ui.components.PlaylistImportSheet
import com.freedishtv.android.ui.components.ShortcutsHelpDialog
import com.freedishtv.android.ui.components.VideoPlayerSection
import com.freedishtv.android.ui.state.FreeDishViewModel
import com.freedishtv.android.ui.theme.FreeDishTheme
import com.freedishtv.android.ui.theme.FreeDishThemeDefaults

class MainActivity : ComponentActivity() {

    private lateinit var viewModel: FreeDishViewModel
    private var inPipModeState by mutableStateOf(false)

    private val pipSupported: Boolean by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        val appContainer = (application as FreeDishApp).container
        viewModel = ViewModelProvider(
            this,
            FreeDishViewModel.factory(appContainer),
        )[FreeDishViewModel::class.java]

        setContent {
            FreeDishTheme {
                FreeDishAppRoot(
                    activity = this,
                    viewModel = viewModel,
                    isInPipMode = inPipModeState,
                    pipSupported = pipSupported,
                    onEnterPip = { enterPipIfPossible() },
                    onSetFullscreenOrientation = { enter ->
                        requestedOrientation = if (enter) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }
                    },
                )
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val pState = viewModel.playerState.value
        val activePlaying = pState.isPlaying || pState.status == PlayerStatus.PLAYING
        if (pipSupported && activePlaying && !isInPictureInPictureMode) {
            enterPipIfPossible()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPipModeState = isInPictureInPictureMode
    }

    private fun enterPipIfPossible() {
        if (!pipSupported || isInPictureInPictureMode) return
        val params = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .build()
        runCatching { enterPictureInPictureMode(params) }
    }
}

@Composable
private fun FreeDishAppRoot(
    activity: ComponentActivity,
    viewModel: FreeDishViewModel,
    isInPipMode: Boolean,
    pipSupported: Boolean,
    onEnterPip: () -> Unit,
    onSetFullscreenOrientation: (Boolean) -> Unit,
) {
    val tokens = FreeDishThemeDefaults.tokens
    val uiState by viewModel.uiState.collectAsState()
    val keepScreenOnFlow = remember(viewModel) {
        viewModel.playerState
            .map { pState ->
                pState.status == PlayerStatus.LOADING ||
                    pState.status == PlayerStatus.READY ||
                    pState.status == PlayerStatus.PLAYING ||
                    pState.status == PlayerStatus.BUFFERING
            }
            .distinctUntilChanged()
    }
    val keepScreenOn by keepScreenOnFlow.collectAsState(initial = false)
    val configuration = LocalConfiguration.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val focusManager = LocalFocusManager.current
    val searchFocusRequester = remember { FocusRequester() }
    var isSearchFocused by remember { mutableStateOf(false) }

    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    var suppressedLandscapeAutoFullscreen by remember { mutableStateOf(false) }

    LaunchedEffect(isLandscape) {
        if (!isLandscape) {
            suppressedLandscapeAutoFullscreen = false
            if (uiState.isFullscreen) {
                viewModel.setFullscreen(false)
            }
        } else if (!suppressedLandscapeAutoFullscreen && !isInPipMode) {
            viewModel.setFullscreen(true)
        }
    }

    val effectiveFullscreen = !isInPipMode &&
        (uiState.isFullscreen || (isLandscape && !suppressedLandscapeAutoFullscreen))

    // Keep screen on during active playback (isolated from 500ms timeline updates)
    LaunchedEffect(keepScreenOn) {
        if (keepScreenOn) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Immersive system bars in fullscreen
    LaunchedEffect(effectiveFullscreen, isInPipMode) {
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (effectiveFullscreen || isInPipMode) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Pause on ON_STOP when not entering PiP or rotating
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                if (!activity.isInPictureInPictureMode && !activity.isChangingConfigurations) {
                    viewModel.pause()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val handleToggleFullscreen: () -> Unit = {
        if (effectiveFullscreen) {
            suppressedLandscapeAutoFullscreen = isLandscape
            viewModel.setFullscreen(false)
            onSetFullscreenOrientation(false)
        } else {
            suppressedLandscapeAutoFullscreen = false
            viewModel.setFullscreen(true)
            onSetFullscreenOrientation(true)
        }
    }

    BackHandler(enabled = effectiveFullscreen) {
        handleToggleFullscreen()
    }

    val rootInsetsModifier = if (effectiveFullscreen || isInPipMode) {
        Modifier
    } else {
        Modifier.windowInsetsPadding(
            WindowInsets.statusBars
                .union(WindowInsets.navigationBars)
                .union(WindowInsets.displayCutout),
        )
    }

    var containerTopLeftInRoot by remember { mutableStateOf(Offset.Zero) }
    var viewportBoundsInRoot by remember { mutableStateOf<Rect?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.bgCanvas)
            .then(rootInsetsModifier)
            .onGloballyPositioned { coords ->
                val nextOrigin = coords.positionInRoot()
                if (containerTopLeftInRoot != nextOrigin) {
                    containerTopLeftInRoot = nextOrigin
                }
            }
            .onPreviewKeyEvent { keyEvent ->
                if (keyEvent.type != KeyEventType.KeyDown ||
                    uiState.importSheetOpen ||
                    uiState.shortcutsDialogOpen ||
                    isSearchFocused
                ) {
                    return@onPreviewKeyEvent false
                }
                when (keyEvent.key) {
                    Key.Spacebar, Key.K -> {
                        viewModel.togglePlayPause()
                        true
                    }
                    Key.M -> {
                        viewModel.toggleMute()
                        true
                    }
                    Key.F -> {
                        handleToggleFullscreen()
                        true
                    }
                    Key.C -> {
                        viewModel.toggleCaptionsShortcut()
                        true
                    }
                    Key.S -> {
                        uiState.activeChannel?.let { viewModel.toggleFavorite(it.id) }
                        true
                    }
                    Key.LeftBracket -> {
                        viewModel.selectPrevChannel()
                        true
                    }
                    Key.RightBracket -> {
                        viewModel.selectNextChannel()
                        true
                    }
                    Key.Slash -> {
                        focusManager.clearFocus(force = false)
                        runCatching { searchFocusRequester.requestFocus() }
                        true
                    }
                    else -> false
                }
            },
    ) {
        // Single persistent PlayerView kept attached across portrait, two-pane, fullscreen, and PiP
        PersistentPlayerView(
            keepScreenOn = keepScreenOn,
            onBindPlayerView = viewModel::bindPlayerView,
            onUnbindPlayerView = viewModel::unbindPlayerView,
            modifier = Modifier.layout { measurable, constraints ->
                if (effectiveFullscreen || isInPipMode) {
                    val placeable = measurable.measure(
                        Constraints.fixed(constraints.maxWidth, constraints.maxHeight),
                    )
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        placeable.placeRelative(0, 0)
                    }
                } else {
                    val bounds = viewportBoundsInRoot
                    val origin = containerTopLeftInRoot
                    if (bounds == null || bounds.width <= 0f || bounds.height <= 0f) {
                        val placeable = measurable.measure(Constraints.fixed(0, 0))
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            placeable.placeRelative(0, 0)
                        }
                    } else {
                        val widthPx = bounds.width.roundToInt().coerceIn(0, constraints.maxWidth)
                        val heightPx = bounds.height.roundToInt().coerceIn(0, constraints.maxHeight)
                        val xPx = (bounds.left - origin.x).roundToInt()
                        val yPx = (bounds.top - origin.y).roundToInt()
                        val placeable = measurable.measure(Constraints.fixed(widthPx, heightPx))
                        layout(constraints.maxWidth, constraints.maxHeight) {
                            placeable.placeRelative(xPx, yPx)
                        }
                    }
                }
            },
        )

        if (effectiveFullscreen || isInPipMode) {
            val playerState by viewModel.playerState.collectAsState()
            VideoPlayerSection(
                channel = uiState.activeChannel,
                isFavorite = uiState.activeChannel?.let { it.id in uiState.favoriteIds } == true,
                prefs = uiState.playerPrefs,
                playerState = playerState,
                healthOverrideError = uiState.healthOverrideError,
                isCheckingHealth = uiState.isCheckingActiveHealth,
                activeHealthSummary = uiState.activeHealthSummary,
                isFullscreen = effectiveFullscreen,
                isInPipMode = isInPipMode,
                pipSupported = pipSupported,
                onBindPlayerView = viewModel::bindPlayerView,
                onUnbindPlayerView = viewModel::unbindPlayerView,
                renderSurfaceInline = false,
                onTogglePlayPause = viewModel::togglePlayPause,
                onToggleMute = viewModel::toggleMute,
                onSetVolume = viewModel::setVolume,
                onSeekToSec = viewModel::seekToSec,
                onSeekByDeltaSec = viewModel::seekByDeltaSec,
                onSeekToLiveEdge = viewModel::seekToLiveEdge,
                onSelectQuality = viewModel::selectQuality,
                onSelectAudioTrack = viewModel::selectAudioTrack,
                onSelectSubtitleTrack = viewModel::selectSubtitleTrack,
                onToggleFullscreen = handleToggleFullscreen,
                onEnterPip = onEnterPip,
                onToggleUsePlaylistHeaders = viewModel::toggleUsePlaylistHeaders,
                onSwitchRoutingAndRetry = {
                    viewModel.toggleUsePlaylistHeaders()
                },
                onRetryStream = viewModel::retryActiveChannel,
                onCheckHealth = viewModel::checkActiveChannelHealth,
                onToggleFavorite = viewModel::toggleFavorite,
                onPrevChannel = viewModel::selectPrevChannel,
                onNextChannel = viewModel::selectNextChannel,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isTwoPane = maxWidth >= 600.dp && maxWidth > maxHeight
                val compactHeader = isTwoPane && maxHeight <= 480.dp
                val portraitMaxStageHeight = if (maxHeight < 740.dp) {
                    (maxHeight * 0.22f).coerceAtLeast(145.dp)
                } else {
                    null
                }
                val playerState by viewModel.playerState.collectAsState()

                Column(modifier = Modifier.fillMaxSize()) {
                    HeaderBar(
                        scope = uiState.filter.scope,
                        onScopeChange = viewModel::setScope,
                        query = uiState.filter.query,
                        onQueryChange = viewModel::setQuery,
                        onPlayFirstMatch = viewModel::playFirstMatch,
                        matchSuggestions = uiState.matchSuggestions,
                        recommendedSuggestions = uiState.recommendedChannels,
                        favoriteIds = uiState.favoriteIds,
                        onSelectChannel = viewModel::selectChannel,
                        onToggleFavorite = viewModel::toggleFavorite,
                        counts = uiState.scopeCounts,
                        onOpenImport = viewModel::openImportSheet,
                        onOpenShortcuts = viewModel::openShortcutsDialog,
                        compact = compactHeader,
                        searchFocusRequester = searchFocusRequester,
                        onSearchFocusChanged = { isSearchFocused = it },
                    )

                    if (isTwoPane) {
                        Row(modifier = Modifier.weight(1f).fillMaxSize()) {
                            VideoPlayerSection(
                                channel = uiState.activeChannel,
                                isFavorite = uiState.activeChannel?.let { it.id in uiState.favoriteIds } == true,
                                prefs = uiState.playerPrefs,
                                playerState = playerState,
                                healthOverrideError = uiState.healthOverrideError,
                                isCheckingHealth = uiState.isCheckingActiveHealth,
                                activeHealthSummary = uiState.activeHealthSummary,
                                isFullscreen = false,
                                isInPipMode = false,
                                pipSupported = pipSupported,
                                fillStageHeight = true,
                                onBindPlayerView = viewModel::bindPlayerView,
                                onUnbindPlayerView = viewModel::unbindPlayerView,
                                renderSurfaceInline = false,
                                onViewportBoundsInRootChanged = { bounds ->
                                    if (viewportBoundsInRoot != bounds) {
                                        viewportBoundsInRoot = bounds
                                    }
                                },
                                onTogglePlayPause = viewModel::togglePlayPause,
                                onToggleMute = viewModel::toggleMute,
                                onSetVolume = viewModel::setVolume,
                                onSeekToSec = viewModel::seekToSec,
                                onSeekByDeltaSec = viewModel::seekByDeltaSec,
                                onSeekToLiveEdge = viewModel::seekToLiveEdge,
                                onSelectQuality = viewModel::selectQuality,
                                onSelectAudioTrack = viewModel::selectAudioTrack,
                                onSelectSubtitleTrack = viewModel::selectSubtitleTrack,
                                onToggleFullscreen = handleToggleFullscreen,
                                onEnterPip = onEnterPip,
                                onToggleUsePlaylistHeaders = viewModel::toggleUsePlaylistHeaders,
                                onSwitchRoutingAndRetry = {
                                    viewModel.toggleUsePlaylistHeaders()
                                },
                                onRetryStream = viewModel::retryActiveChannel,
                                onCheckHealth = viewModel::checkActiveChannelHealth,
                                onToggleFavorite = viewModel::toggleFavorite,
                                onPrevChannel = viewModel::selectPrevChannel,
                                onNextChannel = viewModel::selectNextChannel,
                                modifier = Modifier.weight(1.15f).fillMaxHeight(),
                            )

                            ChannelGuideSection(
                                channels = uiState.filteredChannels,
                                recommendedChannels = uiState.recommendedChannels,
                                activeChannelId = uiState.activeChannel?.id,
                                favoriteIds = uiState.favoriteIds,
                                pinFavorites = uiState.playerPrefs.pinFavorites,
                                streamHealthByUrl = uiState.streamHealthByUrl,
                                filter = uiState.filter,
                                facets = uiState.facets,
                                catalogMeta = uiState.catalogMeta,
                                isLoadingCatalog = uiState.isLoadingCatalog,
                                catalogError = uiState.catalogError,
                                onSelectChannel = viewModel::selectChannel,
                                onToggleFavorite = viewModel::toggleFavorite,
                                onTogglePinFavorites = viewModel::togglePinFavorites,
                                onCategorySelected = viewModel::setCategoryFilter,
                                onCountrySelected = viewModel::setCountryFilter,
                                onLanguageSelected = viewModel::setLanguageFilter,
                                onScopeSelected = viewModel::setScope,
                                onResetFilters = viewModel::resetFilters,
                                onOpenImport = viewModel::openImportSheet,
                                onRetryCatalog = viewModel::retryCatalogLoad,
                                modifier = Modifier.weight(0.85f).fillMaxHeight(),
                            )
                        }
                    } else {
                        VideoPlayerSection(
                            channel = uiState.activeChannel,
                            isFavorite = uiState.activeChannel?.let { it.id in uiState.favoriteIds } == true,
                            prefs = uiState.playerPrefs,
                            playerState = playerState,
                            healthOverrideError = uiState.healthOverrideError,
                            isCheckingHealth = uiState.isCheckingActiveHealth,
                            activeHealthSummary = uiState.activeHealthSummary,
                            isFullscreen = false,
                            isInPipMode = false,
                            pipSupported = pipSupported,
                            maxStageHeight = portraitMaxStageHeight,
                            onBindPlayerView = viewModel::bindPlayerView,
                            onUnbindPlayerView = viewModel::unbindPlayerView,
                            renderSurfaceInline = false,
                            onViewportBoundsInRootChanged = { bounds ->
                                if (viewportBoundsInRoot != bounds) {
                                    viewportBoundsInRoot = bounds
                                }
                            },
                            onTogglePlayPause = viewModel::togglePlayPause,
                            onToggleMute = viewModel::toggleMute,
                            onSetVolume = viewModel::setVolume,
                            onSeekToSec = viewModel::seekToSec,
                            onSeekByDeltaSec = viewModel::seekByDeltaSec,
                            onSeekToLiveEdge = viewModel::seekToLiveEdge,
                            onSelectQuality = viewModel::selectQuality,
                            onSelectAudioTrack = viewModel::selectAudioTrack,
                            onSelectSubtitleTrack = viewModel::selectSubtitleTrack,
                            onToggleFullscreen = handleToggleFullscreen,
                            onEnterPip = onEnterPip,
                            onToggleUsePlaylistHeaders = viewModel::toggleUsePlaylistHeaders,
                            onSwitchRoutingAndRetry = {
                                viewModel.toggleUsePlaylistHeaders()
                            },
                            onRetryStream = viewModel::retryActiveChannel,
                            onCheckHealth = viewModel::checkActiveChannelHealth,
                            onToggleFavorite = viewModel::toggleFavorite,
                            onPrevChannel = viewModel::selectPrevChannel,
                            onNextChannel = viewModel::selectNextChannel,
                        )

                        ChannelGuideSection(
                            channels = uiState.filteredChannels,
                            recommendedChannels = uiState.recommendedChannels,
                            activeChannelId = uiState.activeChannel?.id,
                            favoriteIds = uiState.favoriteIds,
                            pinFavorites = uiState.playerPrefs.pinFavorites,
                            streamHealthByUrl = uiState.streamHealthByUrl,
                            filter = uiState.filter,
                            facets = uiState.facets,
                            catalogMeta = uiState.catalogMeta,
                            isLoadingCatalog = uiState.isLoadingCatalog,
                            catalogError = uiState.catalogError,
                            onSelectChannel = viewModel::selectChannel,
                            onToggleFavorite = viewModel::toggleFavorite,
                            onTogglePinFavorites = viewModel::togglePinFavorites,
                            onCategorySelected = viewModel::setCategoryFilter,
                            onCountrySelected = viewModel::setCountryFilter,
                            onLanguageSelected = viewModel::setLanguageFilter,
                            onScopeSelected = viewModel::setScope,
                            onResetFilters = viewModel::resetFilters,
                            onOpenImport = viewModel::openImportSheet,
                            onRetryCatalog = viewModel::retryCatalogLoad,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // Quiet editorial status toast
        AnimatedVisibility(
            visible = !effectiveFullscreen && !isInPipMode && !uiState.statusMessage.isNullOrBlank(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(tokens.radiusMd))
                    .background(tokens.bgSurfaceElevated)
                    .border(1.dp, tokens.borderSubtle, RoundedCornerShape(tokens.radiusMd))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(
                    text = uiState.statusMessage.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textPrimary,
                )
            }
        }

        PlaylistImportSheet(
            open = uiState.importSheetOpen,
            playlists = uiState.importedPlaylists,
            isSubmitting = uiState.isSubmittingPlaylist,
            refreshingPlaylistId = uiState.refreshingPlaylistId,
            actionError = uiState.playlistActionError,
            onClearError = viewModel::clearPlaylistActionError,
            onSetError = viewModel::setPlaylistActionError,
            onImportUrl = viewModel::importPlaylistFromUrl,
            onImportTextOrFile = viewModel::importPlaylistFromTextOrFile,
            onUpdatePlaylist = viewModel::updateImportedPlaylist,
            onRefreshPlaylist = viewModel::refreshUrlPlaylist,
            onRemovePlaylist = viewModel::removeImportedPlaylist,
            onDismiss = viewModel::closeImportSheet,
        )

        ShortcutsHelpDialog(
            open = uiState.shortcutsDialogOpen,
            onDismiss = viewModel::closeShortcutsDialog,
        )
    }
}
