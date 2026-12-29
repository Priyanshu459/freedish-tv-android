package com.freedishtv.android.ui

import android.os.Looper
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoader
import com.freedishtv.android.AppContainer
import com.freedishtv.android.FreeDishApp
import com.freedishtv.android.MainActivity
import com.freedishtv.android.data.catalog.AssetProvider
import com.freedishtv.android.data.catalog.CatalogRepository
import com.freedishtv.android.data.health.StreamHealthChecker
import com.freedishtv.android.data.storage.AppPreferencesStorage
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.CodecSupport
import com.freedishtv.android.domain.model.PlayerStatus
import com.freedishtv.android.domain.model.PlayerUiState
import com.freedishtv.android.domain.model.SsrfPolicy
import com.freedishtv.android.player.PlayerController
import com.freedishtv.android.security.SafeNetworkClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class FullscreenPlayerBindingTest {

    @Rule
    @JvmField
    val composeRule = createEmptyComposeRule()

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private class TrackingPlayerController : PlayerController {
        private val _state = MutableStateFlow(PlayerUiState())
        override val state: StateFlow<PlayerUiState> = _state.asStateFlow()

        var boundPlayerView: PlayerView? = null
            private set

        val bindEvents = CopyOnWriteArrayList<String>()

        override fun loadChannel(
            channel: Channel,
            usePlaylistHeaders: Boolean,
            retryWithAlternateHeaders: Boolean,
        ) {
            _state.value = PlayerUiState(
                status = PlayerStatus.PLAYING,
                isPlaying = true,
                isLive = true,
                activeHeight = 1080,
                selectedQualityIndex = -1,
                selectedSubtitleIndex = -1,
                effectiveUsePlaylistHeaders = usePlaylistHeaders,
            )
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
        override fun seekToSec(positionSec: Long) = Unit
        override fun seekByDeltaSec(deltaSec: Long) = Unit
        override fun seekToLiveEdge() = Unit
        override fun selectQuality(index: Int) = Unit
        override fun selectAudioTrack(id: Int) = Unit
        override fun selectSubtitleTrack(id: Int) = Unit

        override fun bindPlayerView(playerView: PlayerView?) {
            bindEvents.add(if (playerView == null) "bind(null)" else "bind(${System.identityHashCode(playerView)})")
            if (boundPlayerView === playerView) return
            boundPlayerView = playerView
        }

        override fun release() {
            boundPlayerView = null
        }
    }

    private fun realAssetProvider() = AssetProvider { fileName ->
        val candidates = listOf(
            File("src/main/assets/$fileName"),
            File("app/src/main/assets/$fileName"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Missing asset $fileName")
        file.readText(Charsets.UTF_8)
    }

    private fun installTestContainer(): TrackingPlayerController {
        val app = ApplicationProvider.getApplicationContext<FreeDishApp>()
        val client = SafeNetworkClient(policy = SsrfPolicy.Strict)
        val codecSupport = object : CodecSupport {
            override fun isHevcSupported(): Boolean = true
            override fun isVideoCodecSupported(codec: String): Boolean = true
            override fun isAudioCodecSupported(codec: String): Boolean = true
        }
        val repo = CatalogRepository(
            networkClient = client,
            assetProvider = realAssetProvider(),
            disableLiveFetch = true,
        )
        val storage = AppPreferencesStorage(tempFolder.newFolder("fullscreen_prefs"))
        val tracker = TrackingPlayerController()
        val container = AppContainer(
            safeNetworkClient = client,
            codecSupport = codecSupport,
            catalogRepository = repo,
            streamHealthChecker = StreamHealthChecker(client, codecSupport),
            preferencesStorage = storage,
            imageLoader = ImageLoader.Builder(app).build(),
            playerControllerFactory = { tracker },
        )
        app.setTestAppContainer(container)
        return tracker
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForContentDesc(desc: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            composeRule.onAllNodes(hasContentDescription(desc)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    @Config(qualifiers = "w411dp-h915dp-xxhdpi")
    fun enteringAndExitingFullscreenKeepsSamePlayerViewBound() {
        val tracker = installTestContainer()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("DD National HD")
            composeRule.waitForIdle()

            val initialView = tracker.boundPlayerView
            assertNotNull("Expected initial PlayerView to be bound in portrait. Events=${tracker.bindEvents}", initialView)

            // Enter fullscreen
            waitForContentDesc("Enter fullscreen")
            composeRule.onAllNodes(hasContentDescription("Enter fullscreen")).onFirst().performClick()
            waitForContentDesc("Exit fullscreen")
            composeRule.waitForIdle()

            val fullscreenView = tracker.boundPlayerView
            assertNotNull(
                "Expected PlayerView to remain bound after entering fullscreen (black video regression!). Events=${tracker.bindEvents}",
                fullscreenView,
            )
            assertSame(
                "Expected the exact same PlayerView instance to stay bound across fullscreen entry. Events=${tracker.bindEvents}",
                initialView,
                fullscreenView,
            )

            // Exit fullscreen
            composeRule.onAllNodes(hasContentDescription("Exit fullscreen")).onFirst().performClick()
            waitForContentDesc("Enter fullscreen")
            composeRule.waitForIdle()

            val returnedView = tracker.boundPlayerView
            assertNotNull(
                "Expected PlayerView to remain bound after exiting fullscreen. Events=${tracker.bindEvents}",
                returnedView,
            )
            assertSame(
                "Expected the exact same PlayerView instance to stay bound across fullscreen exit. Events=${tracker.bindEvents}",
                initialView,
                returnedView,
            )
        }
    }
}
