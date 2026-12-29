package com.freedishtv.android.data.storage

import android.content.Context
import com.freedishtv.android.domain.model.ImportedPlaylist
import com.freedishtv.android.domain.model.PlayerPrefs
import com.freedishtv.android.domain.model.PlaylistSourceKind
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

sealed interface PlaylistUpsertResult {
    data class Success(val playlists: List<ImportedPlaylist>) : PlaylistUpsertResult
    data class Error(val message: String) : PlaylistUpsertResult
}

class AppPreferencesStorage(
    private val storageDir: File,
) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, STORAGE_SUBDIR))

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }

    private val favoritesFile: File get() = File(storageDir, FILE_FAVORITES)
    private val playlistsFile: File get() = File(storageDir, FILE_PLAYLISTS)
    private val lastChannelFile: File get() = File(storageDir, FILE_LAST_CHANNEL_ID)
    private val playerPrefsFile: File get() = File(storageDir, FILE_PLAYER_PREFS)

    fun loadFavorites(): List<String> = synchronized(lock) {
        val raw = readTextSafe(favoritesFile) ?: return emptyList()
        return try {
            val element = json.parseToJsonElement(raw)
            if (element !is JsonArray) return emptyList()
            val seen = LinkedHashSet<String>()
            for (item in element) {
                val prim = item as? JsonPrimitive ?: continue
                if (!prim.isString) continue
                val value = prim.content.trim()
                if (value.isNotEmpty() && value.length <= MAX_CHANNEL_ID_LENGTH && seen.size < MAX_FAVORITES) {
                    seen.add(value)
                }
            }
            seen.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveFavorites(ids: List<String>) = synchronized(lock) {
        val clean = LinkedHashSet<String>()
        for (rawId in ids) {
            val trimmed = rawId.trim()
            if (trimmed.isNotEmpty() && trimmed.length <= MAX_CHANNEL_ID_LENGTH && clean.size < MAX_FAVORITES) {
                clean.add(trimmed)
            }
        }
        writeTextAtomic(favoritesFile, json.encodeToString(clean.toList()))
    }

    fun loadPlaylists(): List<ImportedPlaylist> = synchronized(lock) {
        val raw = readTextSafe(playlistsFile) ?: return emptyList()
        return try {
            val element = json.parseToJsonElement(raw)
            if (element !is JsonArray) return emptyList()
            val valid = mutableListOf<ImportedPlaylist>()
            val seenIds = HashSet<String>()
            for (item in element) {
                if (valid.size >= MAX_SAVED_PLAYLISTS) break
                val parsed = try {
                    json.decodeFromJsonElement<ImportedPlaylist>(item)
                } catch (_: Exception) {
                    null
                } ?: continue
                if (isValidPlaylist(parsed) && seenIds.add(parsed.id)) {
                    valid.add(parsed)
                }
            }
            valid
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun savePlaylists(playlists: List<ImportedPlaylist>) = synchronized(lock) {
        val bounded = mutableListOf<ImportedPlaylist>()
        val seenIds = HashSet<String>()
        for (pl in playlists) {
            if (bounded.size >= MAX_SAVED_PLAYLISTS) break
            if (isValidPlaylist(pl) && seenIds.add(pl.id)) {
                bounded.add(pl)
            }
        }
        writeTextAtomic(playlistsFile, json.encodeToString(bounded))
    }

    fun upsertPlaylist(playlist: ImportedPlaylist): PlaylistUpsertResult = synchronized(lock) {
        if (playlist.id.isBlank()) {
            return PlaylistUpsertResult.Error("Playlist ID must not be empty.")
        }
        val rawBytes = playlist.rawContent.toByteArray(Charsets.UTF_8).size
        if (rawBytes > MAX_PLAYLIST_BYTES) {
            return PlaylistUpsertResult.Error("Playlist exceeds the 5 MB maximum size limit.")
        }
        if (playlist.channelCount < 0) {
            return PlaylistUpsertResult.Error("Playlist channel count is invalid.")
        }

        val current = loadPlaylists().toMutableList()
        val existingIdx = current.indexOfFirst { it.id == playlist.id }
        if (existingIdx >= 0) {
            current[existingIdx] = playlist
        } else {
            if (current.size >= MAX_SAVED_PLAYLISTS) {
                return PlaylistUpsertResult.Error(
                    "Maximum of $MAX_SAVED_PLAYLISTS saved playlists reached. Remove an existing playlist first.",
                )
            }
            current.add(0, playlist)
        }

        writeTextAtomic(playlistsFile, json.encodeToString(current))
        PlaylistUpsertResult.Success(current)
    }

    fun removePlaylist(playlistId: String): List<ImportedPlaylist> = synchronized(lock) {
        val remaining = loadPlaylists().filterNot { it.id == playlistId }
        writeTextAtomic(playlistsFile, json.encodeToString(remaining))
        remaining
    }

    fun loadLastChannelId(): String? = synchronized(lock) {
        val raw = readTextSafe(lastChannelFile) ?: return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val extracted = if (trimmed.startsWith('"')) {
            try {
                json.parseToJsonElement(trimmed).jsonPrimitive.content
            } catch (_: Exception) {
                return null
            }
        } else {
            trimmed
        }
        return if (extracted.isNotEmpty() && extracted.length <= MAX_CHANNEL_ID_LENGTH) {
            extracted
        } else {
            null
        }
    }

    fun saveLastChannelId(channelId: String?) = synchronized(lock) {
        val trimmed = channelId?.trim()
        if (trimmed.isNullOrEmpty() || trimmed.length > MAX_CHANNEL_ID_LENGTH) {
            if (lastChannelFile.exists()) {
                lastChannelFile.delete()
            }
        } else {
            writeTextAtomic(lastChannelFile, trimmed)
        }
    }

    fun loadPlayerPrefs(): PlayerPrefs = synchronized(lock) {
        val raw = readTextSafe(playerPrefsFile) ?: return PlayerPrefs()
        return try {
            val element = json.parseToJsonElement(raw)
            if (element !is JsonObject) return PlayerPrefs()
            val defaults = PlayerPrefs()
            val volume = (element["volume"] as? JsonPrimitive)?.floatOrNull
                ?.let { clampVolume(it) } ?: defaults.volume
            val muted = (element["muted"] as? JsonPrimitive)?.booleanOrNull ?: defaults.muted
            val usePlaylistHeaders = (element["usePlaylistHeaders"] as? JsonPrimitive)?.booleanOrNull
                ?: defaults.usePlaylistHeaders
            val pinFavorites = (element["pinFavorites"] as? JsonPrimitive)?.booleanOrNull
                ?: defaults.pinFavorites
            PlayerPrefs(
                volume = volume,
                muted = muted,
                usePlaylistHeaders = usePlaylistHeaders,
                pinFavorites = pinFavorites,
            )
        } catch (_: Exception) {
            PlayerPrefs()
        }
    }

    fun savePlayerPrefs(prefs: PlayerPrefs) = synchronized(lock) {
        val normalized = prefs.copy(volume = clampVolume(prefs.volume))
        writeTextAtomic(playerPrefsFile, json.encodeToString(normalized))
    }

    private fun isValidPlaylist(pl: ImportedPlaylist): Boolean {
        if (pl.id.isBlank() || pl.updatedAt.isBlank()) return false
        if (pl.channelCount < 0) return false
        if (pl.rawContent.toByteArray(Charsets.UTF_8).size > MAX_PLAYLIST_BYTES) return false
        return pl.sourceKind == PlaylistSourceKind.URL ||
            pl.sourceKind == PlaylistSourceKind.FILE ||
            pl.sourceKind == PlaylistSourceKind.TEXT
    }

    private fun readTextSafe(file: File): String? {
        if (!file.exists() || !file.isFile) return null
        return try {
            file.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun writeTextAtomic(target: File, content: String) {
        if (!storageDir.exists()) {
            storageDir.mkdirs()
        }
        val tmpFile = File(storageDir, "${target.name}.tmp")
        FileOutputStream(tmpFile).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        try {
            Files.move(
                tmpFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            Files.move(
                tmpFile.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    companion object {
        const val STORAGE_SUBDIR = "freedishtv_prefs"
        const val FILE_FAVORITES = "favorites.json"
        const val FILE_PLAYLISTS = "playlists.json"
        const val FILE_LAST_CHANNEL_ID = "last_channel_id.txt"
        const val FILE_PLAYER_PREFS = "player_prefs.json"

        const val MAX_FAVORITES = 5_000
        const val MAX_CHANNEL_ID_LENGTH = 256
        const val MAX_SAVED_PLAYLISTS = 25
        const val MAX_PLAYLIST_BYTES = 5 * 1024 * 1024

        fun clampVolume(value: Float): Float {
            if (!value.isFinite()) return PlayerPrefs().volume
            return value.coerceIn(0f, 1f)
        }
    }
}
