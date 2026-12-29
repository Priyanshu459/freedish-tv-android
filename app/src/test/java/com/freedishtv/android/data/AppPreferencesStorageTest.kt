package com.freedishtv.android.data

import com.freedishtv.android.data.storage.AppPreferencesStorage
import com.freedishtv.android.data.storage.PlaylistUpsertResult
import com.freedishtv.android.domain.model.ImportedPlaylist
import com.freedishtv.android.domain.model.PlayerPrefs
import com.freedishtv.android.domain.model.PlaylistSourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppPreferencesStorageTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun newStorage(): Pair<AppPreferencesStorage, File> {
        val dir = tempFolder.newFolder("prefs")
        return AppPreferencesStorage(dir) to dir
    }

    private fun samplePlaylist(
        id: String,
        name: String = "Playlist $id",
        rawContent: String = "#EXTM3U\n#EXTINF:-1,Ch $id\nhttps://example.com/$id.m3u8\n",
    ): ImportedPlaylist {
        return ImportedPlaylist(
            id = id,
            name = name,
            sourceKind = PlaylistSourceKind.TEXT,
            sourceUrl = null,
            rawContent = rawContent,
            channelCount = 1,
            updatedAt = "2026-12-29T12:00:00Z",
        )
    }

    @Test
    fun persistsAndReloadsFavoritesLastChannelAndPlayerPrefs() {
        val (storage, dir) = newStorage()

        assertTrue(storage.loadFavorites().isEmpty())
        assertNull(storage.loadLastChannelId())
        assertEquals(PlayerPrefs(), storage.loadPlayerPrefs())

        storage.saveFavorites(listOf("  ch_1  ", "ch_2", "ch_1", "", "   "))
        storage.saveLastChannelId("  ch_2  ")
        storage.savePlayerPrefs(
            PlayerPrefs(
                volume = 1.75f, // clamped to 1.0f
                muted = true,
                usePlaylistHeaders = false,
                pinFavorites = true,
            ),
        )

        val reloaded = AppPreferencesStorage(dir)
        assertEquals(listOf("ch_1", "ch_2"), reloaded.loadFavorites())
        assertEquals("ch_2", reloaded.loadLastChannelId())
        assertEquals(
            PlayerPrefs(
                volume = 1.0f,
                muted = true,
                usePlaylistHeaders = false,
                pinFavorites = true,
            ),
            reloaded.loadPlayerPrefs(),
        )

        // NaN and negative volume handling, plus clearing lastChannelId
        reloaded.savePlayerPrefs(PlayerPrefs(volume = Float.NaN))
        assertEquals(0.85f, reloaded.loadPlayerPrefs().volume, 0.0001f)
        reloaded.savePlayerPrefs(PlayerPrefs(volume = -0.5f))
        assertEquals(0f, reloaded.loadPlayerPrefs().volume, 0.0001f)

        reloaded.saveLastChannelId(null)
        assertNull(reloaded.loadLastChannelId())
    }

    @Test
    fun enforces25PlaylistLimitWhileAllowingUpdatesToExistingPlaylistId() {
        val (storage, dir) = newStorage()

        for (i in 1..25) {
            val res = storage.upsertPlaylist(samplePlaylist("pl-$i"))
            assertTrue("Expected Success for playlist $i", res is PlaylistUpsertResult.Success)
        }
        assertEquals(25, storage.loadPlaylists().size)

        // 26th distinct ID must be rejected
        val rejected = storage.upsertPlaylist(samplePlaylist("pl-26"))
        assertTrue(rejected is PlaylistUpsertResult.Error)
        assertTrue((rejected as PlaylistUpsertResult.Error).message.contains("25"))
        assertEquals(25, storage.loadPlaylists().size)

        // Updating an existing ID when 25 playlists exist succeeds
        val updated = storage.upsertPlaylist(samplePlaylist("pl-10", name = "Updated 10"))
        assertTrue(updated is PlaylistUpsertResult.Success)
        assertEquals(25, (updated as PlaylistUpsertResult.Success).playlists.size)
        assertEquals("Updated 10", storage.loadPlaylists().find { it.id == "pl-10" }?.name)

        // Removing a playlist allows adding a new one
        val afterRemove = storage.removePlaylist("pl-1")
        assertEquals(24, afterRemove.size)
        val afterAdd = storage.upsertPlaylist(samplePlaylist("pl-26"))
        assertTrue(afterAdd is PlaylistUpsertResult.Success)
        assertEquals(25, AppPreferencesStorage(dir).loadPlaylists().size)

        // Oversized (> 5 MB) and blank ID playlists are rejected
        val blankId = storage.upsertPlaylist(samplePlaylist("   "))
        assertTrue(blankId is PlaylistUpsertResult.Error)

        val oversizedContent = "#EXTM3U\n" + "A".repeat(AppPreferencesStorage.MAX_PLAYLIST_BYTES + 10)
        val oversized = storage.upsertPlaylist(samplePlaylist("pl-big", rawContent = oversizedContent))
        assertTrue(oversized is PlaylistUpsertResult.Error)
    }

    @Test
    fun recoversGracefullyFromCorruptedJsonFilesWithoutCrashing() {
        val (storage, dir) = newStorage()

        File(dir, AppPreferencesStorage.FILE_FAVORITES).writeText("{not valid json")
        File(dir, AppPreferencesStorage.FILE_PLAYLISTS).writeText("[{\"id\":\"bad\"}, {\"bad\":true}]")
        File(dir, AppPreferencesStorage.FILE_PLAYER_PREFS).writeText("[1, 2, 3]")
        File(dir, AppPreferencesStorage.FILE_LAST_CHANNEL_ID).writeText("\"unterminated")

        assertTrue(storage.loadFavorites().isEmpty())
        assertTrue(storage.loadPlaylists().isEmpty())
        assertEquals(PlayerPrefs(), storage.loadPlayerPrefs())
        assertNull(storage.loadLastChannelId())

        // Wrong JSON type for favorites and truncated player prefs
        File(dir, AppPreferencesStorage.FILE_FAVORITES).writeText("{\"unexpected\":true}")
        File(dir, AppPreferencesStorage.FILE_PLAYER_PREFS).writeText("{\"volume\": 0.4, \"muted\": ")
        assertTrue(storage.loadFavorites().isEmpty())
        assertEquals(PlayerPrefs(), storage.loadPlayerPrefs())

        // Mixed valid + invalid playlist entries keeps valid ones
        val validPl = samplePlaylist("pl-valid")
        File(dir, AppPreferencesStorage.FILE_PLAYLISTS).writeText(
            """[{"id":"pl-valid","name":"Valid","sourceKind":"TEXT","rawContent":"#EXTM3U\n","channelCount":0,"updatedAt":"2026-12-29T00:00:00Z"},{"id":"","name":"Invalid","sourceKind":"TEXT","rawContent":"x","channelCount":0,"updatedAt":"x"}]""",
        )
        val loaded = storage.loadPlaylists()
        assertEquals(1, loaded.size)
        assertEquals(validPl.id, loaded.first().id)
    }
}
