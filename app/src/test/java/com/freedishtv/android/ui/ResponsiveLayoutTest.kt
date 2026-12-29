package com.freedishtv.android.ui

import android.os.Looper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class ResponsiveLayoutTest {

    @Rule
    @JvmField
    val composeRule = createEmptyComposeRule()

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private class FakePlayerController : PlayerController {
        private val _state = MutableStateFlow(PlayerUiState())
        override val state: StateFlow<PlayerUiState> = _state.asStateFlow()

        override fun loadChannel(
            channel: Channel,
            usePlaylistHeaders: Boolean,
            retryWithAlternateHeaders: Boolean,
        ) {
            _state.value = PlayerUiState(
                status = PlayerStatus.PLAYING,
                isPlaying = true,
                isLive = true,
                activeHeight = 720,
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
        override fun bindPlayerView(playerView: PlayerView?) = Unit
        override fun release() = Unit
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

    private fun installTestContainer() {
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
        val storage = AppPreferencesStorage(tempFolder.newFolder("responsive_prefs"))
        val container = AppContainer(
            safeNetworkClient = client,
            codecSupport = codecSupport,
            catalogRepository = repo,
            streamHealthChecker = StreamHealthChecker(client, codecSupport),
            preferencesStorage = storage,
            imageLoader = ImageLoader.Builder(app).build(),
            playerControllerFactory = { FakePlayerController() },
        )
        app.setTestAppContainer(container)
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    @Config(qualifiers = "w921dp-h428dp-land-hdpi")
    fun wideShortLandscapeShowsTwoPaneHeaderPlayerAndGuideAfterExitingFullscreen() {
        installTestContainer()
        ActivityScenario.launch(MainActivity::class.java).use {
            // In landscape the app starts fullscreen; exit fullscreen to inspect the non-fullscreen layout
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
                composeRule
                    .onAllNodes(hasContentDescription("Exit fullscreen"))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.onAllNodes(hasContentDescription("Exit fullscreen")).onFirst().performClick()

            waitForText("FreeDish TV")
            waitForText("Channels")
            waitForText("DD News HD")

            composeRule.onNodeWithText("FreeDish TV").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Pause").assertIsDisplayed()
            composeRule.onNodeWithText("Channels").assertIsDisplayed()
            composeRule.onNodeWithText("DD News HD").assertIsDisplayed()

            // Verify side-by-side two-pane placement: guide "Channels" sits to the right of player "Pause"
            val pauseBounds = composeRule.onNodeWithContentDescription("Pause").getUnclippedBoundsInRoot()
            val channelsBounds = composeRule.onNodeWithText("Channels").getUnclippedBoundsInRoot()
            assertTrue(
                "Expected two-pane layout with Channels (${channelsBounds.left}) right of Pause (${pauseBounds.right})",
                channelsBounds.left >= pauseBounds.right,
            )
            assertTrue(
                "Expected Channels header inside 428dp window height, got ${channelsBounds.bottom}",
                channelsBounds.bottom.value <= 428f,
            )
        }
    }

    @Test
    @Config(qualifiers = "w380dp-h667dp-port-hdpi")
    fun narrowPortraitShowsUnclippedSubtitleAndVisibleChannelRows() {
        installTestContainer()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("FreeDish TV")
            waitForText("Live World & FTA")
            waitForText("Channels")
            waitForText("DD News HD")

            val subtitleNode = composeRule.onNodeWithText("Live World & FTA")
            subtitleNode.assertIsDisplayed()
            val subtitleBounds = subtitleNode.getUnclippedBoundsInRoot()
            val importBounds = composeRule.onNodeWithText("Import M3U").getUnclippedBoundsInRoot()

            assertTrue(
                "Expected subtitle width > 0dp, got ${subtitleBounds.width}",
                subtitleBounds.width.value > 0f,
            )
            // On narrow 380dp portrait, subtitle must sit on its own row below Import M3U (never squeezed beside it)
            assertTrue(
                "Expected subtitle top (${subtitleBounds.top}) >= Import M3U bottom (${importBounds.bottom})",
                subtitleBounds.top >= importBounds.bottom,
            )

            // Verify at least one channel row below the guide header is visible inside 667dp height
            val rowBounds = composeRule.onNodeWithText("DD News HD").getUnclippedBoundsInRoot()
            assertTrue(
                "Expected DD News HD row visible inside 667dp height, got bottom=${rowBounds.bottom}",
                rowBounds.bottom.value <= 667f,
            )
        }
    }
}
