package com.freedishtv.android.player

import android.app.Application
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.freedishtv.android.domain.model.SsrfErrorCode
import com.freedishtv.android.domain.model.SsrfException
import android.net.Uri
import java.io.IOException
import com.freedishtv.android.data.catalog.AssetProvider
import com.freedishtv.android.data.catalog.CatalogRepository
import com.freedishtv.android.data.health.StreamHealthChecker
import com.freedishtv.android.data.storage.AppPreferencesStorage
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.ChannelSourceType
import com.freedishtv.android.domain.model.CodecSupport
import com.freedishtv.android.domain.model.MediaTrackOption
import com.freedishtv.android.domain.model.PlayerErrorState
import com.freedishtv.android.domain.model.PlayerStatus
import com.freedishtv.android.domain.model.PlayerUiState
import com.freedishtv.android.domain.model.QualityLevelOption
import com.freedishtv.android.domain.model.SsrfPolicy
import com.freedishtv.android.domain.model.StreamHealthStatus
import com.freedishtv.android.security.SafeNetworkClient
import com.freedishtv.android.ui.state.FreeDishViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PlaybackRecoveryTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private class RecordingFakePlayerController : PlayerController {
        data class LoadCall(
            val channel: Channel,
            val usePlaylistHeaders: Boolean,
            val retryWithAlternateHeaders: Boolean,
        )

        private val _state = MutableStateFlow(PlayerUiState())
        override val state: StateFlow<PlayerUiState> = _state.asStateFlow()

        val loadCalls = CopyOnWriteArrayList<LoadCall>()
        var lastQualitySelected: Int? = null
        var lastAudioSelected: Int? = null
        var lastSubtitleSelected: Int? = null
        var seekLiveCalls: Int = 0
        var lastSeekSec: Long? = null

        override fun loadChannel(
            channel: Channel,
            usePlaylistHeaders: Boolean,
            retryWithAlternateHeaders: Boolean,
        ) {
            loadCalls.add(LoadCall(channel, usePlaylistHeaders, retryWithAlternateHeaders))
            _state.value = PlayerUiState(
                status = PlayerStatus.LOADING,
                selectedQualityIndex = -1,
                selectedAudioIndex = -1,
                selectedSubtitleIndex = -1,
                effectiveUsePlaylistHeaders = usePlaylistHeaders,
            )
        }

        fun emitState(next: PlayerUiState) {
            _state.value = next
        }

        override fun play() {
            _state.update { it.copy(status = PlayerStatus.PLAYING, isPlaying = true) }
        }

        override fun pause() {
            _state.update { it.copy(status = PlayerStatus.READY, isPlaying = false) }
        }

        override fun togglePlayPause() {
            if (_state.value.isPlaying) pause() else play()
        }

        override fun setVolume(volume: Float, muted: Boolean) = Unit

        override fun seekToSec(positionSec: Long) {
            if (_state.value.isSeekableVod) {
                lastSeekSec = positionSec
                _state.update { it.copy(currentPositionSec = positionSec) }
            }
        }

        override fun seekByDeltaSec(deltaSec: Long) = Unit

        override fun seekToLiveEdge() {
            if (_state.value.isLive) {
                seekLiveCalls += 1
                _state.update { it.copy(behindLive = false) }
            }
        }

        override fun selectQuality(index: Int) {
            lastQualitySelected = index
            _state.update { it.copy(selectedQualityIndex = index) }
        }

        override fun selectAudioTrack(id: Int) {
            lastAudioSelected = id
            _state.update { it.copy(selectedAudioIndex = id) }
        }

        override fun selectSubtitleTrack(id: Int) {
            lastSubtitleSelected = id
            _state.update { it.copy(selectedSubtitleIndex = id) }
        }

        override fun bindPlayerView(playerView: PlayerView?) = Unit
        override fun release() = Unit
    }

    private class FakeCodecSupport(
        private val hevcSupported: Boolean,
    ) : CodecSupport {
        override fun isHevcSupported(): Boolean = hevcSupported
        override fun isVideoCodecSupported(codec: String): Boolean {
            return if (codec.startsWith("hvc1", true) || codec.startsWith("hev1", true)) {
                hevcSupported
            } else {
                true
            }
        }
        override fun isAudioCodecSupported(codec: String): Boolean = true
    }

    private val minimalFreedishM3u = """
        #EXTM3U
        #EXTINF:-1 tvg-id="DDNational.in@HD" group-title="Public",DD National (1080p)
        https://example.in/dd-national.m3u8
        #EXTINF:-1 tvg-id="DDNews.in@HD" group-title="News",DD News (1080p)
        https://example.in/dd-news.m3u8
    """.trimIndent()

    private val minimalIntlM3u = """
        #EXTM3U
        #EXTINF:-1 tvg-id="DWEnglish.de@HD" group-title="News",DW English (720p)
        https://example.de/dw.m3u8
    """.trimIndent()

    private fun testAssetProvider() = AssetProvider { fileName ->
        when (fileName) {
            CatalogRepository.ASSET_FREEDISH -> minimalFreedishM3u
            CatalogRepository.ASSET_INTERNATIONAL -> minimalIntlM3u
            else -> ""
        }
    }

    private fun drainUntil(timeoutMs: Long = 10_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(150, TimeUnit.MILLISECONDS)
            if (predicate()) return
            Thread.sleep(15)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun sampleChannel(url: String, ua: String? = "CustomUA/1.0", ref: String? = "https://origin.example.com/"): Channel {
        return Channel(
            id = "test_ch_1",
            name = "Test Channel",
            rawName = "Test Channel",
            url = url,
            categories = listOf("News"),
            country = "India",
            language = "Hindi",
            sourceType = ChannelSourceType.FREEDISH,
            httpUserAgent = ua,
            httpReferrer = ref,
        )
    }

    @Before
    fun setUp() {
        // Keep Main dispatcher untouched when using Robolectric main looper directly in HlsPlayerController tests
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun hlsPlayerControllerBlocksUnsafeUrlsViaSsrfValidatorBeforePlayerLoad() {
        val appContext = ApplicationProvider.getApplicationContext<Application>()
        val fatalErrors = mutableListOf<PlayerErrorState>()
        val controller = HlsPlayerController(
            context = appContext,
            safeNetworkClient = SafeNetworkClient(policy = SsrfPolicy.Strict),
            codecSupport = FakeCodecSupport(hevcSupported = false),
            ssrfPolicy = SsrfPolicy.Strict,
            onFatalChannelError = { _, err -> fatalErrors.add(err) },
        )

        try {
            val blockedUrls = listOf(
                "file:///etc/passwd" to "UNSUPPORTED_SCHEME",
                "content://media/external/video/1" to "UNSUPPORTED_SCHEME",
                "http://127.0.0.1/live.m3u8" to "SSRF_BLOCKED",
                "http://169.254.169.254/latest/meta-data/" to "SSRF_BLOCKED",
                "http://10.0.0.5/internal.m3u8" to "SSRF_BLOCKED",
            )

            for ((url, expectedCode) in blockedUrls) {
                fatalErrors.clear()
                controller.loadChannel(sampleChannel(url), usePlaylistHeaders = true)
                Shadows.shadowOf(Looper.getMainLooper()).idle()

                val st = controller.state.value
                assertEquals(PlayerStatus.ERROR, st.status)
                assertNotNull(st.error)
                assertEquals(expectedCode, st.error!!.code)
                assertFalse("SSRF error must not allow alternate header retry", st.error!!.canRetryAlternateHeaders)
                assertEquals(1, fatalErrors.size)
            }
        } finally {
            controller.release()
        }
    }

    @Test
    fun hlsPlayerControllerAttemptsOneShotHeaderFallbackOn403AndDoesNotRetryOn404() {
        val server = MockWebServer()
        server.start()
        val appContext = ApplicationProvider.getApplicationContext<Application>()
        val controller = HlsPlayerController(
            context = appContext,
            safeNetworkClient = SafeNetworkClient(policy = SsrfPolicy.Test(setOf(server.port))),
            codecSupport = FakeCodecSupport(hevcSupported = true),
            ssrfPolicy = SsrfPolicy.Test(setOf(server.port)),
        )

        try {
            val requestedHeaders = CopyOnWriteArrayList<Pair<String?, String?>>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requestedHeaders.add(request.getHeader("User-Agent") to request.getHeader("Referer"))
                    return when (request.path) {
                        "/forbidden.m3u8" -> MockResponse().setResponseCode(403).setBody("Forbidden")
                        "/notfound.m3u8" -> MockResponse().setResponseCode(404).setBody("Not Found")
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }

            // 403 triggers 1st attempt with Playlist Headers, then automatic one-shot fallback with Clean Headers
            controller.loadChannel(
                sampleChannel(
                    url = "http://127.0.0.1:${server.port}/forbidden.m3u8",
                    ua = "PlaylistUA/9.9",
                    ref = "https://broadcaster.example.com/live",
                ),
                usePlaylistHeaders = true,
                retryWithAlternateHeaders = true,
            )

            drainUntil(timeoutMs = 10_000L) {
                controller.state.value.status == PlayerStatus.ERROR && requestedHeaders.size >= 2
            }

            val err403 = controller.state.value.error
            assertNotNull(err403)
            assertEquals("HTTP_403", err403!!.code)
            assertTrue("HTTP 403 error should expose Switch Routing", err403.canRetryAlternateHeaders)
            assertFalse(
                "effectiveUsePlaylistHeaders must reflect auto-fallback to Clean Headers",
                controller.state.value.effectiveUsePlaylistHeaders,
            )
            assertTrue("Expected initial + one-shot fallback requests, got ${requestedHeaders.size}", requestedHeaders.size >= 2)
            assertEquals("PlaylistUA/9.9", requestedHeaders.first().first)
            assertEquals("https://broadcaster.example.com/live", requestedHeaders.first().second)
            assertTrue(
                "Expected clean-header fallback attempt after 403",
                requestedHeaders.any {
                    it.first == HlsPlayerController.DEFAULT_CLEAN_USER_AGENT && it.second == null
                },
            )

            // Retry Stream (loadChannel force-reload) resets auto-fallback and tries again
            requestedHeaders.clear()
            controller.loadChannel(
                sampleChannel(
                    url = "http://127.0.0.1:${server.port}/forbidden.m3u8",
                    ua = "PlaylistUA/9.9",
                    ref = "https://broadcaster.example.com/live",
                ),
                usePlaylistHeaders = true,
                retryWithAlternateHeaders = true,
            )
            drainUntil(timeoutMs = 10_000L) {
                controller.state.value.status == PlayerStatus.ERROR && requestedHeaders.size >= 2
            }
            assertTrue(
                "Retry must re-run both playlist and clean header fallback attempts",
                requestedHeaders.any { it.first == "PlaylistUA/9.9" } &&
                    requestedHeaders.any { it.first == HlsPlayerController.DEFAULT_CLEAN_USER_AGENT },
            )

            // 404 is dead and must NOT trigger automatic alternate-header retry
            requestedHeaders.clear()
            controller.loadChannel(
                sampleChannel(url = "http://127.0.0.1:${server.port}/notfound.m3u8"),
                usePlaylistHeaders = true,
                retryWithAlternateHeaders = true,
            )
            drainUntil(timeoutMs = 10_000L) {
                controller.state.value.status == PlayerStatus.ERROR
            }
            val err404 = controller.state.value.error
            assertNotNull(err404)
            assertEquals("HTTP_404", err404!!.code)
            assertFalse("HTTP 404 must not enable alternate header retry", err404.canRetryAlternateHeaders)
            assertTrue(
                "HTTP 404 must not switch to clean headers",
                requestedHeaders.none { it.first == HlsPlayerController.DEFAULT_CLEAN_USER_AGENT },
            )
        } finally {
            controller.release()
            server.shutdown()
        }
    }

    @Test
    fun viewModelSwitchRoutingEnrichesHevcErrorAndHandlesNavigationAndTrackSelection() {
        val server = MockWebServer()
        server.start()
        val testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)

        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return when (request.path) {
                        "/hevc-stream.m3u8" -> MockResponse()
                            .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                            .setBody(
                                """
                                #EXTM3U
                                #EXT-X-STREAM-INF:BANDWIDTH=4500000,CODECS="hvc1.1.4.L120.90,mp4a.40.2"
                                hevc.m3u8
                                """.trimIndent(),
                            )
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }

            val client = SafeNetworkClient(policy = SsrfPolicy.Test(setOf(server.port)))
            val hevcHealthChecker = StreamHealthChecker(
                networkClient = client,
                codecSupport = FakeCodecSupport(hevcSupported = false),
            )
            val repo = CatalogRepository(
                networkClient = client,
                assetProvider = testAssetProvider(),
                disableLiveFetch = true,
            )
            val storage = AppPreferencesStorage(tempFolder.newFolder("vm_prefs"))
            val fakePlayer = RecordingFakePlayerController()

            val vm = FreeDishViewModel(
                catalogRepository = repo,
                streamHealthChecker = hevcHealthChecker,
                preferencesStorage = storage,
                playerController = fakePlayer,
            )
            testDispatcher.scheduler.advanceUntilIdle()
            val initDeadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < initDeadline && vm.uiState.value.allChannels.size < 3) {
                testDispatcher.scheduler.advanceUntilIdle()
                Thread.sleep(20)
            }

            assertTrue(vm.uiState.value.allChannels.size >= 3)
            val firstChannel = vm.uiState.value.activeChannel!!
            assertEquals("DD National", firstChannel.name)

            // Switch Routing flips !effectiveUsePlaylistHeaders (so after auto-fallback to false, it flips back to true)
            assertTrue(vm.uiState.value.playerPrefs.usePlaylistHeaders)
            val beforeCalls = fakePlayer.loadCalls.size
            vm.toggleUsePlaylistHeaders()
            testDispatcher.scheduler.advanceUntilIdle()
            assertFalse(vm.uiState.value.playerPrefs.usePlaylistHeaders)
            assertEquals(beforeCalls + 1, fakePlayer.loadCalls.size)
            assertFalse(fakePlayer.loadCalls.last().usePlaylistHeaders)

            // Simulate auto-fallback having flipped effectiveUsePlaylistHeaders to true while prefs was false
            fakePlayer.emitState(
                PlayerUiState(
                    status = PlayerStatus.ERROR,
                    effectiveUsePlaylistHeaders = true,
                    error = PlayerErrorState(
                        code = "HTTP_403",
                        title = "Stream Unavailable",
                        message = "Forbidden",
                        httpStatus = 403,
                        canRetryAlternateHeaders = true,
                    ),
                ),
            )
            testDispatcher.scheduler.advanceUntilIdle()
            vm.toggleUsePlaylistHeaders()
            testDispatcher.scheduler.advanceUntilIdle()
            assertFalse(
                "Switch Routing must flip !effectiveUsePlaylistHeaders (false) instead of retrying true",
                vm.uiState.value.playerPrefs.usePlaylistHeaders,
            )
            assertFalse(fakePlayer.loadCalls.last().usePlaylistHeaders)

            // Reset back to true before next assertions
            vm.toggleUsePlaylistHeaders()
            testDispatcher.scheduler.advanceUntilIdle()
            assertTrue(vm.uiState.value.playerPrefs.usePlaylistHeaders)

            // Fatal error on an HEVC-only stream invokes StreamHealthChecker and populates healthOverrideError
            val hevcChannel = Channel(
                id = "hevc_test",
                name = "HEVC Test",
                rawName = "HEVC Test",
                url = "http://127.0.0.1:${server.port}/hevc-stream.m3u8",
                categories = listOf("General"),
                country = "India",
                language = "Hindi",
                sourceType = ChannelSourceType.IMPORTED,
            )
            vm.selectChannel(hevcChannel)
            testDispatcher.scheduler.advanceUntilIdle()

            fakePlayer.emitState(
                PlayerUiState(
                    status = PlayerStatus.ERROR,
                    error = PlayerErrorState(
                        code = "MEDIA_DECODE_ERROR",
                        title = "Playback Decode Error",
                        message = "Decode failed",
                        canRetryAlternateHeaders = false,
                    ),
                ),
            )
            testDispatcher.scheduler.advanceUntilIdle()
            // Wait for StreamHealthChecker HTTP probe on Dispatchers.IO
            val deadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < deadline && vm.uiState.value.healthOverrideError == null) {
                testDispatcher.scheduler.advanceUntilIdle()
                Thread.sleep(25)
            }

            assertEquals(
                StreamHealthStatus.HEVC_ONLY,
                vm.uiState.value.streamHealthByUrl[hevcChannel.url],
            )
            assertEquals("CODEC_HEVC_UNSUPPORTED", vm.uiState.value.healthOverrideError?.code)
            assertFalse(vm.uiState.value.healthOverrideError!!.canRetryAlternateHeaders)

            // Next & Previous channel navigation
            vm.selectChannel(vm.uiState.value.filteredChannels[0])
            testDispatcher.scheduler.advanceUntilIdle()
            val ch0 = vm.uiState.value.activeChannel!!
            vm.selectNextChannel()
            testDispatcher.scheduler.advanceUntilIdle()
            val ch1 = vm.uiState.value.activeChannel!!
            assertFalse(ch0.id == ch1.id)
            vm.selectPrevChannel()
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(ch0.id, vm.uiState.value.activeChannel?.id)

            // Quality, audio, and CC track selection (CC starts Off = -1)
            fakePlayer.emitState(
                PlayerUiState(
                    status = PlayerStatus.PLAYING,
                    isPlaying = true,
                    isLive = true,
                    behindLive = true,
                    isSeekableVod = false,
                    qualityOptions = listOf(
                        QualityLevelOption(-1, "Auto (ABR)", 0, 0),
                        QualityLevelOption(0, "1080p", 1080, 3_000_000),
                    ),
                    selectedQualityIndex = -1,
                    audioTracks = listOf(
                        MediaTrackOption(0, "Hindi", "hi"),
                        MediaTrackOption(1, "English", "en"),
                    ),
                    selectedAudioIndex = 0,
                    subtitleTracks = listOf(MediaTrackOption(0, "English CC", "en")),
                    selectedSubtitleIndex = -1,
                ),
            )
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(-1, vm.playerState.value.selectedSubtitleIndex)
            vm.toggleCaptionsShortcut()
            assertEquals(0, vm.playerState.value.selectedSubtitleIndex)
            vm.toggleCaptionsShortcut()
            assertEquals(-1, vm.playerState.value.selectedSubtitleIndex)

            vm.selectQuality(0)
            assertEquals(0, fakePlayer.lastQualitySelected)
            vm.selectAudioTrack(1)
            assertEquals(1, fakePlayer.lastAudioSelected)
            vm.seekToLiveEdge()
            assertEquals(1, fakePlayer.seekLiveCalls)

            // VOD vs Live seekability check
            assertFalse(!vm.playerState.value.isLive && vm.playerState.value.isSeekableVod)
            fakePlayer.emitState(
                PlayerUiState(
                    status = PlayerStatus.PLAYING,
                    isPlaying = true,
                    isLive = false,
                    isSeekableVod = true,
                    durationSec = 120L,
                ),
            )
            assertTrue(!vm.playerState.value.isLive && vm.playerState.value.isSeekableVod)
            vm.seekToSec(45L)
            assertEquals(45L, fakePlayer.lastSeekSec)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun hlsPlayerControllerExposesTunedBufferConstantsAndRetryPolicy() {
        assertEquals(20_000, HlsPlayerController.MIN_BUFFER_MS)
        assertEquals(60_000, HlsPlayerController.MAX_BUFFER_MS)
        assertEquals(1_500, HlsPlayerController.BUFFER_FOR_PLAYBACK_MS)
        assertEquals(4_000, HlsPlayerController.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
        assertEquals(10_000, HlsPlayerController.BACK_BUFFER_MS)

        val policy = HlsPlayerController.HlsLoadErrorHandlingPolicy()
        assertEquals(3, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))

        fun loadError(ex: IOException): LoadErrorHandlingPolicy.LoadErrorInfo {
            val dataSpec = DataSpec(Uri.parse("https://example.com/seg.ts"))
            val loadEvent = LoadEventInfo(1L, dataSpec, 0L)
            val mediaData = MediaLoadData(C.DATA_TYPE_MEDIA)
            return LoadErrorHandlingPolicy.LoadErrorInfo(loadEvent, mediaData, ex, 1)
        }

        val ssrfEx = SsrfException(SsrfErrorCode.SSRF_BLOCKED, 403, "Blocked")
        assertEquals(C.TIME_UNSET, policy.getRetryDelayMsFor(loadError(ssrfEx)))

        for (code in listOf(403, 404, 410, 451)) {
            val httpEx = HttpDataSource.InvalidResponseCodeException(
                code,
                "HTTP $code",
                null,
                emptyMap(),
                DataSpec(Uri.parse("https://example.com/seg.ts")),
                ByteArray(0),
            )
            assertEquals("HTTP $code must not retry", C.TIME_UNSET, policy.getRetryDelayMsFor(loadError(httpEx)))
        }

        val transient503 = HttpDataSource.InvalidResponseCodeException(
            503,
            "Service Unavailable",
            null,
            emptyMap(),
            DataSpec(Uri.parse("https://example.com/seg.ts")),
            ByteArray(0),
        )
        val delay503 = policy.getRetryDelayMsFor(loadError(transient503))
        assertTrue("Expected bounded retry for HTTP 503, got $delay503", delay503 in 0L..2_500L)

        val transientIo = IOException("Connection reset")
        val delayIo = policy.getRetryDelayMsFor(loadError(transientIo))
        assertTrue("Expected bounded retry for transient IOException, got $delayIo", delayIo in 0L..2_500L)
    }

    @Test
    fun hlsPlayerControllerPrefersAacAudioAndAdaptiveTrackConstraints() {
        val appContext = ApplicationProvider.getApplicationContext<Application>()
        val baseBuilder = DefaultTrackSelector.Parameters.Builder(appContext)
        val configured = HlsPlayerController.configurePreferredTrackParameters(baseBuilder).build()
        assertEquals(listOf(MimeTypes.AUDIO_AAC), configured.preferredAudioMimeTypes)
        assertTrue(configured.allowVideoMixedMimeTypeAdaptiveness)
        assertTrue(configured.allowAudioMixedMimeTypeAdaptiveness)
        assertFalse(configured.exceedRendererCapabilitiesIfNecessary)
    }

    @Test
    fun startupStallWatchdogFiresAfterTimeoutAndRespectsExplicitPause() {
        val server = MockWebServer()
        server.start()
        val appContext = ApplicationProvider.getApplicationContext<Application>()
        val controller = HlsPlayerController(
            context = appContext,
            safeNetworkClient = SafeNetworkClient(policy = SsrfPolicy.Test(setOf(server.port))),
            codecSupport = FakeCodecSupport(hevcSupported = true),
            ssrfPolicy = SsrfPolicy.Test(setOf(server.port)),
            startupStallTimeoutMs = 250L,
        )

        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBodyDelay(5, TimeUnit.SECONDS)
                        .setBody("#EXTM3U\n#EXTINF:4.0,\nseg0.ts\n")
                }
            }

            controller.loadChannel(
                sampleChannel("http://127.0.0.1:${server.port}/slow.m3u8"),
                usePlaylistHeaders = true,
            )
            drainUntil(timeoutMs = 2_000L) {
                controller.state.value.status == PlayerStatus.ERROR
            }
            assertEquals("STREAM_STALLED", controller.state.value.error?.code)

            // Explicit pause cancels the watchdog and prevents STREAM_STALLED
            controller.loadChannel(
                sampleChannel("http://127.0.0.1:${server.port}/slow.m3u8"),
                usePlaylistHeaders = true,
            )
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            controller.pause()
            drainUntil(timeoutMs = 600L) { false }
            assertFalse(
                "Watchdog must not fire STREAM_STALLED after explicit pause()",
                controller.state.value.error?.code == "STREAM_STALLED",
            )
        } finally {
            controller.release()
            server.shutdown()
        }
    }

    @Test
    fun viewModelDeduplicatesSameUrlAndRunsHeaderAwareHealthCheck() {
        val server = MockWebServer()
        server.start()
        val testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)

        try {
            val capturedUa = CopyOnWriteArrayList<String?>()
            val capturedRef = CopyOnWriteArrayList<String?>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    capturedUa.add(request.getHeader("User-Agent"))
                    capturedRef.add(request.getHeader("Referer"))
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody("#EXTM3U\n#EXTINF:4.0,\nseg0.ts\n")
                }
            }

            val streamUrl = "http://127.0.0.1:${server.port}/live.m3u8"
            val fallbackChannel = Channel(
                id = "fallback_1",
                name = "DD News",
                rawName = "DD News",
                url = streamUrl,
                categories = listOf("News"),
                country = "India",
                language = "Hindi",
                sourceType = ChannelSourceType.FREEDISH,
                httpUserAgent = "HealthProbeUA/2.0",
                httpReferrer = "https://broadcaster.example.org/watch",
            )
            val liveReplacedChannel = fallbackChannel.copy(id = "live_999")

            val client = SafeNetworkClient(policy = SsrfPolicy.Test(setOf(server.port)))
            val repo = CatalogRepository(
                networkClient = client,
                assetProvider = AssetProvider { fileName ->
                    when (fileName) {
                        CatalogRepository.ASSET_FREEDISH ->
                            "#EXTM3U\n#EXTINF:-1 tvg-id=\"fallback_1\" group-title=\"News\",DD News\n$streamUrl\n"
                        else -> "#EXTM3U\n"
                    }
                },
                disableLiveFetch = true,
            )
            val storage = AppPreferencesStorage(tempFolder.newFolder("vm_health_prefs"))
            val fakePlayer = RecordingFakePlayerController()
            val vm = FreeDishViewModel(
                catalogRepository = repo,
                streamHealthChecker = StreamHealthChecker(client, FakeCodecSupport(hevcSupported = true)),
                preferencesStorage = storage,
                playerController = fakePlayer,
            )

            val initDeadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < initDeadline &&
                (vm.uiState.value.isLoadingCatalog || vm.uiState.value.allChannels.isEmpty())
            ) {
                testDispatcher.scheduler.advanceUntilIdle()
                Thread.sleep(20)
            }
            assertFalse(vm.uiState.value.isLoadingCatalog)

            vm.selectChannel(fallbackChannel)
            testDispatcher.scheduler.advanceUntilIdle()
            val loadCountAfterFirst = fakePlayer.loadCalls.size

            // Selecting a different channel ID with identical URL + headers must NOT double-load
            vm.selectChannel(liveReplacedChannel)
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(loadCountAfterFirst, fakePlayer.loadCalls.size)

            // Header-aware Health Check populates activeHealthSummary and sends channel UA/Referer
            vm.checkActiveChannelHealth()
            val checkDeadline = System.currentTimeMillis() + 3_000L
            while (System.currentTimeMillis() < checkDeadline && vm.uiState.value.activeHealthSummary == null) {
                testDispatcher.scheduler.advanceUntilIdle()
                Thread.sleep(20)
            }
            assertEquals("OK", vm.uiState.value.activeHealthSummary)
            assertTrue(
                "Expected Health Check to send channel User-Agent, saw $capturedUa",
                capturedUa.any { it == "HealthProbeUA/2.0" },
            )
            assertTrue(
                "Expected Health Check to send channel Referer, saw $capturedRef",
                capturedRef.any { it == "https://broadcaster.example.org/watch" },
            )

            // Switching to a different URL clears activeHealthSummary
            val otherChannel = liveReplacedChannel.copy(
                id = "other_2",
                name = "Other Channel",
                url = "http://127.0.0.1:${server.port}/other.m3u8",
            )
            vm.selectChannel(otherChannel)
            testDispatcher.scheduler.advanceUntilIdle()
            assertNull(vm.uiState.value.activeHealthSummary)
        } finally {
            server.shutdown()
        }
    }
}
