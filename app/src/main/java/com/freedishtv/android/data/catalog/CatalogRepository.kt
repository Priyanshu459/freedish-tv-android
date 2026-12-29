package com.freedishtv.android.data.catalog

import android.content.Context
import com.freedishtv.android.domain.model.CatalogMeta
import com.freedishtv.android.domain.model.CatalogResult
import com.freedishtv.android.domain.model.CatalogSourceMeta
import com.freedishtv.android.domain.model.CatalogSourceStatus
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.ChannelSourceType
import com.freedishtv.android.domain.model.ParseM3uOptions
import com.freedishtv.android.domain.model.ParseM3uStats
import com.freedishtv.android.domain.model.SsrfErrorCode
import com.freedishtv.android.domain.model.SsrfException
import com.freedishtv.android.domain.parser.M3uParser
import com.freedishtv.android.security.SafeNetworkClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.Instant

fun interface AssetProvider {
    fun readAssetText(fileName: String): String
}

class AndroidAssetProvider(context: Context) : AssetProvider {
    private val appContext = context.applicationContext
    override fun readAssetText(fileName: String): String {
        return appContext.assets.open(fileName).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }
}

data class LiveFeedConfig(
    val id: String,
    val label: String,
    val url: String,
    val sourceType: ChannelSourceType,
    val defaultCountry: String,
    val defaultLanguage: String? = null,
)

data class RemotePlaylistFetchResult(
    val name: String,
    val sourceUrl: String,
    val rawContent: String,
    val channels: List<Channel>,
    val stats: ParseM3uStats,
)

class CatalogRepository(
    private val networkClient: SafeNetworkClient,
    private val assetProvider: AssetProvider,
    private val feedConfigs: List<LiveFeedConfig> = DEFAULT_LIVE_FEEDS,
    private val disableLiveFetch: Boolean = false,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val cacheTtlMs: Long = CACHE_TTL_MS,
) {
    private data class CachedCatalog(
        val expiresAtMs: Long,
        val result: CatalogResult,
    )

    private data class FeedFetchOutcome(
        val channels: List<Channel>,
        val sourceMeta: CatalogSourceMeta,
        val usedFallback: Boolean,
    )

    private val mutex = Mutex()
    @Volatile
    private var cache: CachedCatalog? = null
    private var generation: Long = 0L
    private var inflight: CompletableDeferred<CatalogResult>? = null
    @Volatile
    private var cachedFallbackPair: Pair<List<Channel>, List<Channel>>? = null

    fun getFallbackCatalog(): CatalogResult {
        val (freedishFallback, internationalFallback) = loadFallbackChannels()
        val combined = CatalogFilters.mergeChannels(freedishFallback, internationalFallback)
        val capped = CatalogFilters.capCatalogChannels(combined, CatalogFilters.MAX_CATALOG_CHANNELS)
        return CatalogResult(
            channels = capped,
            meta = CatalogMeta(
                fetchedAt = Instant.ofEpochMilli(clockMs()).toString(),
                usedFallback = true,
                sources = listOf(
                    CatalogSourceMeta(
                        id = FEED_ID_IN,
                        label = FEED_LABEL_IN,
                        status = CatalogSourceStatus.FALLBACK,
                        count = freedishFallback.size,
                    ),
                    CatalogSourceMeta(
                        id = FEED_ID_INT,
                        label = FEED_LABEL_INT,
                        status = CatalogSourceStatus.FALLBACK,
                        count = internationalFallback.size,
                    ),
                ),
            ),
        )
    }

    suspend fun getCatalog(forceRefresh: Boolean = false): CatalogResult {
        val existingDeferred: CompletableDeferred<CatalogResult>?
        var createdDeferred: CompletableDeferred<CatalogResult>? = null
        var myGeneration = 0L

        mutex.withLock {
            if (!forceRefresh) {
                val cached = cache
                if (cached != null && clockMs() < cached.expiresAtMs) {
                    return cached.result.copy(
                        meta = cached.result.meta.copy(
                            sources = cached.result.meta.sources.map { source ->
                                if (source.status == CatalogSourceStatus.LIVE) {
                                    source.copy(status = CatalogSourceStatus.CACHED)
                                } else {
                                    source
                                }
                            },
                        ),
                    )
                }
                val currentInflight = inflight
                if (currentInflight != null) {
                    existingDeferred = currentInflight
                    return@withLock
                }
            } else {
                generation += 1L
                cache = null
                inflight = null
            }

            myGeneration = generation
            val deferred = CompletableDeferred<CatalogResult>()
            inflight = deferred
            createdDeferred = deferred
            existingDeferred = null
        }

        if (existingDeferred != null) {
            return existingDeferred.await()
        }

        val deferred = createdDeferred!!
        return try {
            val built = buildCatalog()
            mutex.withLock {
                if (generation == myGeneration) {
                    cache = CachedCatalog(
                        expiresAtMs = clockMs() + cacheTtlMs,
                        result = built,
                    )
                }
                if (inflight === deferred) {
                    inflight = null
                }
            }
            deferred.complete(built)
            built
        } catch (t: Throwable) {
            mutex.withLock {
                if (inflight === deferred) {
                    inflight = null
                }
            }
            deferred.completeExceptionally(t)
            throw t
        }
    }

    suspend fun fetchRemotePlaylist(
        rawUrl: String,
        customName: String? = null,
        playlistId: String? = null,
    ): RemotePlaylistFetchResult {
        val trimmedUrl = rawUrl.trim()
        if (trimmedUrl.isEmpty()) {
            throw SsrfException(
                code = SsrfErrorCode.MISSING_URL,
                httpStatusCode = 400,
                message = "Missing playlist URL.",
            )
        }

        val fetched = networkClient.fetchTextBounded(
            url = trimmedUrl,
            maxBytes = SafeNetworkClient.MAX_PLAYLIST_BYTES,
            timeoutMs = SafeNetworkClient.DEFAULT_TIMEOUT_MS,
            rejectHtmlMimeAndSniff = true,
            headers = mapOf(
                "Accept" to "audio/x-mpegurl, application/vnd.apple.mpegurl, text/plain, */*",
                "User-Agent" to DEFAULT_USER_AGENT,
            ),
        )

        val parsed = M3uParser.parseM3U(
            content = fetched.text,
            options = ParseM3uOptions(
                sourceType = ChannelSourceType.IMPORTED,
                playlistId = playlistId,
            ),
        )

        if (parsed.channels.isEmpty()) {
            throw SsrfException(
                code = SsrfErrorCode.INVALID_STREAM_CONTENT,
                httpStatusCode = 422,
                message = "Playlist contained zero valid HTTP/HTTPS stream channels.",
            )
        }

        return RemotePlaylistFetchResult(
            name = derivePlaylistName(fetched.finalUrl, customName),
            sourceUrl = fetched.finalUrl,
            rawContent = fetched.text,
            channels = parsed.channels,
            stats = parsed.stats,
        )
    }

    private fun loadFallbackChannels(): Pair<List<Channel>, List<Channel>> {
        cachedFallbackPair?.let { return it }

        val freedishRaw = runCatching { assetProvider.readAssetText(ASSET_FREEDISH) }.getOrDefault("")
        val internationalRaw = runCatching { assetProvider.readAssetText(ASSET_INTERNATIONAL) }.getOrDefault("")

        val freedishParsed = M3uParser.parseM3U(
            content = freedishRaw,
            options = ParseM3uOptions(
                sourceType = ChannelSourceType.FREEDISH,
                defaultCountry = "India",
                defaultLanguage = "Hindi",
            ),
        ).channels.filter { CatalogFilters.isAllowedCatalogChannel(it) }

        val internationalParsed = M3uParser.parseM3U(
            content = internationalRaw,
            options = ParseM3uOptions(
                sourceType = ChannelSourceType.INTERNATIONAL,
                defaultCountry = "International",
                defaultLanguage = "English",
            ),
        ).channels.filter { CatalogFilters.isAllowedCatalogChannel(it) }

        val pair = freedishParsed to internationalParsed
        cachedFallbackPair = pair
        return pair
    }

    private suspend fun buildCatalog(): CatalogResult = withContext(Dispatchers.IO) {
        val (freedishFallback, internationalFallback) = loadFallbackChannels()

        val outcomes = coroutineScope {
            feedConfigs.map { feed ->
                val fallback = if (feed.sourceType == ChannelSourceType.FREEDISH) {
                    freedishFallback
                } else {
                    internationalFallback
                }
                async { fetchFeed(feed, fallback) }
            }.awaitAll()
        }

        var combined = emptyList<Channel>()
        for (outcome in outcomes) {
            combined = CatalogFilters.mergeChannels(combined, outcome.channels)
        }

        val cappedChannels = CatalogFilters.capCatalogChannels(combined, CatalogFilters.MAX_CATALOG_CHANNELS)
        val usedFallback = outcomes.any { it.usedFallback }

        CatalogResult(
            channels = cappedChannels,
            meta = CatalogMeta(
                fetchedAt = Instant.ofEpochMilli(clockMs()).toString(),
                usedFallback = usedFallback,
                sources = outcomes.map { it.sourceMeta },
            ),
        )
    }

    private suspend fun fetchFeed(
        feed: LiveFeedConfig,
        fallbackChannels: List<Channel>,
    ): FeedFetchOutcome {
        val safeFallback = fallbackChannels.filter { CatalogFilters.isAllowedCatalogChannel(it) }
        if (disableLiveFetch) {
            return FeedFetchOutcome(
                channels = safeFallback,
                sourceMeta = CatalogSourceMeta(
                    id = feed.id,
                    label = feed.label,
                    status = CatalogSourceStatus.FALLBACK,
                    count = safeFallback.size,
                ),
                usedFallback = true,
            )
        }

        return try {
            val fetched = networkClient.fetchTextBounded(
                url = feed.url,
                maxBytes = SafeNetworkClient.MAX_CATALOG_BYTES,
                timeoutMs = LIVE_FETCH_TIMEOUT_MS,
                rejectHtmlMimeAndSniff = true,
                headers = mapOf(
                    "Accept" to "audio/x-mpegurl, application/vnd.apple.mpegurl, text/plain, */*",
                    "User-Agent" to DEFAULT_USER_AGENT,
                ),
            )

            val parsed = M3uParser.parseM3U(
                content = fetched.text,
                options = ParseM3uOptions(
                    sourceType = feed.sourceType,
                    defaultCountry = feed.defaultCountry,
                    defaultLanguage = feed.defaultLanguage,
                ),
            )

            val filteredLive = parsed.channels.filter { CatalogFilters.isAllowedCatalogChannel(it) }
            if (filteredLive.isEmpty()) {
                throw IllegalStateException("Parsed 0 channels from live feed.")
            }

            val merged = CatalogFilters.mergeChannelsWithPreference(filteredLive, safeFallback)
            FeedFetchOutcome(
                channels = merged,
                sourceMeta = CatalogSourceMeta(
                    id = feed.id,
                    label = feed.label,
                    status = CatalogSourceStatus.LIVE,
                    count = merged.size,
                ),
                usedFallback = false,
            )
        } catch (_: Exception) {
            FeedFetchOutcome(
                channels = safeFallback,
                sourceMeta = CatalogSourceMeta(
                    id = feed.id,
                    label = feed.label,
                    status = CatalogSourceStatus.FALLBACK,
                    count = safeFallback.size,
                ),
                usedFallback = true,
            )
        }
    }

    companion object {
        const val CACHE_TTL_MS = 15L * 60L * 1000L
        const val LIVE_FETCH_TIMEOUT_MS = 8_000L
        const val ASSET_FREEDISH = "fallback_freedish.m3u"
        const val ASSET_INTERNATIONAL = "fallback_international.m3u"
        const val DEFAULT_USER_AGENT = "FreeDish-World-FTA-TV/1.0"

        const val FEED_ID_IN = "iptv-org-in"
        const val FEED_LABEL_IN = "Indian Free Dish & FTA (iptv-org/in)"
        const val FEED_ID_INT = "iptv-org-int"
        const val FEED_LABEL_INT = "International FTA (iptv-org/int)"

        val DEFAULT_LIVE_FEEDS: List<LiveFeedConfig> = listOf(
            LiveFeedConfig(
                id = FEED_ID_IN,
                label = FEED_LABEL_IN,
                url = "https://iptv-org.github.io/iptv/countries/in.m3u",
                sourceType = ChannelSourceType.FREEDISH,
                defaultCountry = "India",
            ),
            LiveFeedConfig(
                id = FEED_ID_INT,
                label = FEED_LABEL_INT,
                url = "https://iptv-org.github.io/iptv/countries/int.m3u",
                sourceType = ChannelSourceType.INTERNATIONAL,
                defaultCountry = "International",
            ),
        )

        fun derivePlaylistName(finalUrl: String, providedName: String?): String {
            val clean = providedName?.trim()
            if (!clean.isNullOrEmpty()) {
                return clean
            }
            val parsed = finalUrl.toHttpUrlOrNull() ?: return "Imported Playlist"
            val lastSeg = parsed.pathSegments.lastOrNull { it.isNotEmpty() }
            if (!lastSeg.isNullOrEmpty()) {
                val stem = lastSeg.replaceFirst(Regex("\\.(m3u8?|txt)$", RegexOption.IGNORE_CASE), "").trim()
                if (stem.isNotEmpty()) {
                    return stem
                }
            }
            return parsed.host.ifEmpty { "Imported Playlist" }
        }
    }
}
