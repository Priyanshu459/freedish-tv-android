package com.freedishtv.android.ui

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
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
import com.freedishtv.android.domain.model.ImportedPlaylist
import com.freedishtv.android.domain.model.PlayerErrorState
import com.freedishtv.android.domain.model.PlayerStatus
import com.freedishtv.android.domain.model.PlayerUiState
import com.freedishtv.android.domain.model.PlaylistSourceKind
import com.freedishtv.android.domain.model.SsrfPolicy
import com.freedishtv.android.player.PlayerController
import com.freedishtv.android.security.SafeNetworkClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
@Config(qualifiers = "w411dp-h915dp-xxhdpi")
class FreeDishUiFlowTest {

    @Rule
    @JvmField
    val composeRule = createEmptyComposeRule()

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private class FakePlayerController : PlayerController {
        data class LoadInvocation(
            val channel: Channel,
            val usePlaylistHeaders: Boolean,
        )

        private val _state = MutableStateFlow(PlayerUiState())
        override val state: StateFlow<PlayerUiState> = _state.asStateFlow()

        val loadInvocations = CopyOnWriteArrayList<LoadInvocation>()
        var lastMuted: Boolean = false

        override fun loadChannel(
            channel: Channel,
            usePlaylistHeaders: Boolean,
            retryWithAlternateHeaders: Boolean,
        ) {
            loadInvocations.add(LoadInvocation(channel, usePlaylistHeaders))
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

        fun emitError(
            error: PlayerErrorState,
            effectiveUsePlaylistHeaders: Boolean = _state.value.effectiveUsePlaylistHeaders,
        ) {
            _state.update {
                it.copy(
                    status = PlayerStatus.ERROR,
                    isPlaying = false,
                    effectiveUsePlaylistHeaders = effectiveUsePlaylistHeaders,
                    error = error,
                )
            }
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

        override fun setVolume(volume: Float, muted: Boolean) {
            lastMuted = muted
        }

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

    private fun installTestContainer(
        storageDir: File = tempFolder.newFolder("ui_prefs"),
        fakePlayer: FakePlayerController = FakePlayerController(),
    ): Triple<AppPreferencesStorage, FakePlayerController, File> {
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
        val storage = AppPreferencesStorage(storageDir)
        val container = AppContainer(
            safeNetworkClient = client,
            codecSupport = codecSupport,
            catalogRepository = repo,
            streamHealthChecker = StreamHealthChecker(client, codecSupport),
            preferencesStorage = storage,
            imageLoader = ImageLoader.Builder(app).build(),
            playerControllerFactory = { fakePlayer },
        )
        app.setTestAppContainer(container)
        return Triple(storage, fakePlayer, storageDir)
    }

    private fun waitUntilWithClock(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = timeoutMs) {
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            predicate()
        }
    }

    private fun waitForText(text: String, substring: Boolean = false) {
        waitUntilWithClock {
            composeRule
                .onAllNodesWithText(text, substring = substring)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    @Test
    fun launchShowsBrandScopeTabsControlsAndChannelGuide() {
        val (_, fakePlayer, _) = installTestContainer()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("DD National HD")

            composeRule.onNodeWithText("FreeDish TV").assertIsDisplayed()
            composeRule.onNodeWithText("All").assertIsDisplayed()
            composeRule.onNodeWithText("Indian Free Dish").assertIsDisplayed()
            composeRule.onNodeWithText("International").assertIsDisplayed()
            composeRule.onNodeWithText("Favorites").assertIsDisplayed()
            composeRule.onNodeWithText("Imported").assertIsDisplayed()
            composeRule.onNodeWithText("Channels").assertIsDisplayed()
            composeRule.onNodeWithText("Pin favorites").assertIsDisplayed()

            composeRule.onNodeWithContentDescription("Pause").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Mute").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Enter fullscreen").assertIsDisplayed()
            assertTrue(fakePlayer.loadInvocations.isNotEmpty())
        }
    }

    @Test
    fun searchAndTypoRecommendationsLoadSelectedChannelIntoPlayer() {
        val (_, fakePlayer, _) = installTestContainer()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("DD National HD")

            // Direct fuzzy search
            val searchField = composeRule.onAllNodes(hasSetTextAction()).onFirst()
            searchField.performClick()
            searchField.performTextReplacement("DW English")

            waitUntilWithClock {
                composeRule
                    .onAllNodes(hasText("DW English").and(hasSetTextAction().not()))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule
                .onAllNodes(hasText("DW English").and(hasSetTextAction().not()))
                .onFirst()
                .performClick()
            waitUntilWithClock {
                fakePlayer.loadInvocations.any { it.channel.name == "DW English" }
            }

            // Typo recommendation ("DD Nwes" -> suggestions popover shows Related + DD News HD)
            searchField.performClick()
            searchField.performTextReplacement("DD Nwes")
            waitForText("Related")
            waitForText("DD News", substring = true)
        }
    }

    @Test
    fun favoritesAndPinFavoritesPersistAcrossStorage() {
        val (storage, _, storageDir) = installTestContainer()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("DD News HD")

            // Favorite DD News HD
            composeRule.onNodeWithContentDescription("Add DD News HD to favorites").performClick()
            waitUntilWithClock {
                storage.loadFavorites().isNotEmpty()
            }

            // Toggle Pin favorites (DD News HD moves ahead of DD National HD)
            composeRule.onNodeWithText("Pin favorites").performClick()
            waitUntilWithClock {
                storage.loadPlayerPrefs().pinFavorites
            }

            // Switch to Favorites tab shows DD News HD
            composeRule.onNodeWithText("Favorites").performClick()
            waitForText("DD News HD")

            // Reload from same directory verifies persistence
            val reloaded = AppPreferencesStorage(storageDir)
            assertTrue(reloaded.loadPlayerPrefs().pinFavorites)
            assertEquals(1, reloaded.loadFavorites().size)
        }
    }

    @Test
    fun m3uImportPasteEditRemoveAnd25PlaylistCapWorkEndToEnd() {
        val (storage, _, _) = installTestContainer()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("DD National HD")

            // Open Import M3U sheet and let ModalBottomSheet animation settle
            composeRule.onNodeWithText("Import M3U").performClick()
            waitForText("Import & Manage M3U Playlists")
            composeRule.mainClock.advanceTimeBy(500L)
            composeRule.waitForIdle()

            // Switch to Paste / File tab and wait for its content to appear
            composeRule.onNodeWithText("Paste / File").performSemanticsAction(SemanticsActions.OnClick)
            waitForText("Import M3U Content")

            composeRule.onNodeWithText("Playlist Name (optional)").performTextReplacement("Studio Custom")
            composeRule.onNodeWithText("M3U Playlist Content").performTextReplacement(
                "#EXTM3U\n#EXTINF:-1 group-title=\"News\",My Studio Live\nhttps://cdn.example.com/studio.m3u8\n",
            )
            composeRule.onNodeWithText("Import M3U Content").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

            // Automatically switches to Imported scope and displays imported channel
            waitUntilWithClock { storage.loadPlaylists().size == 1 }
            waitForText("My Studio Live")

            // Re-open Import sheet to Edit and Remove
            composeRule.onNodeWithText("Import M3U").performClick()
            waitForText("Saved Imported Playlists (1/25)")

            composeRule.onNodeWithText("Edit").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            waitForText("Save Changes")
            composeRule.onNodeWithText("Playlist Name").performScrollTo().performTextReplacement("Studio Edited")
            composeRule.onNodeWithText("Save Changes").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

            waitForText("Studio Edited")
            assertEquals("Studio Edited", storage.loadPlaylists().first().name)

            composeRule.onNodeWithText("Remove").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            waitForText("Saved Imported Playlists (0/25)")
            assertTrue(storage.loadPlaylists().isEmpty())

            // Pre-seed 25 playlists via storage, then re-open sheet and verify 26th import shows cap error
            for (i in 1..25) {
                storage.upsertPlaylist(
                    ImportedPlaylist(
                        id = "seed-$i",
                        name = "Seed $i",
                        sourceKind = PlaylistSourceKind.TEXT,
                        rawContent = "#EXTM3U\n#EXTINF:-1,Seed Ch $i\nhttps://example.com/s$i.m3u8\n",
                        channelCount = 1,
                        updatedAt = "2026-12-29T00:00:00Z",
                    ),
                )
            }
            composeRule.onNodeWithContentDescription("Close import sheet").performSemanticsAction(SemanticsActions.OnClick)
            composeRule.mainClock.advanceTimeBy(500L)
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Import M3U").performClick()
            waitForText("Import & Manage M3U Playlists")
            composeRule.mainClock.advanceTimeBy(500L)
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Paste / File").performSemanticsAction(SemanticsActions.OnClick)
            waitForText("Import M3U Content")

            composeRule.onNodeWithText("M3U Playlist Content").performTextReplacement(
                "#EXTM3U\n#EXTINF:-1,Over Cap Channel\nhttps://cdn.example.com/cap.m3u8\n",
            )
            composeRule.onNodeWithText("Import M3U Content").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)

            waitForText("Maximum of 25 saved playlists reached", substring = true)
        }
    }

    @Test
    fun playerControlsAndErrorRecoveryOverlayTriggerExpectedActions() {
        val (storage, fakePlayer, _) = installTestContainer()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("DD National HD")

            // Play / Pause and Mute
            composeRule.onNodeWithContentDescription("Pause").performClick()
            composeRule.onNodeWithContentDescription("Play").assertIsDisplayed()
            composeRule.onNodeWithContentDescription("Play").performClick()
            composeRule.onNodeWithContentDescription("Pause").assertIsDisplayed()

            composeRule.onNodeWithContentDescription("Mute").performClick()
            assertTrue(fakePlayer.lastMuted)
            assertTrue(storage.loadPlayerPrefs().muted)

            // Next / Previous channel
            val initialChannel = fakePlayer.loadInvocations.last().channel
            composeRule.onNodeWithContentDescription("Next channel").performClick()
            waitUntilWithClock {
                fakePlayer.loadInvocations.last().channel.id != initialChannel.id
            }

            // Emit recoverable HTTP 403 error and verify Switch Routing toggles !effectiveUsePlaylistHeaders
            fakePlayer.emitError(
                error = PlayerErrorState(
                    code = "HTTP_403",
                    title = "Stream Unavailable",
                    message = "Stream returned HTTP 403.",
                    httpStatus = 403,
                    canRetryAlternateHeaders = true,
                ),
                effectiveUsePlaylistHeaders = true,
            )
            waitForText("HTTP_403")
            composeRule.onNodeWithText("Retry Stream").assertIsDisplayed()
            composeRule.onNodeWithText("Copy Stream URL").assertIsDisplayed()
            composeRule.onNodeWithText("Next Channel").assertIsDisplayed()
            composeRule.onNodeWithText("Switch Routing (Clean)").performClick()

            waitUntilWithClock {
                !storage.loadPlayerPrefs().usePlaylistHeaders &&
                    fakePlayer.loadInvocations.last().usePlaylistHeaders.not()
            }
            assertFalse(storage.loadPlayerPrefs().usePlaylistHeaders)

            // When auto-fallback already tried Playlist (true) while prefs is false, Switch Routing offers Clean (false)
            // and when auto-fallback already tried Clean (false) while prefs is true, Switch Routing offers Playlist (true)
            fakePlayer.emitError(
                error = PlayerErrorState(
                    code = "HTTP_403",
                    title = "Stream Unavailable",
                    message = "Stream returned HTTP 403.",
                    httpStatus = 403,
                    canRetryAlternateHeaders = true,
                ),
                effectiveUsePlaylistHeaders = false,
            )
            waitForText("Switch Routing (Playlist)")
            composeRule.onNodeWithText("Switch Routing (Playlist)").performClick()
            waitUntilWithClock {
                storage.loadPlayerPrefs().usePlaylistHeaders &&
                    fakePlayer.loadInvocations.last().usePlaylistHeaders
            }
            assertTrue(storage.loadPlayerPrefs().usePlaylistHeaders)
        }
    }

    @Test
    fun healthCheckChipDisplaysInlineStatusBadge() {
        installTestContainer()
        ActivityScenario.launch(MainActivity::class.java).use {
            waitForText("DD National HD")
            composeRule.onNodeWithText("Health Check").performClick()
            waitUntilWithClock(timeoutMs = 6_000L) {
                composeRule
                    .onAllNodesWithText("Health:", substring = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            composeRule.onNodeWithText("Health:", substring = true).assertIsDisplayed()
        }
    }
}
