package com.freedishtv.android.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecRenderer
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.ui.PlayerView
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.CodecSupport
import com.freedishtv.android.domain.model.MediaTrackOption
import com.freedishtv.android.domain.model.PlayerErrorState
import com.freedishtv.android.domain.model.PlayerStatus
import com.freedishtv.android.domain.model.PlayerUiState
import com.freedishtv.android.domain.model.QualityLevelOption
import com.freedishtv.android.domain.model.SsrfErrorCode
import com.freedishtv.android.domain.model.SsrfException
import com.freedishtv.android.domain.model.SsrfPolicy
import com.freedishtv.android.security.SafeNetworkClient
import com.freedishtv.android.security.SsrfValidator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale

@OptIn(UnstableApi::class)
class HlsPlayerController(
    context: Context,
    private val safeNetworkClient: SafeNetworkClient,
    private val codecSupport: CodecSupport,
    private val ssrfPolicy: SsrfPolicy = SsrfPolicy.Strict,
    private val onFatalChannelError: ((Channel, PlayerErrorState) -> Unit)? = null,
    private val startupStallTimeoutMs: Long = STARTUP_STALL_TIMEOUT_MS,
) : PlayerController {

    private data class TrackEntry(
        val id: Int,
        val group: Tracks.Group,
        val trackIndex: Int,
        val format: Format,
        val option: MediaTrackOption,
    )

    private data class QualityEntry(
        val option: QualityLevelOption,
        val group: Tracks.Group?,
        val trackIndex: Int,
    )

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val trackSelector = DefaultTrackSelector(
        appContext,
        AdaptiveTrackSelection.Factory(
            /* minDurationForQualityIncreaseMs = */ 6_000,
            /* maxDurationForQualityDecreaseMs = */ 15_000,
            /* minDurationToRetainAfterDiscardMs = */ 10_000,
            /* bandwidthFraction = */ 0.7f,
        ),
    )
    private val loadErrorHandlingPolicy = HlsLoadErrorHandlingPolicy()
    private val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            MIN_BUFFER_MS,
            MAX_BUFFER_MS,
            BUFFER_FOR_PLAYBACK_MS,
            BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
        )
        .setPrioritizeTimeOverSizeThresholds(true)
        .setBackBuffer(BACK_BUFFER_MS, /* retainBackBufferFromKeyframe = */ true)
        .build()

    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()

    private val exoPlayer: ExoPlayer = ExoPlayer.Builder(appContext)
        .setTrackSelector(trackSelector)
        .setLoadControl(loadControl)
        .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val _state = MutableStateFlow(PlayerUiState())
    override val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var boundPlayerView: PlayerView? = null
    private var currentChannel: Channel? = null
    private var currentUsePlaylistHeaders: Boolean = true
    private var currentRetryWithAlternate: Boolean = true
    private var autoFallbackAttemptedForChannel: Boolean = false
    private var currentLoadNonce: Long = 0L

    private var desiredVolume: Float = 0.85f
    private var desiredMuted: Boolean = false

    private var hasRenderedFirstFrame: Boolean = false
    private var userPaused: Boolean = false
    private var consecutiveEmptyLoadErrors: Int = 0
    private var manualAudioOverrideApplied: Boolean = false
    private var observedVideoCodecs: List<String> = emptyList()

    private var qualityEntries: List<QualityEntry> = emptyList()
    private var audioEntries: List<TrackEntry> = emptyList()
    private var subtitleEntries: List<TrackEntry> = emptyList()

    private var spinnerDelayJob: Job? = null
    private var startupStallJob: Job? = null
    private var timelinePollJob: Job? = null
    private var released: Boolean = false

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (released) return
            when (playbackState) {
                Player.STATE_IDLE -> {
                    cancelSpinnerDelay()
                    if (_state.value.status != PlayerStatus.ERROR) {
                        _state.update {
                            it.copy(
                                status = if (currentChannel == null) PlayerStatus.IDLE else PlayerStatus.READY,
                                isPlaying = false,
                                showLoadingSpinner = false,
                            )
                        }
                    }
                }
                Player.STATE_BUFFERING -> {
                    val nextStatus = if (!hasRenderedFirstFrame) {
                        PlayerStatus.LOADING
                    } else {
                        PlayerStatus.BUFFERING
                    }
                    _state.update {
                        it.copy(
                            status = if (it.status == PlayerStatus.ERROR) PlayerStatus.ERROR else nextStatus,
                        )
                    }
                    scheduleSpinnerDelay()
                    if (!hasRenderedFirstFrame && !userPaused) {
                        armStartupStallWatchdog(currentLoadNonce)
                    }
                }
                Player.STATE_READY -> {
                    cancelSpinnerDelay()
                    if (exoPlayer.totalBufferedDuration > 0L) {
                        consecutiveEmptyLoadErrors = 0
                    }
                    val playingNow = exoPlayer.isPlaying
                    if (playingNow) {
                        hasRenderedFirstFrame = true
                        cancelStartupStallWatchdog()
                    }
                    _state.update {
                        it.copy(
                            status = if (playingNow) PlayerStatus.PLAYING else PlayerStatus.READY,
                            isPlaying = playingNow,
                            showLoadingSpinner = false,
                            error = null,
                        )
                    }
                    syncTimelineState()
                }
                Player.STATE_ENDED -> {
                    cancelSpinnerDelay()
                    cancelStartupStallWatchdog()
                    _state.update {
                        it.copy(
                            status = PlayerStatus.READY,
                            isPlaying = false,
                            showLoadingSpinner = false,
                        )
                    }
                    syncTimelineState()
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (released) return
            if (isPlaying) {
                hasRenderedFirstFrame = true
                consecutiveEmptyLoadErrors = 0
                cancelStartupStallWatchdog()
                cancelSpinnerDelay()
                _state.update {
                    it.copy(
                        status = PlayerStatus.PLAYING,
                        isPlaying = true,
                        showLoadingSpinner = false,
                        error = null,
                    )
                }
                startTimelinePolling()
            } else {
                if (userPaused) {
                    cancelStartupStallWatchdog()
                }
                _state.update {
                    val nextStatus = when {
                        it.status == PlayerStatus.ERROR -> PlayerStatus.ERROR
                        exoPlayer.playbackState == Player.STATE_BUFFERING ->
                            if (hasRenderedFirstFrame) PlayerStatus.BUFFERING else PlayerStatus.LOADING
                        currentChannel != null -> PlayerStatus.READY
                        else -> PlayerStatus.IDLE
                    }
                    it.copy(
                        status = nextStatus,
                        isPlaying = false,
                    )
                }
                syncTimelineState()
            }
        }

        override fun onRenderedFirstFrame() {
            if (released) return
            hasRenderedFirstFrame = true
            consecutiveEmptyLoadErrors = 0
            cancelStartupStallWatchdog()
            cancelSpinnerDelay()
            _state.update {
                it.copy(
                    showLoadingSpinner = false,
                    error = null,
                )
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (released) return
            if (videoSize.height > 0 && _state.value.selectedQualityIndex == -1) {
                _state.update { it.copy(activeHeight = videoSize.height) }
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (released) return
            processTracks(tracks)
        }

        override fun onPlayerError(error: PlaybackException) {
            if (released) return
            handlePlaybackFailure(error = error, forceStallCode = false)
        }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onLoadCompleted(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
        ) {
            if (released) return
            if (mediaLoadData.dataType == C.DATA_TYPE_MEDIA) {
                consecutiveEmptyLoadErrors = 0
            }
        }

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean,
        ) {
            if (released || wasCanceled) return
            val hasZeroBuffer = exoPlayer.totalBufferedDuration <= 0L
            if (hasZeroBuffer && !hasRenderedFirstFrame) {
                consecutiveEmptyLoadErrors += 1
                if (consecutiveEmptyLoadErrors >= MAX_CONSECUTIVE_EMPTY_LOAD_ERRORS) {
                    handleLoadEscalation(error, mediaLoadData.dataType)
                }
            }
        }
    }

    init {
        trackSelector.parameters = configurePreferredTrackParameters(
            trackSelector.buildUponParameters(),
        ).build()
        exoPlayer.addListener(playerListener)
        exoPlayer.addAnalyticsListener(analyticsListener)
        applyAudioPreferences()
    }

    override fun loadChannel(
        channel: Channel,
        usePlaylistHeaders: Boolean,
        retryWithAlternateHeaders: Boolean,
    ) {
        runOnMain {
            if (released) return@runOnMain
            autoFallbackAttemptedForChannel = false
            currentChannel = channel
            currentUsePlaylistHeaders = usePlaylistHeaders
            currentRetryWithAlternate = retryWithAlternateHeaders
            startChannelLoad(
                channel = channel,
                usePlaylistHeaders = usePlaylistHeaders,
                isAutoFallback = false,
            )
        }
    }

    private fun startChannelLoad(
        channel: Channel,
        usePlaylistHeaders: Boolean,
        isAutoFallback: Boolean,
    ) {
        currentLoadNonce += 1L
        val nonce = currentLoadNonce
        currentUsePlaylistHeaders = usePlaylistHeaders

        cancelSpinnerDelay()
        cancelStartupStallWatchdog()
        stopTimelinePolling()

        hasRenderedFirstFrame = false
        userPaused = false
        consecutiveEmptyLoadErrors = 0
        manualAudioOverrideApplied = false
        observedVideoCodecs = emptyList()
        qualityEntries = emptyList()
        audioEntries = emptyList()
        subtitleEntries = emptyList()

        exoPlayer.stop()
        exoPlayer.clearMediaItems()

        // Start captions OFF (-1), clear previous channel overrides, and keep AAC preferred
        trackSelector.parameters = configurePreferredTrackParameters(
            trackSelector.buildUponParameters()
                .clearOverrides()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true),
        ).build()

        _state.value = PlayerUiState(
            status = PlayerStatus.LOADING,
            isPlaying = false,
            showLoadingSpinner = false,
            selectedQualityIndex = -1,
            selectedAudioIndex = -1,
            selectedSubtitleIndex = -1,
            effectiveUsePlaylistHeaders = usePlaylistHeaders,
        )

        val validatedUrl = try {
            SsrfValidator.validateUrl(channel.url, ssrfPolicy)
        } catch (ssrf: SsrfException) {
            val errState = PlayerErrorState(
                code = ssrf.code.name,
                title = "Blocked Stream URL",
                message = ssrf.message ?: "Stream URL was blocked by security validation.",
                httpStatus = ssrf.httpStatusCode,
                canRetryAlternateHeaders = false,
            )
            _state.value = PlayerUiState(
                status = PlayerStatus.ERROR,
                effectiveUsePlaylistHeaders = usePlaylistHeaders,
                error = errState,
            )
            onFatalChannelError?.invoke(channel, errState)
            return
        }

        // Per-channel OkHttpDataSource.Factory directly inside HlsMediaSource.Factory
        // (NEVER DefaultDataSource.Factory) so custom UA/Referer never leak across channels
        // and file://, content://, asset://, data:// schemes are strictly impossible.
        val dataSourceFactory = OkHttpDataSource.Factory(safeNetworkClient.hlsOkHttpClient)
        if (usePlaylistHeaders) {
            val sanitizedUa = SafeNetworkClient.sanitizeUserAgent(channel.httpUserAgent)
                ?: DEFAULT_PLAYLIST_USER_AGENT
            dataSourceFactory.setUserAgent(sanitizedUa)

            val sanitizedRef = SafeNetworkClient.sanitizeReferrer(channel.httpReferrer)
            if (sanitizedRef != null) {
                dataSourceFactory.setDefaultRequestProperties(mapOf("Referer" to sanitizedRef))
            }
        } else {
            dataSourceFactory.setUserAgent(DEFAULT_CLEAN_USER_AGENT)
            dataSourceFactory.setDefaultRequestProperties(emptyMap())
        }

        val mediaItem = MediaItem.Builder()
            .setUri(validatedUrl.normalizedUrl)
            .setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(LIVE_TARGET_OFFSET_MS)
                    .setMinPlaybackSpeed(LIVE_MIN_PLAYBACK_SPEED)
                    .setMaxPlaybackSpeed(LIVE_MAX_PLAYBACK_SPEED)
                    .build(),
            )
            .build()

        val hlsMediaSource = HlsMediaSource.Factory(dataSourceFactory)
            .setAllowChunklessPreparation(true)
            .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
            .createMediaSource(mediaItem)

        applyAudioPreferences()
        exoPlayer.setMediaSource(hlsMediaSource)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true

        scheduleSpinnerDelay()
        armStartupStallWatchdog(nonce)
        if (isAutoFallback) {
            currentUsePlaylistHeaders = usePlaylistHeaders
        }
    }

    override fun play() {
        runOnMain {
            if (released) return@runOnMain
            userPaused = false
            if (_state.value.status == PlayerStatus.ERROR) {
                currentChannel?.let { ch ->
                    startChannelLoad(ch, currentUsePlaylistHeaders, isAutoFallback = false)
                }
                return@runOnMain
            }
            exoPlayer.playWhenReady = true
            exoPlayer.play()
        }
    }

    override fun pause() {
        runOnMain {
            if (released) return@runOnMain
            userPaused = true
            cancelStartupStallWatchdog()
            exoPlayer.playWhenReady = false
            exoPlayer.pause()
        }
    }

    override fun togglePlayPause() {
        runOnMain {
            if (released) return@runOnMain
            if (exoPlayer.isPlaying || exoPlayer.playWhenReady) {
                pause()
            } else {
                play()
            }
        }
    }

    override fun setVolume(volume: Float, muted: Boolean) {
        runOnMain {
            desiredVolume = if (volume.isFinite()) volume.coerceIn(0f, 1f) else 0.85f
            desiredMuted = muted
            applyAudioPreferences()
        }
    }

    private fun applyAudioPreferences() {
        exoPlayer.volume = if (desiredMuted) 0f else desiredVolume
    }

    override fun seekToSec(positionSec: Long) {
        runOnMain {
            if (released) return@runOnMain
            val stateSnapshot = _state.value
            if (!stateSnapshot.isSeekableVod) return@runOnMain
            val durationMs = exoPlayer.duration
            val targetMs = if (durationMs > 0L && durationMs != C.TIME_UNSET) {
                (positionSec * 1000L).coerceIn(0L, durationMs)
            } else {
                (positionSec * 1000L).coerceAtLeast(0L)
            }
            exoPlayer.seekTo(targetMs)
            syncTimelineState()
        }
    }

    override fun seekByDeltaSec(deltaSec: Long) {
        runOnMain {
            if (released) return@runOnMain
            val stateSnapshot = _state.value
            if (!stateSnapshot.isSeekableVod) return@runOnMain
            val targetMs = (exoPlayer.currentPosition + deltaSec * 1000L).coerceAtLeast(0L)
            val durationMs = exoPlayer.duration
            val clampedMs = if (durationMs > 0L && durationMs != C.TIME_UNSET) {
                targetMs.coerceAtMost(durationMs)
            } else {
                targetMs
            }
            exoPlayer.seekTo(clampedMs)
            syncTimelineState()
        }
    }

    override fun seekToLiveEdge() {
        runOnMain {
            if (released) return@runOnMain
            if (exoPlayer.isCurrentMediaItemLive) {
                userPaused = false
                exoPlayer.seekToDefaultPosition()
                exoPlayer.playWhenReady = true
                exoPlayer.play()
                syncTimelineState()
            }
        }
    }

    override fun selectQuality(index: Int) {
        runOnMain {
            if (released) return@runOnMain
            val builder = trackSelector.buildUponParameters()
            if (index < 0) {
                builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                trackSelector.parameters = builder.build()
                _state.update { it.copy(selectedQualityIndex = -1) }
                return@runOnMain
            }
            val entry = qualityEntries.firstOrNull { it.option.index == index } ?: return@runOnMain
            val group = entry.group ?: return@runOnMain
            builder.setOverrideForType(
                TrackSelectionOverride(group.mediaTrackGroup, entry.trackIndex),
            )
            trackSelector.parameters = builder.build()
            _state.update {
                it.copy(
                    selectedQualityIndex = index,
                    activeHeight = if (entry.option.height > 0) entry.option.height else it.activeHeight,
                )
            }
        }
    }

    override fun selectAudioTrack(id: Int) {
        runOnMain {
            if (released) return@runOnMain
            val builder = trackSelector.buildUponParameters()
            if (id < 0) {
                manualAudioOverrideApplied = false
                builder.clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                trackSelector.parameters = builder.build()
                _state.update { it.copy(selectedAudioIndex = -1, audioHint = null) }
                return@runOnMain
            }
            val entry = audioEntries.firstOrNull { it.id == id } ?: return@runOnMain
            manualAudioOverrideApplied = true
            builder.setOverrideForType(
                TrackSelectionOverride(entry.group.mediaTrackGroup, entry.trackIndex),
            )
            trackSelector.parameters = builder.build()
            _state.update { it.copy(selectedAudioIndex = id, audioHint = null) }
        }
    }

    override fun selectSubtitleTrack(id: Int) {
        runOnMain {
            if (released) return@runOnMain
            val builder = trackSelector.buildUponParameters()
            if (id < 0) {
                builder
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                trackSelector.parameters = builder.build()
                _state.update { it.copy(selectedSubtitleIndex = -1) }
                return@runOnMain
            }
            val entry = subtitleEntries.firstOrNull { it.id == id } ?: return@runOnMain
            builder
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(
                    TrackSelectionOverride(entry.group.mediaTrackGroup, entry.trackIndex),
                )
            trackSelector.parameters = builder.build()
            _state.update { it.copy(selectedSubtitleIndex = id) }
        }
    }

    override fun bindPlayerView(playerView: PlayerView?) {
        runOnMain {
            if (released) return@runOnMain
            if (boundPlayerView === playerView) {
                if (playerView != null && playerView.player !== exoPlayer) {
                    playerView.player = exoPlayer
                }
                return@runOnMain
            }
            boundPlayerView?.player = null
            boundPlayerView = playerView
            playerView?.player = exoPlayer
        }
    }

    override fun unbindPlayerView(playerView: PlayerView) {
        runOnMain {
            if (released) return@runOnMain
            if (boundPlayerView === playerView) {
                playerView.player = null
                boundPlayerView = null
            }
        }
    }

    override fun release() {
        runOnMain {
            if (released) return@runOnMain
            released = true
            cancelSpinnerDelay()
            cancelStartupStallWatchdog()
            stopTimelinePolling()
            boundPlayerView?.player = null
            boundPlayerView = null
            exoPlayer.removeListener(playerListener)
            exoPlayer.removeAnalyticsListener(analyticsListener)
            exoPlayer.release()
            scope.cancel()
        }
    }

    private fun processTracks(tracks: Tracks) {
        val videoCodecs = mutableListOf<String>()
        val byHeight = LinkedHashMap<Int, QualityEntry>()
        val unlabeledQualities = mutableListOf<QualityEntry>()
        var nextQualityId = 0
        var activeSelectedHeight = 0

        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_VIDEO) continue
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                format.codecs?.trim()?.takeIf { it.isNotEmpty() }?.let { videoCodecs.add(it) }
                if (group.isTrackSelected(i) && format.height > 0) {
                    activeSelectedHeight = format.height
                }
                if (!group.isTrackSupported(i)) continue
                val h = format.height.coerceAtLeast(0)
                val br = format.bitrate.coerceAtLeast(0)
                val id = nextQualityId++
                if (h > 0) {
                    val existing = byHeight[h]
                    if (existing == null || br > existing.option.bitrate) {
                        byHeight[h] = QualityEntry(
                            option = QualityLevelOption(
                                index = id,
                                label = "${h}p",
                                height = h,
                                bitrate = br,
                            ),
                            group = group,
                            trackIndex = i,
                        )
                    }
                } else {
                    val kbps = if (br > 0) br / 1000 else 0
                    val label = if (kbps > 0) "$kbps kbps" else "Level ${id + 1}"
                    unlabeledQualities.add(
                        QualityEntry(
                            option = QualityLevelOption(
                                index = id,
                                label = label,
                                height = 0,
                                bitrate = br,
                            ),
                            group = group,
                            trackIndex = i,
                        ),
                    )
                }
            }
        }
        observedVideoCodecs = videoCodecs

        val sortedConcreteQualities = (byHeight.values + unlabeledQualities).sortedWith(
            compareByDescending<QualityEntry> { it.option.height }
                .thenByDescending { it.option.bitrate },
        )
        qualityEntries = listOf(
            QualityEntry(
                option = QualityLevelOption(index = -1, label = "Auto (ABR)", height = 0, bitrate = 0),
                group = null,
                trackIndex = -1,
            ),
        ) + sortedConcreteQualities

        val nextAudioEntries = mutableListOf<TrackEntry>()
        var currentSelectedAudioId = -1
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                val id = nextAudioEntries.size
                val label = buildTrackLabel(format, "Audio", id)
                val entry = TrackEntry(
                    id = id,
                    group = group,
                    trackIndex = i,
                    format = format,
                    option = MediaTrackOption(
                        id = id,
                        label = label,
                        lang = format.language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED },
                    ),
                )
                nextAudioEntries.add(entry)
                if (group.isTrackSelected(i)) {
                    currentSelectedAudioId = id
                }
            }
        }
        audioEntries = nextAudioEntries

        var audioHintText: String? = null
        if (!manualAudioOverrideApplied && nextAudioEntries.size > 1) {
            val currentEntry = nextAudioEntries.getOrNull(currentSelectedAudioId)
            val currentSupported = currentEntry != null && isFormatAudioSupported(currentEntry)
            if (!currentSupported) {
                val bestEntry = pickBestAudioEntry(nextAudioEntries)
                if (bestEntry != null && bestEntry.id != currentSelectedAudioId) {
                    currentSelectedAudioId = bestEntry.id
                    trackSelector.parameters = trackSelector.buildUponParameters()
                        .setOverrideForType(
                            TrackSelectionOverride(bestEntry.group.mediaTrackGroup, bestEntry.trackIndex),
                        )
                        .build()
                } else if (bestEntry == null) {
                    audioHintText = "Audio could not be decoded for this stream."
                }
            }
        } else if (nextAudioEntries.size == 1 && !isFormatAudioSupported(nextAudioEntries[0])) {
            audioHintText = "Audio could not be decoded for this stream."
        }

        val nextSubtitleEntries = mutableListOf<TrackEntry>()
        var currentSelectedSubId = -1
        for (group in tracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                val id = nextSubtitleEntries.size
                val label = buildTrackLabel(format, "Captions", id)
                val entry = TrackEntry(
                    id = id,
                    group = group,
                    trackIndex = i,
                    format = format,
                    option = MediaTrackOption(
                        id = id,
                        label = label,
                        lang = format.language?.takeIf { it.isNotBlank() && it != C.LANGUAGE_UNDETERMINED },
                    ),
                )
                nextSubtitleEntries.add(entry)
                if (group.isTrackSelected(i)) {
                    currentSelectedSubId = id
                }
            }
        }
        subtitleEntries = nextSubtitleEntries

        val textDisabled = trackSelector.parameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        val effectiveSubId = if (textDisabled) -1 else currentSelectedSubId

        _state.update { prev ->
            prev.copy(
                qualityOptions = qualityEntries.map { it.option },
                audioTracks = audioEntries.map { it.option },
                selectedAudioIndex = currentSelectedAudioId,
                subtitleTracks = subtitleEntries.map { it.option },
                selectedSubtitleIndex = effectiveSubId,
                activeHeight = if (activeSelectedHeight > 0) activeSelectedHeight else prev.activeHeight,
                audioHint = audioHintText,
            )
        }
    }

    private fun isFormatAudioSupported(entry: TrackEntry): Boolean {
        if (!entry.group.isTrackSupported(entry.trackIndex)) return false
        val codec = entry.format.codecs?.trim()
        if (!codec.isNullOrEmpty()) {
            return codecSupport.isAudioCodecSupported(codec)
        }
        return true
    }

    private fun pickBestAudioEntry(entries: List<TrackEntry>): TrackEntry? {
        val defaultSupported = entries.firstOrNull {
            (it.format.selectionFlags and C.SELECTION_FLAG_DEFAULT) != 0 && isFormatAudioSupported(it)
        }
        if (defaultSupported != null) return defaultSupported
        return entries.firstOrNull { isFormatAudioSupported(it) }
    }

    private fun buildTrackLabel(format: Format, prefix: String, index: Int): String {
        val rawLabel = format.label?.trim()?.takeIf { it.isNotEmpty() }
        val rawLang = format.language?.trim()?.takeIf { it.isNotEmpty() && it != C.LANGUAGE_UNDETERMINED }
        return when {
            rawLabel != null && rawLang != null && !rawLabel.equals(rawLang, ignoreCase = true) ->
                "$rawLabel ($rawLang)"
            rawLabel != null -> rawLabel
            rawLang != null -> Locale.forLanguageTag(rawLang).displayLanguage.takeIf { it.isNotEmpty() } ?: rawLang
            else -> "$prefix ${index + 1}"
        }
    }

    private fun handleLoadEscalation(error: IOException, dataType: Int) {
        val channel = currentChannel ?: return
        val diagnosis = classifyIOException(error, dataType)
        if (
            currentRetryWithAlternate &&
            diagnosis.canRetryAlternateHeaders &&
            !autoFallbackAttemptedForChannel
        ) {
            autoFallbackAttemptedForChannel = true
            startChannelLoad(
                channel = channel,
                usePlaylistHeaders = !currentUsePlaylistHeaders,
                isAutoFallback = true,
            )
            return
        }

        cancelSpinnerDelay()
        cancelStartupStallWatchdog()
        stopTimelinePolling()
        exoPlayer.stop()
        val finalError = if (diagnosis.code == "UPSTREAM_TIMEOUT" || diagnosis.code == "NETWORK_ERROR") {
            diagnosis.copy(
                code = "FRAG_STALL_ERROR",
                message = "This stream failed repeatedly while loading initial video segments. Retry or switch channels.",
                canRetryAlternateHeaders = false,
            )
        } else {
            diagnosis
        }
        _state.update {
            it.copy(
                status = PlayerStatus.ERROR,
                isPlaying = false,
                showLoadingSpinner = false,
                effectiveUsePlaylistHeaders = currentUsePlaylistHeaders,
                error = finalError,
            )
        }
        onFatalChannelError?.invoke(channel, finalError)
    }

    private fun handlePlaybackFailure(error: PlaybackException?, forceStallCode: Boolean) {
        val channel = currentChannel ?: return
        val diagnosis = if (forceStallCode) {
            PlayerErrorState(
                code = "STREAM_STALLED",
                title = "Stream Unavailable",
                message = "This stream stalled during startup without delivering playable video frames. Retry or switch channels.",
                canRetryAlternateHeaders = false,
            )
        } else {
            classifyPlaybackException(error)
        }

        if (
            !forceStallCode &&
            currentRetryWithAlternate &&
            diagnosis.canRetryAlternateHeaders &&
            !autoFallbackAttemptedForChannel
        ) {
            autoFallbackAttemptedForChannel = true
            startChannelLoad(
                channel = channel,
                usePlaylistHeaders = !currentUsePlaylistHeaders,
                isAutoFallback = true,
            )
            return
        }

        cancelSpinnerDelay()
        cancelStartupStallWatchdog()
        stopTimelinePolling()
        exoPlayer.stop()

        _state.update {
            it.copy(
                status = PlayerStatus.ERROR,
                isPlaying = false,
                showLoadingSpinner = false,
                effectiveUsePlaylistHeaders = currentUsePlaylistHeaders,
                error = diagnosis,
            )
        }
        onFatalChannelError?.invoke(channel, diagnosis)
    }

    private fun classifyPlaybackException(error: PlaybackException?): PlayerErrorState {
        if (error == null) {
            return PlayerErrorState(
                code = "STREAM_ERROR",
                title = "Stream Unavailable",
                message = "Unable to play this stream right now. Try retrying or switch channels.",
                canRetryAlternateHeaders = true,
            )
        }

        if (isHevcOnlyUnsupported()) {
            return PlayerErrorState(
                code = "CODEC_HEVC_UNSUPPORTED",
                title = "Codec Not Supported (HEVC)",
                message = "This stream uses H.265/HEVC video, which is not supported by this device's hardware/software decoders.",
                canRetryAlternateHeaders = false,
            )
        }

        val ssrf = findCause<SsrfException>(error)
        if (ssrf != null) {
            val canRetry = ssrf.code == SsrfErrorCode.UPSTREAM_TIMEOUT ||
                ssrf.code == SsrfErrorCode.UPSTREAM_NETWORK_ERROR ||
                (ssrf.code == SsrfErrorCode.UPSTREAM_HTTP_ERROR && ssrf.upstreamStatus == 403)
            val code = when {
                ssrf.code == SsrfErrorCode.UPSTREAM_HTTP_ERROR && ssrf.upstreamStatus != null ->
                    "HTTP_${ssrf.upstreamStatus}"
                else -> ssrf.code.name
            }
            return PlayerErrorState(
                code = code,
                title = if (ssrf.code == SsrfErrorCode.SSRF_BLOCKED) "Blocked Stream URL" else "Stream Unavailable",
                message = ssrf.message ?: "Stream could not be loaded.",
                httpStatus = ssrf.upstreamStatus ?: ssrf.httpStatusCode,
                canRetryAlternateHeaders = canRetry,
            )
        }

        val httpResp = findCause<HttpDataSource.InvalidResponseCodeException>(error)
        if (httpResp != null) {
            val status = httpResp.responseCode
            val isDeadHttp = status == 404 || status == 410 || status == 451
            val canRetry = !isDeadHttp && status == 403
            return PlayerErrorState(
                code = "HTTP_$status",
                title = "Stream Unavailable",
                message = "Stream returned HTTP $status. The channel may be offline or geo-restricted.",
                httpStatus = status,
                canRetryAlternateHeaders = canRetry,
            )
        }

        if (findCause<SocketTimeoutException>(error) != null ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        ) {
            return PlayerErrorState(
                code = "UPSTREAM_TIMEOUT",
                title = "Stream Unavailable",
                message = "The stream timed out before responding. Retry or switch channels.",
                canRetryAlternateHeaders = true,
            )
        }

        if (findCause<HttpDataSource.HttpDataSourceException>(error) != null ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        ) {
            return PlayerErrorState(
                code = "NETWORK_ERROR",
                title = "Stream Unavailable",
                message = "Unable to reach this stream. It may be offline or require alternate headers.",
                canRetryAlternateHeaders = true,
            )
        }

        if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
        ) {
            return PlayerErrorState(
                code = "MANIFEST_LOAD_ERROR",
                title = "Stream Unavailable",
                message = "Could not parse the HLS playlist for this channel.",
                canRetryAlternateHeaders = true,
            )
        }

        if (findCause<MediaCodecRenderer.DecoderInitializationException>(error) != null ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
        ) {
            return PlayerErrorState(
                code = "MEDIA_DECODE_ERROR",
                title = "Playback Decode Error",
                message = "This stream format or codec could not be decoded on this device.",
                canRetryAlternateHeaders = false,
            )
        }

        return PlayerErrorState(
            code = error.errorCodeName,
            title = "Stream Unavailable",
            message = error.localizedMessage ?: "Playback interrupted while loading this channel.",
            canRetryAlternateHeaders = false,
        )
    }

    private fun classifyIOException(error: IOException, dataType: Int): PlayerErrorState {
        val ssrf = findCause<SsrfException>(error)
        if (ssrf != null) {
            val canRetry = ssrf.code == SsrfErrorCode.UPSTREAM_TIMEOUT ||
                ssrf.code == SsrfErrorCode.UPSTREAM_NETWORK_ERROR ||
                (ssrf.code == SsrfErrorCode.UPSTREAM_HTTP_ERROR && ssrf.upstreamStatus == 403)
            val code = if (ssrf.code == SsrfErrorCode.UPSTREAM_HTTP_ERROR && ssrf.upstreamStatus != null) {
                "HTTP_${ssrf.upstreamStatus}"
            } else {
                ssrf.code.name
            }
            return PlayerErrorState(
                code = code,
                title = "Stream Unavailable",
                message = ssrf.message ?: "Stream load failed.",
                httpStatus = ssrf.upstreamStatus,
                canRetryAlternateHeaders = canRetry,
            )
        }

        val httpResp = findCause<HttpDataSource.InvalidResponseCodeException>(error)
        if (httpResp != null) {
            val status = httpResp.responseCode
            val canRetry = status == 403
            return PlayerErrorState(
                code = "HTTP_$status",
                title = "Stream Unavailable",
                message = "Stream returned HTTP $status.",
                httpStatus = status,
                canRetryAlternateHeaders = canRetry,
            )
        }

        if (findCause<SocketTimeoutException>(error) != null) {
            return PlayerErrorState(
                code = "UPSTREAM_TIMEOUT",
                title = "Stream Unavailable",
                message = "The stream timed out before responding.",
                canRetryAlternateHeaders = true,
            )
        }

        val code = if (dataType == C.DATA_TYPE_MANIFEST) "MANIFEST_LOAD_ERROR" else "NETWORK_ERROR"
        return PlayerErrorState(
            code = code,
            title = "Stream Unavailable",
            message = error.message ?: "Unable to load stream data.",
            canRetryAlternateHeaders = true,
        )
    }

    private fun isHevcOnlyUnsupported(): Boolean {
        if (observedVideoCodecs.isEmpty()) return false
        var hasHevc = false
        var hasSupportedNonHevc = false
        for (entry in observedVideoCodecs) {
            for (part in entry.split(',')) {
                val codec = part.trim()
                if (codec.isEmpty()) continue
                if (HEVC_CODEC_REGEX.containsMatchIn(codec)) {
                    hasHevc = true
                } else if (VIDEO_CODEC_REGEX.containsMatchIn(codec)) {
                    if (codecSupport.isVideoCodecSupported(codec)) {
                        hasSupportedNonHevc = true
                    }
                }
            }
        }
        return hasHevc && !hasSupportedNonHevc && !codecSupport.isHevcSupported()
    }

    private inline fun <reified T : Throwable> findCause(root: Throwable): T? {
        var cur: Throwable? = root
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is T) return cur
            cur = cur.cause
            depth += 1
        }
        return null
    }

    private fun scheduleSpinnerDelay() {
        if (spinnerDelayJob?.isActive == true || _state.value.showLoadingSpinner) return
        spinnerDelayJob = scope.launch {
            delay(SPINNER_DELAY_MS)
            val status = _state.value.status
            if (status == PlayerStatus.LOADING || status == PlayerStatus.BUFFERING) {
                _state.update { it.copy(showLoadingSpinner = true) }
            }
        }
    }

    private fun cancelSpinnerDelay() {
        spinnerDelayJob?.cancel()
        spinnerDelayJob = null
    }

    private fun armStartupStallWatchdog(loadNonce: Long) {
        if (startupStallJob?.isActive == true || hasRenderedFirstFrame || userPaused) return
        startupStallJob = scope.launch {
            delay(startupStallTimeoutMs)
            if (!released &&
                loadNonce == currentLoadNonce &&
                !hasRenderedFirstFrame &&
                !userPaused &&
                _state.value.status != PlayerStatus.ERROR
            ) {
                handlePlaybackFailure(error = null, forceStallCode = true)
            }
        }
    }

    private fun cancelStartupStallWatchdog() {
        startupStallJob?.cancel()
        startupStallJob = null
    }

    private fun startTimelinePolling() {
        if (timelinePollJob?.isActive == true) return
        timelinePollJob = scope.launch {
            while (!released && exoPlayer.isPlaying) {
                syncTimelineState()
                delay(TIMELINE_POLL_MS)
            }
        }
    }

    private fun stopTimelinePolling() {
        timelinePollJob?.cancel()
        timelinePollJob = null
    }

    private fun syncTimelineState() {
        val isLive = exoPlayer.isCurrentMediaItemLive
        val durationMs = exoPlayer.duration
        val validDuration = durationMs > 0L && durationMs != C.TIME_UNSET
        val isSeekableVod = !isLive && exoPlayer.isCurrentMediaItemSeekable && validDuration && durationMs > 10_000L

        val posSec = (exoPlayer.currentPosition / 1000L).coerceAtLeast(0L)
        val durSec = if (validDuration) (durationMs / 1000L).coerceAtLeast(0L) else 0L
        val bufferedPct = if (validDuration && durationMs > 0L) {
            ((exoPlayer.bufferedPosition.toFloat() / durationMs.toFloat()) * 100f).coerceIn(0f, 100f)
        } else {
            0f
        }

        val liveOffsetMs = exoPlayer.currentLiveOffset
        val behindLive = isLive &&
            exoPlayer.isCurrentMediaItemDynamic &&
            liveOffsetMs != C.TIME_UNSET &&
            liveOffsetMs > BEHIND_LIVE_THRESHOLD_MS

        val videoHeight = exoPlayer.videoSize.height

        val nextPosSec = if (isSeekableVod) posSec else 0L
        val nextDurSec = if (isSeekableVod) durSec else 0L
        val nextBufferedPct = if (isSeekableVod) bufferedPct else 0f

        _state.update { prev ->
            val nextHeight = if (videoHeight > 0 && prev.selectedQualityIndex == -1) videoHeight else prev.activeHeight
            if (prev.isLive == isLive &&
                prev.behindLive == behindLive &&
                prev.isSeekableVod == isSeekableVod &&
                prev.currentPositionSec == nextPosSec &&
                prev.durationSec == nextDurSec &&
                prev.bufferedPct == nextBufferedPct &&
                prev.activeHeight == nextHeight
            ) {
                prev
            } else {
                prev.copy(
                    isLive = isLive,
                    behindLive = behindLive,
                    isSeekableVod = isSeekableVod,
                    currentPositionSec = nextPosSec,
                    durationSec = nextDurSec,
                    bufferedPct = nextBufferedPct,
                    activeHeight = nextHeight,
                )
            }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    @OptIn(UnstableApi::class)
    internal class HlsLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy(DEFAULT_MIN_LOADABLE_RETRY_COUNT) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            if (hasCause<SsrfException>(loadErrorInfo.exception)) {
                return C.TIME_UNSET
            }
            val httpException = findCauseInChain<HttpDataSource.InvalidResponseCodeException>(loadErrorInfo.exception)
            if (httpException != null && httpException.responseCode in NON_RETRYABLE_HTTP_STATUSES) {
                return C.TIME_UNSET
            }
            val defaultDelay = super.getRetryDelayMsFor(loadErrorInfo)
            return if (defaultDelay == C.TIME_UNSET) {
                C.TIME_UNSET
            } else {
                defaultDelay.coerceAtMost(MAX_TRANSIENT_RETRY_DELAY_MS)
            }
        }

        private inline fun <reified T : Throwable> hasCause(root: Throwable): Boolean =
            findCauseInChain<T>(root) != null

        private inline fun <reified T : Throwable> findCauseInChain(root: Throwable): T? {
            var cur: Throwable? = root
            var depth = 0
            while (cur != null && depth < 12) {
                if (cur is T) return cur
                cur = cur.cause
                depth += 1
            }
            return null
        }
    }

    companion object {
        const val MIN_BUFFER_MS = 20_000
        const val MAX_BUFFER_MS = 60_000
        const val BUFFER_FOR_PLAYBACK_MS = 1_500
        const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 4_000
        const val BACK_BUFFER_MS = 10_000

        const val DEFAULT_MIN_LOADABLE_RETRY_COUNT = 3
        const val MAX_TRANSIENT_RETRY_DELAY_MS = 2_500L
        const val LIVE_TARGET_OFFSET_MS = 8_000L
        const val LIVE_MIN_PLAYBACK_SPEED = 0.98f
        const val LIVE_MAX_PLAYBACK_SPEED = 1.02f

        const val SPINNER_DELAY_MS = 400L
        const val STARTUP_STALL_TIMEOUT_MS = 20_000L
        const val TIMELINE_POLL_MS = 500L
        const val BEHIND_LIVE_THRESHOLD_MS = 20_000L
        const val MAX_CONSECUTIVE_EMPTY_LOAD_ERRORS = 4

        const val DEFAULT_PLAYLIST_USER_AGENT = "FreeDish-World-FTA-TV/1.0"
        const val DEFAULT_CLEAN_USER_AGENT = "FreeDishTV-Android/1.0"

        private val NON_RETRYABLE_HTTP_STATUSES = setOf(403, 404, 410, 451)
        private val HEVC_CODEC_REGEX = Regex("^(hvc1|hev1)\\b", RegexOption.IGNORE_CASE)
        private val VIDEO_CODEC_REGEX = Regex("^(avc1|avc3|vp09|vp9|av01)\\b", RegexOption.IGNORE_CASE)

        internal fun configurePreferredTrackParameters(
            builder: DefaultTrackSelector.Parameters.Builder,
        ): DefaultTrackSelector.Parameters.Builder {
            return builder
                .setPreferredAudioMimeTypes(MimeTypes.AUDIO_AAC)
                .setAllowVideoMixedMimeTypeAdaptiveness(true)
                .setAllowAudioMixedMimeTypeAdaptiveness(true)
                .setExceedRendererCapabilitiesIfNecessary(false)
        }
    }
}
