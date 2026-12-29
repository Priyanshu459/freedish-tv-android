package com.freedishtv.android.ui.components

import android.graphics.Color as AndroidColor
import android.view.ViewGroup
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.ClosedCaption
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.PictureInPictureAlt
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.PlayerErrorState
import com.freedishtv.android.domain.model.PlayerPrefs
import com.freedishtv.android.domain.model.PlayerStatus
import com.freedishtv.android.domain.model.PlayerUiState
import com.freedishtv.android.ui.theme.FreeDishThemeDefaults
import kotlinx.coroutines.delay

internal fun formatTimecodeSec(seconds: Long): String {
    if (seconds < 0L) return "00:00"
    val hrs = seconds / 3600L
    val mins = (seconds % 3600L) / 60L
    val secs = seconds % 60L
    return if (hrs > 0L) {
        "%d:%02d:%02d".format(hrs, mins, secs)
    } else {
        "%02d:%02d".format(mins, secs)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun PersistentPlayerView(
    keepScreenOn: Boolean,
    onBindPlayerView: (PlayerView?) -> Unit,
    onUnbindPlayerView: (PlayerView) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnBind by rememberUpdatedState(onBindPlayerView)
    val currentOnUnbind by rememberUpdatedState(onUnbindPlayerView)
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShutterBackgroundColor(AndroidColor.BLACK)
                this.keepScreenOn = keepScreenOn
                currentOnBind(this)
            }
        },
        update = { view ->
            if (view.keepScreenOn != keepScreenOn) {
                view.keepScreenOn = keepScreenOn
            }
        },
        onRelease = { view ->
            currentOnUnbind(view)
        },
        modifier = modifier.background(Color.Black),
    )
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun VideoPlayerSection(
    channel: Channel?,
    isFavorite: Boolean,
    prefs: PlayerPrefs,
    playerState: PlayerUiState,
    healthOverrideError: PlayerErrorState?,
    isCheckingHealth: Boolean,
    activeHealthSummary: String? = null,
    isFullscreen: Boolean,
    isInPipMode: Boolean,
    pipSupported: Boolean,
    onBindPlayerView: (PlayerView?) -> Unit,
    onUnbindPlayerView: (PlayerView) -> Unit = {},
    renderSurfaceInline: Boolean = true,
    onViewportBoundsInRootChanged: ((Rect) -> Unit)? = null,
    onTogglePlayPause: () -> Unit,
    onToggleMute: () -> Unit,
    onSetVolume: (Float) -> Unit,
    onSeekToSec: (Long) -> Unit,
    onSeekByDeltaSec: (Long) -> Unit,
    onSeekToLiveEdge: () -> Unit,
    onSelectQuality: (Int) -> Unit,
    onSelectAudioTrack: (Int) -> Unit,
    onSelectSubtitleTrack: (Int) -> Unit,
    onToggleFullscreen: () -> Unit,
    onEnterPip: () -> Unit,
    onToggleUsePlaylistHeaders: () -> Unit,
    onSwitchRoutingAndRetry: () -> Unit,
    onRetryStream: () -> Unit,
    onCheckHealth: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onPrevChannel: () -> Unit,
    onNextChannel: () -> Unit,
    modifier: Modifier = Modifier,
    maxStageHeight: Dp? = null,
    fillStageHeight: Boolean = false,
) {
    val tokens = FreeDishThemeDefaults.tokens
    val activeError = healthOverrideError ?: playerState.error
    val keepScreenOn = playerState.status == PlayerStatus.LOADING ||
        playerState.status == PlayerStatus.READY ||
        playerState.status == PlayerStatus.PLAYING ||
        playerState.status == PlayerStatus.BUFFERING

    var fullscreenControlsVisible by remember { mutableStateOf(true) }
    var seekFeedbackLabel by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(isFullscreen) {
        if (isFullscreen) {
            fullscreenControlsVisible = true
        }
    }

    LaunchedEffect(isFullscreen, fullscreenControlsVisible, playerState.isPlaying) {
        if (isFullscreen && fullscreenControlsVisible && playerState.isPlaying) {
            delay(4_000L)
            fullscreenControlsVisible = false
        }
    }

    LaunchedEffect(seekFeedbackLabel) {
        if (seekFeedbackLabel != null) {
            delay(900L)
            seekFeedbackLabel = null
        }
    }

    val resolutionReadout = remember(playerState.selectedQualityIndex, playerState.activeHeight, playerState.qualityOptions) {
        if (playerState.selectedQualityIndex == -1) {
            if (playerState.activeHeight > 0) "Auto · ${playerState.activeHeight}p" else "Auto"
        } else {
            if (playerState.activeHeight > 0) {
                "${playerState.activeHeight}p"
            } else {
                playerState.qualityOptions.firstOrNull { it.index == playerState.selectedQualityIndex }?.label ?: "Manual"
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                when {
                    !renderSurfaceInline -> Color.Transparent
                    isFullscreen || isInPipMode -> Color.Black
                    else -> tokens.bgSurface
                },
            ),
    ) {
        // 1. Video Viewport Stage
        val viewportModifier = when {
            isFullscreen || isInPipMode -> Modifier.fillMaxSize()
            fillStageHeight -> Modifier
                .fillMaxWidth()
                .weight(1f)
            maxStageHeight != null -> Modifier
                .fillMaxWidth()
                .height(maxStageHeight)
            else -> Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
        }

        val currentIsFullscreen by rememberUpdatedState(isFullscreen)
        val currentIsSeekableVod by rememberUpdatedState(playerState.isSeekableVod)
        val currentPlayerStatus by rememberUpdatedState(playerState.status)
        val currentChannel by rememberUpdatedState(channel)
        val currentOnTogglePlayPause by rememberUpdatedState(onTogglePlayPause)
        val currentOnSeekByDeltaSec by rememberUpdatedState(onSeekByDeltaSec)

        val currentOnViewportBoundsChanged by rememberUpdatedState(onViewportBoundsInRootChanged)

        Box(
            modifier = viewportModifier
                .background(if (renderSurfaceInline) Color.Black else Color.Transparent)
                .then(
                    if (!renderSurfaceInline && onViewportBoundsInRootChanged != null) {
                        Modifier.onGloballyPositioned { coords ->
                            val pos = coords.positionInRoot()
                            val sz = coords.size
                            if (sz.width > 0 && sz.height > 0) {
                                currentOnViewportBoundsChanged?.invoke(
                                    Rect(
                                        offset = Offset(pos.x, pos.y),
                                        size = Size(sz.width.toFloat(), sz.height.toFloat()),
                                    ),
                                )
                            }
                        }
                    } else {
                        Modifier
                    },
                )
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            if (currentIsFullscreen) {
                                fullscreenControlsVisible = !fullscreenControlsVisible
                            } else if (currentChannel != null && currentPlayerStatus != PlayerStatus.ERROR) {
                                currentOnTogglePlayPause()
                            }
                        },
                        onDoubleTap = { offset ->
                            if (currentIsSeekableVod && size.width > 0) {
                                val fraction = offset.x / size.width.toFloat()
                                if (fraction < 0.4f) {
                                    currentOnSeekByDeltaSec(-10L)
                                    seekFeedbackLabel = "-10s"
                                } else if (fraction > 0.6f) {
                                    currentOnSeekByDeltaSec(10L)
                                    seekFeedbackLabel = "+10s"
                                }
                            }
                        },
                    )
                },
        ) {
            if (renderSurfaceInline) {
                PersistentPlayerView(
                    keepScreenOn = keepScreenOn,
                    onBindPlayerView = onBindPlayerView,
                    onUnbindPlayerView = onUnbindPlayerView,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            // Delayed Loading / Buffering Pill
            if (!isInPipMode && channel != null && playerState.showLoadingSpinner &&
                (playerState.status == PlayerStatus.LOADING || playerState.status == PlayerStatus.BUFFERING)
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(999.dp))
                        .background(tokens.bgOverlay)
                        .border(1.dp, tokens.borderSubtle, RoundedCornerShape(999.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        color = tokens.accentPrimary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = if (playerState.status == PlayerStatus.LOADING) "Loading…" else "Buffering…",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textPrimary,
                    )
                }
            }

            // Double-Tap Seek Feedback Badge
            if (!isInPipMode && seekFeedbackLabel != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(999.dp))
                        .background(tokens.bgOverlay)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = seekFeedbackLabel.orEmpty(),
                        style = tokens.monoStyle.copy(fontSize = 14.sp),
                        color = tokens.textPrimary,
                    )
                }
            }

            // Idle Empty State
            if (!isInPipMode && channel == null) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tv,
                        contentDescription = null,
                        tint = tokens.textSecondary,
                        modifier = Modifier.size(30.dp),
                    )
                    Text(
                        text = "Select a channel to watch",
                        style = MaterialTheme.typography.titleMedium,
                        color = tokens.textPrimary,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "Pick an Indian Free Dish or international channel from the guide below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            // Error & Recovery Overlay
            if (!isInPipMode && channel != null && playerState.status == PlayerStatus.ERROR && activeError != null) {
                PlayerErrorOverlay(
                    channel = channel,
                    error = activeError,
                    effectiveUsePlaylistHeaders = playerState.effectiveUsePlaylistHeaders,
                    onRetry = onRetryStream,
                    onSwitchRouting = onSwitchRoutingAndRetry,
                    onNextChannel = onNextChannel,
                    modifier = Modifier
                        .fillMaxSize()
                        .background(tokens.bgOverlay)
                        .let { base ->
                            if (isFullscreen) {
                                base.windowInsetsPadding(WindowInsets.displayCutout)
                            } else {
                                base
                            }
                        },
                )
            }

            // Fullscreen Auto-Hiding Overlay Controls
            if (isFullscreen && !isInPipMode && playerState.status != PlayerStatus.ERROR) {
                androidx.compose.animation.AnimatedVisibility(
                    visible = fullscreenControlsVisible,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // Top bar inside fullscreen
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent),
                                    ),
                                )
                                .windowInsetsPadding(
                                    WindowInsets.displayCutout.only(
                                        WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
                                    ),
                                )
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = channel?.name ?: "FreeDish TV",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = tokens.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (channel != null) {
                                    Text(
                                        text = listOfNotNull(
                                            channel.country.takeIf { it.isNotEmpty() },
                                            channel.language.takeIf { it.isNotEmpty() },
                                            resolutionReadout,
                                        ).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = tokens.textSecondary,
                                        maxLines = 1,
                                    )
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                IconButton(
                                    onClick = onPrevChannel,
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ChevronLeft,
                                        contentDescription = "Previous channel",
                                        tint = tokens.textPrimary,
                                    )
                                }
                                IconButton(
                                    onClick = onNextChannel,
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ChevronRight,
                                        contentDescription = "Next channel",
                                        tint = tokens.textPrimary,
                                    )
                                }
                                IconButton(
                                    onClick = onToggleFullscreen,
                                    modifier = Modifier.size(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.FullscreenExit,
                                        contentDescription = "Exit fullscreen",
                                        tint = tokens.textPrimary,
                                    )
                                }
                            }
                        }

                        // Bottom control deck inside fullscreen
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f)),
                                    ),
                                )
                                .windowInsetsPadding(
                                    WindowInsets.displayCutout.only(
                                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                                    ),
                                )
                                .padding(bottom = 8.dp),
                        ) {
                            PlayerControlDeck(
                                channel = channel,
                                prefs = prefs,
                                playerState = playerState,
                                isFullscreen = true,
                                pipSupported = pipSupported,
                                onTogglePlayPause = onTogglePlayPause,
                                onToggleMute = onToggleMute,
                                onSetVolume = onSetVolume,
                                onSeekToSec = onSeekToSec,
                                onSeekToLiveEdge = onSeekToLiveEdge,
                                onSelectQuality = onSelectQuality,
                                onSelectAudioTrack = onSelectAudioTrack,
                                onSelectSubtitleTrack = onSelectSubtitleTrack,
                                onToggleFullscreen = onToggleFullscreen,
                                onEnterPip = onEnterPip,
                            )
                        }
                    }
                }
            }
        }

        // Portrait Calm Control Deck + Now Playing Bar (hidden in Fullscreen and PiP)
        if (!isFullscreen && !isInPipMode) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(tokens.bgSurface),
            ) {
                PlayerControlDeck(
                    channel = channel,
                    prefs = prefs,
                    playerState = playerState,
                    isFullscreen = false,
                    pipSupported = pipSupported,
                    onTogglePlayPause = onTogglePlayPause,
                    onToggleMute = onToggleMute,
                    onSetVolume = onSetVolume,
                    onSeekToSec = onSeekToSec,
                    onSeekToLiveEdge = onSeekToLiveEdge,
                    onSelectQuality = onSelectQuality,
                    onSelectAudioTrack = onSelectAudioTrack,
                    onSelectSubtitleTrack = onSelectSubtitleTrack,
                    onToggleFullscreen = onToggleFullscreen,
                    onEnterPip = onEnterPip,
                )

                HorizontalDivider(thickness = 1.dp, color = tokens.borderHairline)

                NowPlayingIdentityBar(
                    channel = channel,
                    isFavorite = isFavorite,
                    resolutionReadout = resolutionReadout,
                    audioHint = playerState.audioHint,
                    usePlaylistHeaders = if (channel != null && playerState.status != PlayerStatus.IDLE) {
                        playerState.effectiveUsePlaylistHeaders
                    } else {
                        prefs.usePlaylistHeaders
                    },
                    isCheckingHealth = isCheckingHealth,
                    activeHealthSummary = activeHealthSummary,
                    onToggleUsePlaylistHeaders = onToggleUsePlaylistHeaders,
                    onCheckHealth = onCheckHealth,
                    onToggleFavorite = onToggleFavorite,
                    onPrevChannel = onPrevChannel,
                    onNextChannel = onNextChannel,
                )

                HorizontalDivider(thickness = 1.dp, color = tokens.borderHairline)
            }
        }
    }
}

@Composable
private fun PlayerControlDeck(
    channel: Channel?,
    prefs: PlayerPrefs,
    playerState: PlayerUiState,
    isFullscreen: Boolean,
    pipSupported: Boolean,
    onTogglePlayPause: () -> Unit,
    onToggleMute: () -> Unit,
    onSetVolume: (Float) -> Unit,
    onSeekToSec: (Long) -> Unit,
    onSeekToLiveEdge: () -> Unit,
    onSelectQuality: (Int) -> Unit,
    onSelectAudioTrack: (Int) -> Unit,
    onSelectSubtitleTrack: (Int) -> Unit,
    onToggleFullscreen: () -> Unit,
    onEnterPip: () -> Unit,
) {
    val tokens = FreeDishThemeDefaults.tokens
    var qualityMenuOpen by remember { mutableStateOf(false) }
    var subtitleMenuOpen by remember { mutableStateOf(false) }
    var audioMenuOpen by remember { mutableStateOf(false) }
    var volumeMenuOpen by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isFullscreen) Color.Transparent else tokens.bgSurfaceInset)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        // VOD-only slim timeline slider (strictly hidden on live streams)
        if (playerState.isSeekableVod && playerState.durationSec > 0L) {
            var isScrubbing by remember { mutableStateOf(false) }
            var scrubValue by remember { mutableFloatStateOf(playerState.currentPositionSec.toFloat()) }
            val displaySec = if (isScrubbing) scrubValue.toLong() else playerState.currentPositionSec

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Slider(
                    value = displaySec.toFloat().coerceIn(0f, playerState.durationSec.toFloat()),
                    onValueChange = { next ->
                        isScrubbing = true
                        scrubValue = next
                    },
                    onValueChangeFinished = {
                        isScrubbing = false
                        onSeekToSec(scrubValue.toLong())
                    },
                    valueRange = 0f..playerState.durationSec.toFloat().coerceAtLeast(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = tokens.accentPrimary,
                        activeTrackColor = tokens.accentPrimary,
                        inactiveTrackColor = tokens.borderControl,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(28.dp),
                )
                Text(
                    text = "${formatTimecodeSec(displaySec)} / ${formatTimecodeSec(playerState.durationSec)}",
                    style = tokens.monoStyle,
                    color = tokens.textSecondary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left pinned cluster: Play/Pause + Mute
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Play / Pause (48dp touch target)
                IconButton(
                    onClick = onTogglePlayPause,
                    enabled = channel != null,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = if (playerState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = if (playerState.isPlaying) "Pause" else "Play",
                        tint = if (channel != null) tokens.textPrimary else tokens.textMuted,
                    )
                }

                // Mute + Volume slider popover (48dp touch target)
                Box {
                    IconButton(
                        onClick = onToggleMute,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (prefs.muted || prefs.volume == 0f) {
                                Icons.AutoMirrored.Filled.VolumeOff
                            } else {
                                Icons.AutoMirrored.Filled.VolumeUp
                            },
                            contentDescription = if (prefs.muted || prefs.volume == 0f) "Unmute" else "Mute",
                            tint = tokens.textPrimary,
                        )
                    }
                    DropdownMenu(
                        expanded = volumeMenuOpen,
                        onDismissRequest = { volumeMenuOpen = false },
                        containerColor = tokens.bgSurfaceElevated,
                    ) {
                        Column(
                            modifier = Modifier
                                .width(180.dp)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "Volume ${((if (prefs.muted) 0f else prefs.volume) * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.textPrimary,
                            )
                            Slider(
                                value = if (prefs.muted) 0f else prefs.volume,
                                onValueChange = onSetVolume,
                                valueRange = 0f..1f,
                                colors = SliderDefaults.colors(
                                    thumbColor = tokens.accentPrimary,
                                    activeTrackColor = tokens.accentPrimary,
                                    inactiveTrackColor = tokens.borderControl,
                                ),
                            )
                        }
                    }
                }
            }

            // Middle scrollable cluster: Volume %, Live / Go Live, Quality, CC, Audio, PiP
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                // Subtle Volume percentage pill opening slider
                QuietDeckPill(
                    label = if (prefs.muted || prefs.volume == 0f) "0%" else "${(prefs.volume * 100).toInt()}%",
                    onClick = { volumeMenuOpen = true },
                    contentDescription = "Adjust volume",
                )

                // Live indicator dot OR Go Live button
                if (channel != null && playerState.isLive) {
                    if (playerState.behindLive) {
                        Row(
                            modifier = Modifier
                                .padding(horizontal = 4.dp)
                                .sizeIn(minHeight = 40.dp)
                                .clip(RoundedCornerShape(tokens.radiusSm))
                                .background(tokens.accentLiveSoft)
                                .border(1.dp, tokens.accentLiveBorder, RoundedCornerShape(tokens.radiusSm))
                                .clickable(onClick = onSeekToLiveEdge)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(tokens.accentLive),
                            )
                            Text(
                                text = "Go Live",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = tokens.textPrimary,
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(tokens.accentLive),
                            )
                            Text(
                                text = "Live",
                                style = MaterialTheme.typography.labelMedium,
                                color = tokens.textSecondary,
                            )
                        }
                    }
                }

                // Quality ABR selector
                Box {
                    val qualityLabel = if (playerState.selectedQualityIndex == -1) {
                        "Auto"
                    } else {
                        playerState.qualityOptions
                            .firstOrNull { it.index == playerState.selectedQualityIndex }
                            ?.label ?: "Auto"
                    }
                    QuietDeckIconChip(
                        icon = Icons.Outlined.Tune,
                        label = qualityLabel,
                        enabled = channel != null && playerState.qualityOptions.isNotEmpty(),
                        contentDescription = "Video quality",
                        onClick = { qualityMenuOpen = true },
                    )
                    DropdownMenu(
                        expanded = qualityMenuOpen,
                        onDismissRequest = { qualityMenuOpen = false },
                        containerColor = tokens.bgSurfaceElevated,
                    ) {
                        val options = playerState.qualityOptions.ifEmpty {
                            listOf(
                                com.freedishtv.android.domain.model.QualityLevelOption(-1, "Auto (ABR)", 0, 0),
                            )
                        }
                        for (opt in options) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = opt.label,
                                        color = if (opt.index == playerState.selectedQualityIndex) {
                                            tokens.textPrimary
                                        } else {
                                            tokens.textSecondary
                                        },
                                    )
                                },
                                trailingIcon = {
                                    if (opt.index == playerState.selectedQualityIndex) {
                                        Icon(Icons.Filled.Check, null, tint = tokens.accentPrimary, modifier = Modifier.size(16.dp))
                                    }
                                },
                                onClick = {
                                    qualityMenuOpen = false
                                    onSelectQuality(opt.index)
                                },
                            )
                        }
                    }
                }

                // CC / Subtitles selector (starts Off -1)
                Box {
                    val ccLabel = when {
                        playerState.subtitleTracks.isEmpty() -> "CC"
                        playerState.selectedSubtitleIndex < 0 -> "CC Off"
                        else -> playerState.subtitleTracks
                            .firstOrNull { it.id == playerState.selectedSubtitleIndex }
                            ?.lang?.uppercase() ?: "CC On"
                    }
                    QuietDeckIconChip(
                        icon = Icons.Outlined.ClosedCaption,
                        label = ccLabel,
                        enabled = channel != null && playerState.subtitleTracks.isNotEmpty(),
                        contentDescription = "Captions",
                        onClick = { subtitleMenuOpen = true },
                    )
                    DropdownMenu(
                        expanded = subtitleMenuOpen,
                        onDismissRequest = { subtitleMenuOpen = false },
                        containerColor = tokens.bgSurfaceElevated,
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (playerState.subtitleTracks.isEmpty()) "CC: None" else "CC: Off",
                                    color = if (playerState.selectedSubtitleIndex < 0) tokens.textPrimary else tokens.textSecondary,
                                )
                            },
                            trailingIcon = {
                                if (playerState.selectedSubtitleIndex < 0) {
                                    Icon(Icons.Filled.Check, null, tint = tokens.accentPrimary, modifier = Modifier.size(16.dp))
                                }
                            },
                            onClick = {
                                subtitleMenuOpen = false
                                onSelectSubtitleTrack(-1)
                            },
                        )
                        for (track in playerState.subtitleTracks) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = track.label,
                                        color = if (track.id == playerState.selectedSubtitleIndex) tokens.textPrimary else tokens.textSecondary,
                                    )
                                },
                                trailingIcon = {
                                    if (track.id == playerState.selectedSubtitleIndex) {
                                        Icon(Icons.Filled.Check, null, tint = tokens.accentPrimary, modifier = Modifier.size(16.dp))
                                    }
                                },
                                onClick = {
                                    subtitleMenuOpen = false
                                    onSelectSubtitleTrack(track.id)
                                },
                            )
                        }
                    }
                }

                // Audio Track selector
                Box {
                    QuietDeckIconChip(
                        icon = Icons.Outlined.GraphicEq,
                        label = "Audio",
                        enabled = channel != null && playerState.audioTracks.size > 1,
                        contentDescription = "Audio track",
                        onClick = { audioMenuOpen = true },
                    )
                    DropdownMenu(
                        expanded = audioMenuOpen,
                        onDismissRequest = { audioMenuOpen = false },
                        containerColor = tokens.bgSurfaceElevated,
                    ) {
                        for (track in playerState.audioTracks) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = track.label,
                                        color = if (track.id == playerState.selectedAudioIndex) tokens.textPrimary else tokens.textSecondary,
                                    )
                                },
                                trailingIcon = {
                                    if (track.id == playerState.selectedAudioIndex) {
                                        Icon(Icons.Filled.Check, null, tint = tokens.accentPrimary, modifier = Modifier.size(16.dp))
                                    }
                                },
                                onClick = {
                                    audioMenuOpen = false
                                    onSelectAudioTrack(track.id)
                                },
                            )
                        }
                    }
                }

                // PiP Button (48dp touch target)
                IconButton(
                    onClick = onEnterPip,
                    enabled = channel != null && pipSupported,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PictureInPictureAlt,
                        contentDescription = "Enter Picture-in-Picture",
                        tint = if (channel != null && pipSupported) tokens.textPrimary else tokens.textMuted,
                    )
                }
            }

            // Right pinned Fullscreen Button (always 100% visible & tappable)
            IconButton(
                onClick = onToggleFullscreen,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = if (isFullscreen) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                    contentDescription = if (isFullscreen) "Exit fullscreen" else "Enter fullscreen",
                    tint = tokens.textPrimary,
                )
            }
        }
    }
}

@Composable
private fun QuietDeckIconChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val tokens = FreeDishThemeDefaults.tokens
    Row(
        modifier = Modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(tokens.radiusSm))
            .clickable(enabled = enabled, onClickLabel = contentDescription, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) tokens.textPrimary else tokens.textMuted,
            modifier = Modifier.size(17.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) tokens.textSecondary else tokens.textMuted,
            maxLines = 1,
        )
    }
}

@Composable
private fun QuietDeckPill(
    label: String,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val tokens = FreeDishThemeDefaults.tokens
    Box(
        modifier = Modifier
            .sizeIn(minWidth = 40.dp, minHeight = 40.dp)
            .clip(RoundedCornerShape(tokens.radiusSm))
            .clickable(onClickLabel = contentDescription, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = tokens.monoStyle.copy(fontSize = 11.sp),
            color = tokens.textSecondary,
        )
    }
}

@Composable
private fun NowPlayingIdentityBar(
    channel: Channel?,
    isFavorite: Boolean,
    resolutionReadout: String,
    audioHint: String?,
    usePlaylistHeaders: Boolean,
    isCheckingHealth: Boolean,
    activeHealthSummary: String? = null,
    onToggleUsePlaylistHeaders: () -> Unit,
    onCheckHealth: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onPrevChannel: () -> Unit,
    onNextChannel: () -> Unit,
) {
    val tokens = FreeDishThemeDefaults.tokens

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.bgSurface)
            .padding(horizontal = 16.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ChannelAvatar(
                channelId = channel?.id ?: "none",
                channelName = channel?.name ?: "TV",
                logoUrl = channel?.logo,
                size = 36.dp,
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = channel?.name ?: "No channel selected",
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = if (channel != null) {
                    listOfNotNull(
                        channel.country.takeIf { it.isNotEmpty() },
                        channel.language.takeIf { it.isNotEmpty() },
                        channel.categories.firstOrNull() ?: "General",
                        if (channel.isFreeDishHighlight) "Free Dish" else null,
                        resolutionReadout,
                    ).joinToString(" · ")
                } else {
                    "Choose a live stream from the channel guide"
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!audioHint.isNullOrBlank()) {
                    Text(
                        text = audioHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.accentFreeDish,
                        maxLines = 1,
                    )
                }
            }

            if (channel != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onToggleFavorite(channel.id) },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = if (isFavorite) Icons.Filled.Star else Icons.Outlined.StarOutline,
                            contentDescription = if (isFavorite) {
                                "Remove ${channel.name} from favorites"
                            } else {
                                "Add ${channel.name} to favorites"
                            },
                            tint = if (isFavorite) tokens.accentFreeDish else tokens.textSecondary,
                        )
                    }
                    IconButton(
                        onClick = onPrevChannel,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ChevronLeft,
                            contentDescription = "Previous channel",
                            tint = tokens.textPrimary,
                        )
                    }
                    IconButton(
                        onClick = onNextChannel,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ChevronRight,
                            contentDescription = "Next channel",
                            tint = tokens.textPrimary,
                        )
                    }
                }
            }
        }

        if (channel != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QuietActionChip(
                    icon = Icons.Outlined.Shield,
                    label = if (usePlaylistHeaders) "Headers: Playlist" else "Headers: Clean",
                    onClick = onToggleUsePlaylistHeaders,
                )
                QuietActionChip(
                    icon = Icons.Outlined.HealthAndSafety,
                    label = if (isCheckingHealth) "Checking…" else "Health Check",
                    enabled = !isCheckingHealth,
                    onClick = onCheckHealth,
                )
                if (!activeHealthSummary.isNullOrBlank()) {
                    val isHealthy = activeHealthSummary == "OK"
                    val isHevc = activeHealthSummary.contains("HEVC", ignoreCase = true)
                    val badgeShape = RoundedCornerShape(tokens.radiusSm)
                    val badgeColor = when {
                        isHealthy -> tokens.accentPrimary
                        isHevc -> tokens.accentFreeDish
                        else -> tokens.accentLive
                    }
                    val badgeBg = when {
                        isHealthy -> tokens.bgSurfaceInset
                        isHevc -> tokens.accentFreeDishSoft
                        else -> tokens.accentLiveSoft
                    }
                    val badgeBorder = when {
                        isHealthy -> tokens.borderStrong
                        isHevc -> tokens.accentFreeDish.copy(alpha = 0.4f)
                        else -> tokens.accentLiveBorder
                    }
                    Box(
                        modifier = Modifier
                            .height(32.dp)
                            .clip(badgeShape)
                            .background(badgeBg)
                            .border(1.dp, badgeBorder, badgeShape)
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Health: $activeHealthSummary",
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeColor,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuietActionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tokens = FreeDishThemeDefaults.tokens
    val shape = RoundedCornerShape(tokens.radiusSm)
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(shape)
            .background(tokens.bgSurfaceElevated)
            .border(1.dp, tokens.borderSubtle, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tokens.textSecondary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = tokens.textPrimary,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerErrorOverlay(
    channel: Channel,
    error: PlayerErrorState,
    effectiveUsePlaylistHeaders: Boolean,
    onRetry: () -> Unit,
    onSwitchRouting: () -> Unit,
    onNextChannel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = FreeDishThemeDefaults.tokens
    val clipboard = LocalClipboardManager.current
    var copiedUrl by remember(channel.id, error.code) { mutableStateOf(false) }

    LaunchedEffect(copiedUrl) {
        if (copiedUrl) {
            delay(2_000L)
            copiedUrl = false
        }
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.WarningAmber,
            contentDescription = null,
            tint = tokens.accentLive,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(tokens.radiusXs))
                .background(tokens.bgSurfaceElevated)
                .border(1.dp, tokens.borderSubtle, RoundedCornerShape(tokens.radiusXs))
                .padding(horizontal = 7.dp, vertical = 1.dp),
        ) {
            Text(
                text = error.code,
                style = tokens.monoStyle,
                color = tokens.textSecondary,
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = error.title,
            style = MaterialTheme.typography.titleSmall,
            color = tokens.textPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = error.message,
            style = MaterialTheme.typography.bodySmall,
            color = tokens.textSecondary,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(8.dp))

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Button(
                onClick = onRetry,
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.accentPrimary,
                    contentColor = tokens.accentPrimaryInk,
                ),
                shape = RoundedCornerShape(tokens.radiusSm),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Retry Stream", style = MaterialTheme.typography.labelMedium)
            }

            if (error.canRetryAlternateHeaders) {
                OutlinedButton(
                    onClick = onSwitchRouting,
                    shape = RoundedCornerShape(tokens.radiusSm),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(34.dp),
                ) {
                    Icon(Icons.Outlined.Shield, null, tint = tokens.textPrimary, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (effectiveUsePlaylistHeaders) "Switch Routing (Clean)" else "Switch Routing (Playlist)",
                        style = MaterialTheme.typography.labelMedium,
                        color = tokens.textPrimary,
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    clipboard.setText(AnnotatedString(channel.url))
                    copiedUrl = true
                },
                shape = RoundedCornerShape(tokens.radiusSm),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Icon(
                    imageVector = if (copiedUrl) Icons.Filled.Check else Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    tint = tokens.textPrimary,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (copiedUrl) "Copied URL" else "Copy Stream URL",
                    style = MaterialTheme.typography.labelMedium,
                    color = tokens.textPrimary,
                )
            }

            OutlinedButton(
                onClick = onNextChannel,
                shape = RoundedCornerShape(tokens.radiusSm),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(34.dp),
            ) {
                Text("Next Channel", style = MaterialTheme.typography.labelMedium, color = tokens.textPrimary)
                Spacer(modifier = Modifier.width(4.dp))
                Icon(Icons.Filled.ChevronRight, null, tint = tokens.textPrimary, modifier = Modifier.size(14.dp))
            }
        }
    }
}
