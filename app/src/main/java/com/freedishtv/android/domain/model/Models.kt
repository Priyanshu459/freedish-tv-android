package com.freedishtv.android.domain.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

@Serializable
enum class ChannelSourceType(val wireName: String) {
    FREEDISH("freedish"),
    INTERNATIONAL("international"),
    IMPORTED("imported"),
}

@Serializable
enum class ScopeTab {
    ALL,
    FREEDISH,
    INTERNATIONAL,
    FAVORITES,
    IMPORTED,
}

@Serializable
enum class PlaylistSourceKind {
    URL,
    FILE,
    TEXT,
}

@Serializable
enum class StreamHealthStatus {
    OK,
    DEAD,
    TIMEOUT,
    HEVC_ONLY,
    INVALID,
    BLOCKED,
}

@Immutable
@Serializable
data class Channel(
    val id: String,
    val name: String,
    val rawName: String,
    val url: String,
    val logo: String? = null,
    val tvgId: String? = null,
    val categories: List<String>,
    val country: String,
    val language: String,
    val qualityBadge: String? = null,
    val sourceType: ChannelSourceType,
    val playlistId: String? = null,
    val httpUserAgent: String? = null,
    val httpReferrer: String? = null,
    val isFreeDishHighlight: Boolean = false,
)

@Immutable
@Serializable
data class ImportedPlaylist(
    val id: String,
    val name: String,
    val sourceKind: PlaylistSourceKind,
    val sourceUrl: String? = null,
    val rawContent: String,
    val channelCount: Int,
    val updatedAt: String,
)

@Immutable
@Serializable
data class PlayerPrefs(
    val volume: Float = 0.85f,
    val muted: Boolean = false,
    val usePlaylistHeaders: Boolean = true,
    val pinFavorites: Boolean = false,
)

@Immutable
data class CatalogFilterState(
    val query: String = "",
    val scope: ScopeTab = ScopeTab.ALL,
    val category: String = "ALL",
    val country: String = "ALL",
    val language: String = "ALL",
)

@Immutable
data class CatalogFacets(
    val categories: List<String> = emptyList(),
    val countries: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
)

enum class CatalogSourceStatus {
    LIVE,
    CACHED,
    FALLBACK,
}

@Immutable
data class CatalogSourceMeta(
    val id: String,
    val label: String,
    val status: CatalogSourceStatus,
    val count: Int,
)

@Immutable
data class CatalogMeta(
    val fetchedAt: String,
    val usedFallback: Boolean,
    val sources: List<CatalogSourceMeta>,
)

data class CatalogResult(
    val channels: List<Channel>,
    val meta: CatalogMeta,
)

data class ParseM3uOptions(
    val sourceType: ChannelSourceType,
    val playlistId: String? = null,
    val defaultCountry: String? = null,
    val defaultLanguage: String? = null,
)

data class ParseM3uStats(
    val totalEntries: Int,
    val parsedCount: Int,
    val skippedInvalid: Int,
    val duplicatesRemoved: Int,
)

data class ParseM3uResult(
    val channels: List<Channel>,
    val stats: ParseM3uStats,
)

data class MatchSegment(
    val text: String,
    val match: Boolean,
)

@Immutable
data class QualityLevelOption(
    val index: Int, // -1 for Auto (ABR), else variant index
    val label: String,
    val height: Int,
    val bitrate: Int,
)

@Immutable
data class MediaTrackOption(
    val id: Int,
    val label: String,
    val lang: String? = null,
)

data class StreamHealthResult(
    val url: String,
    val status: StreamHealthStatus,
    val httpStatus: Int? = null,
    val codecs: String? = null,
    val detail: String? = null,
    val checkedAt: String,
)

enum class SsrfErrorCode {
    MISSING_URL,
    INVALID_URL,
    UNSUPPORTED_SCHEME,
    SSRF_BLOCKED,
    REDIRECT_LIMIT,
    UPSTREAM_TIMEOUT,
    UPSTREAM_HTTP_ERROR,
    INVALID_STREAM_CONTENT,
    PAYLOAD_TOO_LARGE,
    UPSTREAM_NETWORK_ERROR,
}

sealed interface SsrfPolicy {
    data object Strict : SsrfPolicy
    data class Test(val allowTestLoopbackPorts: Set<Int>) : SsrfPolicy
}

class SsrfException(
    val code: SsrfErrorCode,
    val httpStatusCode: Int,
    message: String,
    val upstreamStatus: Int? = null,
    cause: Throwable? = null,
) : java.io.IOException(message, cause)

interface CodecSupport {
    fun isHevcSupported(): Boolean
    fun isVideoCodecSupported(codec: String): Boolean
    fun isAudioCodecSupported(codec: String): Boolean
}

enum class PlayerStatus {
    IDLE,
    LOADING,
    READY,
    PLAYING,
    BUFFERING,
    ERROR,
}

@Immutable
data class PlayerErrorState(
    val code: String,
    val title: String,
    val message: String,
    val httpStatus: Int? = null,
    val canRetryAlternateHeaders: Boolean = false,
)

@Immutable
data class PlayerUiState(
    val status: PlayerStatus = PlayerStatus.IDLE,
    val isPlaying: Boolean = false,
    val showLoadingSpinner: Boolean = false,
    val isLive: Boolean = false,
    val behindLive: Boolean = false,
    val isSeekableVod: Boolean = false,
    val currentPositionSec: Long = 0L,
    val durationSec: Long = 0L,
    val bufferedPct: Float = 0f,
    val activeHeight: Int = 0,
    val qualityOptions: List<QualityLevelOption> = emptyList(),
    val selectedQualityIndex: Int = -1,
    val audioTracks: List<MediaTrackOption> = emptyList(),
    val selectedAudioIndex: Int = -1,
    val subtitleTracks: List<MediaTrackOption> = emptyList(),
    val selectedSubtitleIndex: Int = -1,
    val audioHint: String? = null,
    val effectiveUsePlaylistHeaders: Boolean = true,
    val error: PlayerErrorState? = null,
)
