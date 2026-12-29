package com.freedishtv.android.ui.state

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.media3.ui.PlayerView
import com.freedishtv.android.AppContainer
import com.freedishtv.android.data.catalog.CatalogRepository
import com.freedishtv.android.data.health.StreamHealthChecker
import com.freedishtv.android.data.storage.AppPreferencesStorage
import com.freedishtv.android.data.storage.PlaylistUpsertResult
import com.freedishtv.android.domain.catalog.CatalogFilter
import com.freedishtv.android.domain.model.CatalogFacets
import com.freedishtv.android.domain.model.CatalogFilterState
import com.freedishtv.android.domain.model.CatalogMeta
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.ChannelSourceType
import com.freedishtv.android.domain.model.ImportedPlaylist
import com.freedishtv.android.domain.model.ParseM3uOptions
import com.freedishtv.android.domain.model.PlayerErrorState
import com.freedishtv.android.domain.model.PlayerPrefs
import com.freedishtv.android.domain.model.PlayerStatus
import com.freedishtv.android.domain.model.PlayerUiState
import com.freedishtv.android.domain.model.PlaylistSourceKind
import com.freedishtv.android.domain.model.ScopeTab
import com.freedishtv.android.domain.model.SsrfException
import com.freedishtv.android.domain.model.StreamHealthStatus
import com.freedishtv.android.domain.parser.M3uParser
import com.freedishtv.android.player.PlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID

data class FreeDishUiState(
    val isLoadingCatalog: Boolean = true,
    val catalogMeta: CatalogMeta? = null,
    val catalogError: String? = null,
    val allChannels: List<Channel> = emptyList(),
    val filteredChannels: List<Channel> = emptyList(),
    val recommendedChannels: List<Channel> = emptyList(),
    val matchSuggestions: List<Channel> = emptyList(),
    val facets: CatalogFacets = CatalogFacets(),
    val scopeCounts: Map<ScopeTab, Int> = emptyMap(),
    val filter: CatalogFilterState = CatalogFilterState(),
    val favoriteIds: Set<String> = emptySet(),
    val activeChannel: Channel? = null,
    val importedPlaylists: List<ImportedPlaylist> = emptyList(),
    val playerPrefs: PlayerPrefs = PlayerPrefs(),
    val streamHealthByUrl: Map<String, StreamHealthStatus> = emptyMap(),
    val healthOverrideError: PlayerErrorState? = null,
    val isCheckingActiveHealth: Boolean = false,
    val activeHealthSummary: String? = null,
    val statusMessage: String? = null,
    val isFullscreen: Boolean = false,
    val importSheetOpen: Boolean = false,
    val shortcutsDialogOpen: Boolean = false,
    val isSubmittingPlaylist: Boolean = false,
    val playlistActionError: String? = null,
    val refreshingPlaylistId: String? = null,
)

class FreeDishViewModel(
    private val catalogRepository: CatalogRepository,
    private val streamHealthChecker: StreamHealthChecker,
    private val preferencesStorage: AppPreferencesStorage,
    private val playerController: PlayerController,
) : ViewModel() {

    private val _uiState = MutableStateFlow(FreeDishUiState())
    val uiState: StateFlow<FreeDishUiState> = _uiState.asStateFlow()

    val playerState: StateFlow<PlayerUiState> = playerController.state

    private var catalogChannels: List<Channel> = emptyList()
    private var favoriteOrder: List<String> = emptyList()
    private var savedLastChannelId: String? = null
    private var reloadNonce: Long = 0L
    private var lastLoadedSignature: String? = null
    private var lastHealthCheckedErrorSignature: String? = null

    private var catalogFetchJob: Job? = null
    private var recomputeJob: Job? = null
    private var statusClearJob: Job? = null
    private var errorHealthJob: Job? = null
    private var volumeSaveJob: Job? = null
    private val parsedPlaylistCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, List<Channel>>>()

    init {
        favoriteOrder = preferencesStorage.loadFavorites()
        val loadedPlaylists = preferencesStorage.loadPlaylists()
        val loadedPrefs = preferencesStorage.loadPlayerPrefs()
        savedLastChannelId = preferencesStorage.loadLastChannelId()

        playerController.setVolume(loadedPrefs.volume, loadedPrefs.muted)

        val fallback = catalogRepository.getFallbackCatalog()
        catalogChannels = fallback.channels

        _uiState.update {
            it.copy(
                isLoadingCatalog = true,
                catalogMeta = fallback.meta,
                favoriteIds = favoriteOrder.toSet(),
                importedPlaylists = loadedPlaylists,
                playerPrefs = loadedPrefs,
            )
        }
        recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
        loadLiveCatalog(forceRefresh = false)
        observePlayerState()
    }

    private fun observePlayerState() {
        viewModelScope.launch {
            playerController.state.collect { pState ->
                val active = _uiState.value.activeChannel ?: return@collect
                when (pState.status) {
                    PlayerStatus.PLAYING -> {
                        if (_uiState.value.healthOverrideError != null) {
                            _uiState.update { it.copy(healthOverrideError = null) }
                        }
                        recordStreamHealth(active.url, StreamHealthStatus.OK)
                    }
                    PlayerStatus.ERROR -> {
                        val err = pState.error
                        if (err != null) {
                            val errSig = "${active.id}|${active.url}|${err.code}|${pState.effectiveUsePlaylistHeaders}|$reloadNonce"
                            if (lastHealthCheckedErrorSignature != errSig) {
                                lastHealthCheckedErrorSignature = errSig
                                val immediateStatus = when (err.code) {
                                    "CODEC_HEVC_UNSUPPORTED" -> StreamHealthStatus.HEVC_ONLY
                                    "UPSTREAM_TIMEOUT", "STREAM_STALLED" -> StreamHealthStatus.TIMEOUT
                                    "INVALID_STREAM_CONTENT" -> StreamHealthStatus.INVALID
                                    "SSRF_BLOCKED", "UNSUPPORTED_SCHEME" -> StreamHealthStatus.BLOCKED
                                    else -> StreamHealthStatus.DEAD
                                }
                                recordStreamHealth(active.url, immediateStatus)
                                if (err.code != "CODEC_HEVC_UNSUPPORTED" &&
                                    err.code != "SSRF_BLOCKED" &&
                                    err.code != "UNSUPPORTED_SCHEME"
                                ) {
                                    runErrorDiagnosticProbe(active, pState.effectiveUsePlaylistHeaders)
                                }
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun buildChannelProbeHeaders(channel: Channel, usePlaylistHeaders: Boolean): Map<String, String> {
        if (!usePlaylistHeaders) return emptyMap()
        return buildMap {
            channel.httpUserAgent?.let { put("User-Agent", it) }
            channel.httpReferrer?.let { put("Referer", it) }
        }
    }

    private fun runErrorDiagnosticProbe(channel: Channel, usePlaylistHeaders: Boolean) {
        errorHealthJob?.cancel()
        errorHealthJob = viewModelScope.launch {
            val probeHeaders = buildChannelProbeHeaders(channel, usePlaylistHeaders)
            val result = streamHealthChecker.checkStream(channel.url, headers = probeHeaders)
            recordStreamHealth(channel.url, result.status)
            if (_uiState.value.activeChannel?.id == channel.id &&
                result.status == StreamHealthStatus.HEVC_ONLY
            ) {
                _uiState.update {
                    it.copy(
                        healthOverrideError = PlayerErrorState(
                            code = "CODEC_HEVC_UNSUPPORTED",
                            title = "Codec Not Supported (HEVC)",
                            message = "This stream only offers H.265/HEVC video, which is not supported by this device.",
                            httpStatus = result.httpStatus,
                            canRetryAlternateHeaders = false,
                        ),
                    )
                }
            }
        }
    }

    fun retryCatalogLoad() {
        loadLiveCatalog(forceRefresh = true)
    }

    private fun loadLiveCatalog(forceRefresh: Boolean) {
        catalogFetchJob?.cancel()
        catalogFetchJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingCatalog = true, catalogError = null) }
            try {
                val result = catalogRepository.getCatalog(forceRefresh = forceRefresh)
                catalogChannels = result.channels
                _uiState.update {
                    it.copy(
                        isLoadingCatalog = false,
                        catalogMeta = result.meta,
                        catalogError = null,
                    )
                }
                recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = true)
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isLoadingCatalog = false,
                        catalogError = e.message ?: "Unable to load TV channel catalog.",
                    )
                }
                recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = true)
            }
        }
    }

    fun setScope(scope: ScopeTab) {
        if (_uiState.value.filter.scope == scope) return
        _uiState.update { it.copy(filter = it.filter.copy(scope = scope)) }
        recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
    }

    fun setQuery(query: String) {
        if (_uiState.value.filter.query == query) return
        _uiState.update { it.copy(filter = it.filter.copy(query = query)) }
        recomputeDerivedState(debounceQuery = query.isNotBlank(), autoSelectIfMissing = false)
    }

    fun setCategoryFilter(category: String) {
        _uiState.update { it.copy(filter = it.filter.copy(category = category)) }
        recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
    }

    fun setCountryFilter(country: String) {
        _uiState.update { it.copy(filter = it.filter.copy(country = country)) }
        recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
    }

    fun setLanguageFilter(language: String) {
        _uiState.update { it.copy(filter = it.filter.copy(language = language)) }
        recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
    }

    fun resetFilters() {
        _uiState.update { it.copy(filter = CatalogFilterState()) }
        recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
    }

    fun playFirstMatch() {
        val state = _uiState.value
        val first = state.filteredChannels.firstOrNull()
            ?: state.recommendedChannels.firstOrNull()
            ?: return
        selectChannel(first)
    }

    fun selectChannel(channel: Channel) {
        errorHealthJob?.cancel()
        val sameStreamUrl = _uiState.value.activeChannel?.url == channel.url
        savedLastChannelId = channel.id
        preferencesStorage.saveLastChannelId(channel.id)
        _uiState.update {
            it.copy(
                activeChannel = channel,
                healthOverrideError = null,
                activeHealthSummary = if (sameStreamUrl) it.activeHealthSummary else null,
            )
        }
        loadActiveChannelIntoPlayer(channel, forceReload = false)
    }

    fun selectPrevChannel() {
        val state = _uiState.value
        val pool = if (state.filteredChannels.isNotEmpty()) state.filteredChannels else state.allChannels
        if (pool.isEmpty()) return
        val currentIdx = state.activeChannel?.let { cur -> pool.indexOfFirst { it.id == cur.id } } ?: 0
        val prevIdx = if (currentIdx >= 0) (currentIdx - 1 + pool.size) % pool.size else pool.lastIndex
        selectChannel(pool[prevIdx])
    }

    fun selectNextChannel() {
        val state = _uiState.value
        val pool = if (state.filteredChannels.isNotEmpty()) state.filteredChannels else state.allChannels
        if (pool.isEmpty()) return
        val currentIdx = state.activeChannel?.let { cur -> pool.indexOfFirst { it.id == cur.id } } ?: -1
        val nextIdx = if (currentIdx >= 0) (currentIdx + 1) % pool.size else 0
        selectChannel(pool[nextIdx])
    }

    fun toggleFavorite(channelId: String) {
        val target = _uiState.value.allChannels.firstOrNull { it.id == channelId }
        val exists = channelId in favoriteOrder
        val updated = if (exists) {
            favoriteOrder.filterNot { it == channelId }
        } else {
            listOf(channelId) + favoriteOrder
        }
        favoriteOrder = updated
        preferencesStorage.saveFavorites(updated)
        _uiState.update { it.copy(favoriteIds = updated.toSet()) }
        if (target != null) {
            announceStatus(
                if (exists) {
                    "Removed ${target.name} from favorites"
                } else {
                    "Saved ${target.name} to favorites"
                },
            )
        }
        recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
    }

    fun togglePinFavorites() {
        val nextPrefs = _uiState.value.playerPrefs.copy(
            pinFavorites = !_uiState.value.playerPrefs.pinFavorites,
        )
        preferencesStorage.savePlayerPrefs(nextPrefs)
        _uiState.update { it.copy(playerPrefs = nextPrefs) }
        recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
    }

    fun setVolume(volume: Float) {
        val clamped = AppPreferencesStorage.clampVolume(volume)
        val nextPrefs = _uiState.value.playerPrefs.copy(
            volume = clamped,
            muted = clamped == 0f,
        )
        _uiState.update { it.copy(playerPrefs = nextPrefs) }
        playerController.setVolume(nextPrefs.volume, nextPrefs.muted)
        volumeSaveJob?.cancel()
        volumeSaveJob = viewModelScope.launch(Dispatchers.IO) {
            delay(VOLUME_SAVE_DEBOUNCE_MS)
            preferencesStorage.savePlayerPrefs(nextPrefs)
        }
    }

    fun toggleMute() {
        val cur = _uiState.value.playerPrefs
        val nextPrefs = if (cur.muted || cur.volume == 0f) {
            val nextVol = if (cur.volume == 0f) 0.85f else cur.volume
            cur.copy(muted = false, volume = nextVol)
        } else {
            cur.copy(muted = true)
        }
        preferencesStorage.savePlayerPrefs(nextPrefs)
        _uiState.update { it.copy(playerPrefs = nextPrefs) }
        playerController.setVolume(nextPrefs.volume, nextPrefs.muted)
    }

    fun toggleUsePlaylistHeaders() {
        errorHealthJob?.cancel()
        val nextMode = !playerController.state.value.effectiveUsePlaylistHeaders
        val nextPrefs = _uiState.value.playerPrefs.copy(usePlaylistHeaders = nextMode)
        preferencesStorage.savePlayerPrefs(nextPrefs)
        _uiState.update {
            it.copy(
                playerPrefs = nextPrefs,
                healthOverrideError = null,
            )
        }
        _uiState.value.activeChannel?.let { active ->
            loadActiveChannelIntoPlayer(active, forceReload = true)
        }
    }

    fun retryActiveChannel() {
        val active = _uiState.value.activeChannel ?: return
        errorHealthJob?.cancel()
        _uiState.update { it.copy(healthOverrideError = null) }
        loadActiveChannelIntoPlayer(active, forceReload = true)
    }

    fun checkActiveChannelHealth() {
        val active = _uiState.value.activeChannel ?: return
        if (_uiState.value.isCheckingActiveHealth) return
        val useHeaders = _uiState.value.playerPrefs.usePlaylistHeaders
        val probeHeaders = buildChannelProbeHeaders(active, useHeaders)
        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingActiveHealth = true) }
            val result = streamHealthChecker.checkStream(active.url, headers = probeHeaders)
            recordStreamHealth(active.url, result.status)
            val label = when (result.status) {
                StreamHealthStatus.OK -> "OK"
                StreamHealthStatus.DEAD -> "Offline"
                StreamHealthStatus.TIMEOUT -> "Timed out"
                StreamHealthStatus.HEVC_ONLY -> "HEVC only"
                StreamHealthStatus.INVALID -> "Invalid stream"
                StreamHealthStatus.BLOCKED -> "Blocked URL"
            }
            _uiState.update { state ->
                val sameActive = state.activeChannel?.url == active.url
                state.copy(
                    isCheckingActiveHealth = false,
                    activeHealthSummary = if (sameActive) label else state.activeHealthSummary,
                )
            }
            announceStatus("Stream health: $label")
        }
    }

    fun play() = playerController.play()
    fun pause() = playerController.pause()
    fun togglePlayPause() = playerController.togglePlayPause()
    fun seekToSec(positionSec: Long) = playerController.seekToSec(positionSec)
    fun seekByDeltaSec(deltaSec: Long) = playerController.seekByDeltaSec(deltaSec)
    fun seekToLiveEdge() = playerController.seekToLiveEdge()
    fun selectQuality(index: Int) = playerController.selectQuality(index)
    fun selectAudioTrack(id: Int) = playerController.selectAudioTrack(id)
    fun selectSubtitleTrack(id: Int) = playerController.selectSubtitleTrack(id)
    fun bindPlayerView(playerView: PlayerView?) = playerController.bindPlayerView(playerView)
    fun unbindPlayerView(playerView: PlayerView) = playerController.unbindPlayerView(playerView)

    fun toggleCaptionsShortcut() {
        val pState = playerState.value
        if (pState.subtitleTracks.isEmpty()) return
        if (pState.selectedSubtitleIndex >= 0) {
            playerController.selectSubtitleTrack(-1)
        } else {
            playerController.selectSubtitleTrack(pState.subtitleTracks.first().id)
        }
    }

    fun setFullscreen(fullscreen: Boolean) {
        _uiState.update { it.copy(isFullscreen = fullscreen) }
    }

    fun toggleFullscreen() {
        _uiState.update { it.copy(isFullscreen = !it.isFullscreen) }
    }

    fun openImportSheet() {
        _uiState.update {
            it.copy(
                importSheetOpen = true,
                playlistActionError = null,
            )
        }
    }

    fun closeImportSheet() {
        _uiState.update {
            it.copy(
                importSheetOpen = false,
                playlistActionError = null,
            )
        }
    }

    fun openShortcutsDialog() {
        _uiState.update { it.copy(shortcutsDialogOpen = true) }
    }

    fun closeShortcutsDialog() {
        _uiState.update { it.copy(shortcutsDialogOpen = false) }
    }

    fun clearPlaylistActionError() {
        _uiState.update { it.copy(playlistActionError = null) }
    }

    fun importPlaylistFromUrl(url: String, customName: String?) {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            _uiState.update {
                it.copy(playlistActionError = "Please enter an HTTP or HTTPS M3U/M3U8 playlist URL.")
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isSubmittingPlaylist = true, playlistActionError = null) }
            try {
                val id = generatePlaylistId()
                val fetched = catalogRepository.fetchRemotePlaylist(
                    rawUrl = trimmed,
                    customName = customName?.trim()?.ifEmpty { null },
                    playlistId = id,
                )
                val playlist = ImportedPlaylist(
                    id = id,
                    name = fetched.name,
                    sourceKind = PlaylistSourceKind.URL,
                    sourceUrl = fetched.sourceUrl,
                    rawContent = fetched.rawContent,
                    channelCount = fetched.channels.size,
                    updatedAt = Instant.now().toString(),
                )
                when (val result = preferencesStorage.upsertPlaylist(playlist)) {
                    is PlaylistUpsertResult.Success -> {
                        _uiState.update {
                            it.copy(
                                importedPlaylists = result.playlists,
                                isSubmittingPlaylist = false,
                                playlistActionError = null,
                                importSheetOpen = false,
                                filter = CatalogFilterState(scope = ScopeTab.IMPORTED),
                            )
                        }
                        recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
                        announceStatus("Imported ${playlist.name} (${playlist.channelCount} channels)")
                    }
                    is PlaylistUpsertResult.Error -> {
                        _uiState.update {
                            it.copy(
                                isSubmittingPlaylist = false,
                                playlistActionError = result.message,
                            )
                        }
                    }
                }
            } catch (e: SsrfException) {
                _uiState.update {
                    it.copy(
                        isSubmittingPlaylist = false,
                        playlistActionError = e.message ?: "Playlist URL was blocked.",
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSubmittingPlaylist = false,
                        playlistActionError = e.message ?: "Failed to fetch playlist.",
                    )
                }
            }
        }
    }

    fun importPlaylistFromTextOrFile(
        name: String?,
        rawContent: String,
        sourceKind: PlaylistSourceKind,
    ) {
        val trimmedContent = rawContent.trim()
        if (trimmedContent.isEmpty()) {
            _uiState.update {
                it.copy(playlistActionError = "Paste M3U/M3U8 playlist content or choose a file.")
            }
            return
        }
        if (trimmedContent.toByteArray(Charsets.UTF_8).size > AppPreferencesStorage.MAX_PLAYLIST_BYTES) {
            _uiState.update {
                it.copy(playlistActionError = "Playlist exceeds the 5 MB size limit.")
            }
            return
        }

        val id = generatePlaylistId()
        val parsed = M3uParser.parseM3U(
            content = trimmedContent,
            options = ParseM3uOptions(
                sourceType = ChannelSourceType.IMPORTED,
                playlistId = id,
            ),
        )
        if (parsed.channels.isEmpty()) {
            _uiState.update {
                it.copy(
                    playlistActionError = "No valid HTTP or HTTPS stream URLs were found in this M3U playlist.",
                )
            }
            return
        }

        val finalName = name?.trim()?.ifEmpty { null }
            ?: if (sourceKind == PlaylistSourceKind.FILE) "Uploaded Playlist" else "Custom M3U Playlist"

        val playlist = ImportedPlaylist(
            id = id,
            name = finalName,
            sourceKind = sourceKind,
            sourceUrl = null,
            rawContent = trimmedContent,
            channelCount = parsed.channels.size,
            updatedAt = Instant.now().toString(),
        )

        when (val result = preferencesStorage.upsertPlaylist(playlist)) {
            is PlaylistUpsertResult.Success -> {
                _uiState.update {
                    it.copy(
                        importedPlaylists = result.playlists,
                        playlistActionError = null,
                        importSheetOpen = false,
                        filter = CatalogFilterState(scope = ScopeTab.IMPORTED),
                    )
                }
                recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
                announceStatus("Imported ${playlist.name} (${playlist.channelCount} channels)")
            }
            is PlaylistUpsertResult.Error -> {
                _uiState.update { it.copy(playlistActionError = result.message) }
            }
        }
    }

    fun updateImportedPlaylist(
        playlistId: String,
        name: String,
        rawContent: String,
    ): String? {
        val existing = _uiState.value.importedPlaylists.firstOrNull { it.id == playlistId }
            ?: return "Playlist not found."
        val trimmedContent = rawContent.trim()
        if (trimmedContent.isEmpty()) {
            return "Playlist content cannot be empty."
        }
        if (trimmedContent.toByteArray(Charsets.UTF_8).size > AppPreferencesStorage.MAX_PLAYLIST_BYTES) {
            return "Playlist exceeds the 5 MB size limit."
        }
        val parsed = M3uParser.parseM3U(
            content = trimmedContent,
            options = ParseM3uOptions(
                sourceType = ChannelSourceType.IMPORTED,
                playlistId = playlistId,
            ),
        )
        if (parsed.channels.isEmpty()) {
            return "Playlist must contain at least one valid HTTP/HTTPS stream URL."
        }
        val updated = existing.copy(
            name = name.trim().ifEmpty { existing.name },
            rawContent = trimmedContent,
            channelCount = parsed.channels.size,
            updatedAt = Instant.now().toString(),
        )
        return when (val result = preferencesStorage.upsertPlaylist(updated)) {
            is PlaylistUpsertResult.Success -> {
                _uiState.update { it.copy(importedPlaylists = result.playlists, playlistActionError = null) }
                recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
                announceStatus("Updated ${updated.name}")
                null
            }
            is PlaylistUpsertResult.Error -> result.message
        }
    }

    fun refreshUrlPlaylist(playlist: ImportedPlaylist) {
        val sourceUrl = playlist.sourceUrl ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(refreshingPlaylistId = playlist.id, playlistActionError = null) }
            try {
                val fetched = catalogRepository.fetchRemotePlaylist(
                    rawUrl = sourceUrl,
                    customName = playlist.name,
                    playlistId = playlist.id,
                )
                val updated = playlist.copy(
                    sourceUrl = fetched.sourceUrl,
                    rawContent = fetched.rawContent,
                    channelCount = fetched.channels.size,
                    updatedAt = Instant.now().toString(),
                )
                when (val result = preferencesStorage.upsertPlaylist(updated)) {
                    is PlaylistUpsertResult.Success -> {
                        _uiState.update {
                            it.copy(
                                importedPlaylists = result.playlists,
                                refreshingPlaylistId = null,
                                playlistActionError = null,
                            )
                        }
                        recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
                        announceStatus("Refreshed ${updated.name} (${updated.channelCount} channels)")
                    }
                    is PlaylistUpsertResult.Error -> {
                        _uiState.update {
                            it.copy(
                                refreshingPlaylistId = null,
                                playlistActionError = result.message,
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        refreshingPlaylistId = null,
                        playlistActionError = e.message ?: "Could not refresh playlist.",
                    )
                }
            }
        }
    }

    fun removeImportedPlaylist(playlistId: String) {
        val target = _uiState.value.importedPlaylists.firstOrNull { it.id == playlistId }
        val remaining = preferencesStorage.removePlaylist(playlistId)
        _uiState.update { it.copy(importedPlaylists = remaining, playlistActionError = null) }
        recomputeDerivedState(debounceQuery = false, autoSelectIfMissing = false)
        if (target != null) {
            announceStatus("Removed ${target.name}")
        }
    }

    fun announceStatus(message: String) {
        statusClearJob?.cancel()
        _uiState.update { it.copy(statusMessage = message) }
        statusClearJob = viewModelScope.launch {
            delay(STATUS_TOAST_DURATION_MS)
            _uiState.update { it.copy(statusMessage = null) }
        }
    }

    fun setPlaylistActionError(message: String?) {
        _uiState.update { it.copy(playlistActionError = message) }
    }

    private fun recordStreamHealth(url: String, status: StreamHealthStatus) {
        _uiState.update { prev ->
            if (prev.streamHealthByUrl[url] == status) {
                prev
            } else {
                prev.copy(streamHealthByUrl = prev.streamHealthByUrl + (url to status))
            }
        }
    }

    private fun recomputeDerivedState(
        debounceQuery: Boolean,
        autoSelectIfMissing: Boolean,
    ) {
        recomputeJob?.cancel()
        recomputeJob = viewModelScope.launch {
            if (debounceQuery) {
                delay(SEARCH_DEBOUNCE_MS)
            }
            val snapshot = _uiState.value
            val currentCatalog = catalogChannels
            val playlists = snapshot.importedPlaylists
            val favoriteIds = snapshot.favoriteIds
            val filter = snapshot.filter
            val pinFavorites = snapshot.playerPrefs.pinFavorites

            val computed = withContext(Dispatchers.Default) {
                val combined = mutableListOf<Channel>()
                val seenIds = HashSet<String>()
                for (ch in currentCatalog) {
                    if (seenIds.add(ch.id)) {
                        combined.add(ch)
                    }
                }
                val activePlaylistIds = playlists.mapTo(HashSet()) { it.id }
                parsedPlaylistCache.keys.retainAll(activePlaylistIds)
                for (pl in playlists) {
                    val cacheSignature = "${pl.updatedAt}|${pl.rawContent.length}|${pl.rawContent.hashCode()}"
                    val cached = parsedPlaylistCache[pl.id]
                    val channels = if (cached != null && cached.first == cacheSignature) {
                        cached.second
                    } else {
                        val parsed = M3uParser.parseM3U(
                            content = pl.rawContent,
                            options = ParseM3uOptions(
                                sourceType = ChannelSourceType.IMPORTED,
                                playlistId = pl.id,
                            ),
                        ).channels
                        parsedPlaylistCache[pl.id] = cacheSignature to parsed
                        parsed
                    }
                    for (ch in channels) {
                        if (seenIds.add(ch.id)) {
                            combined.add(ch)
                        }
                    }
                }

                val sortedAll = CatalogFilter.sortChannelsForDisplay(
                    channels = combined,
                    favoriteIds = favoriteIds,
                    pinFavorites = pinFavorites,
                )

                var freedishCount = 0
                var intlCount = 0
                var favCount = 0
                var importedCount = 0
                for (ch in sortedAll) {
                    when (ch.sourceType) {
                        ChannelSourceType.FREEDISH -> freedishCount += 1
                        ChannelSourceType.INTERNATIONAL -> intlCount += 1
                        ChannelSourceType.IMPORTED -> importedCount += 1
                    }
                    if (ch.id in favoriteIds) {
                        favCount += 1
                    }
                }
                val counts = mapOf(
                    ScopeTab.ALL to sortedAll.size,
                    ScopeTab.FREEDISH to freedishCount,
                    ScopeTab.INTERNATIONAL to intlCount,
                    ScopeTab.FAVORITES to favCount,
                    ScopeTab.IMPORTED to importedCount,
                )

                val facets = CatalogFilter.extractFacets(sortedAll)
                val matching = CatalogFilter.filterChannels(sortedAll, filter, favoriteIds)
                val sortedMatching = CatalogFilter.sortChannelsForDisplay(
                    channels = matching,
                    favoriteIds = favoriteIds,
                    pinFavorites = pinFavorites,
                )
                val ranked = CatalogFilter.rankChannelsForQuery(sortedMatching, filter.query)
                val recs = if (filter.query.isNotBlank()) {
                    CatalogFilter.getRecommendedChannelsForSearch(
                        allChannels = sortedAll,
                        query = filter.query,
                        matchedChannels = ranked,
                        favoriteIds = favoriteIds,
                        limit = 8,
                    )
                } else {
                    emptyList()
                }

                ComputedCatalog(
                    allChannels = sortedAll,
                    filteredChannels = ranked,
                    recommendedChannels = recs,
                    matchSuggestions = ranked.take(4),
                    facets = facets,
                    scopeCounts = counts,
                )
            }

            val currentActive = _uiState.value.activeChannel
            val resolvedActive = when {
                computed.allChannels.isEmpty() -> null
                currentActive != null -> {
                    val matched = computed.allChannels.firstOrNull { it.id == currentActive.id }
                        ?: computed.allChannels.firstOrNull { it.url == currentActive.url }
                    when {
                        matched != null -> currentActive
                        autoSelectIfMissing -> currentActive
                        else -> currentActive
                    }
                }
                savedLastChannelId != null -> {
                    computed.allChannels.firstOrNull { it.id == savedLastChannelId }
                        ?: if (autoSelectIfMissing || !snapshot.isLoadingCatalog) {
                            computed.filteredChannels.firstOrNull() ?: computed.allChannels.firstOrNull()
                        } else {
                            null
                        }
                }
                else -> computed.filteredChannels.firstOrNull() ?: computed.allChannels.firstOrNull()
            }

            _uiState.update {
                it.copy(
                    allChannels = computed.allChannels,
                    filteredChannels = computed.filteredChannels,
                    recommendedChannels = computed.recommendedChannels,
                    matchSuggestions = computed.matchSuggestions,
                    facets = computed.facets,
                    scopeCounts = computed.scopeCounts,
                    activeChannel = resolvedActive,
                )
            }

            if (resolvedActive != null && resolvedActive.id != currentActive?.id) {
                savedLastChannelId = resolvedActive.id
                preferencesStorage.saveLastChannelId(resolvedActive.id)
                loadActiveChannelIntoPlayer(resolvedActive, forceReload = false)
            }
        }
    }

    private fun loadActiveChannelIntoPlayer(channel: Channel, forceReload: Boolean) {
        val useHeaders = _uiState.value.playerPrefs.usePlaylistHeaders
        if (forceReload) {
            reloadNonce += 1L
        }
        val signature = "${channel.url}|${channel.httpUserAgent}|${channel.httpReferrer}|$useHeaders|$reloadNonce"
        if (!forceReload && signature == lastLoadedSignature) {
            return
        }
        lastLoadedSignature = signature
        playerController.loadChannel(
            channel = channel,
            usePlaylistHeaders = useHeaders,
            retryWithAlternateHeaders = true,
        )
    }

    override fun onCleared() {
        super.onCleared()
        playerController.release()
    }

    private data class ComputedCatalog(
        val allChannels: List<Channel>,
        val filteredChannels: List<Channel>,
        val recommendedChannels: List<Channel>,
        val matchSuggestions: List<Channel>,
        val facets: CatalogFacets,
        val scopeCounts: Map<ScopeTab, Int>,
    )

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 90L
        private const val VOLUME_SAVE_DEBOUNCE_MS = 120L
        private const val STATUS_TOAST_DURATION_MS = 2_600L

        private fun generatePlaylistId(): String = "pl_${UUID.randomUUID()}"

        fun factory(container: AppContainer): ViewModelProvider.Factory {
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return FreeDishViewModel(
                        catalogRepository = container.catalogRepository,
                        streamHealthChecker = container.streamHealthChecker,
                        preferencesStorage = container.preferencesStorage,
                        playerController = container.playerControllerFactory(),
                    ) as T
                }
            }
        }
    }
}
