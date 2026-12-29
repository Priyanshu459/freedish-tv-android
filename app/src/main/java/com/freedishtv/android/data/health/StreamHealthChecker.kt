package com.freedishtv.android.data.health

import com.freedishtv.android.domain.model.CodecSupport
import com.freedishtv.android.domain.model.SsrfErrorCode
import com.freedishtv.android.domain.model.SsrfException
import com.freedishtv.android.domain.model.StreamHealthResult
import com.freedishtv.android.domain.model.StreamHealthStatus
import com.freedishtv.android.security.SafeNetworkClient
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.Instant
import java.util.Locale

class StreamHealthChecker(
    private val networkClient: SafeNetworkClient,
    private val codecSupport: CodecSupport,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val cacheTtlMs: Long = CACHE_TTL_MS,
    private val maxCacheEntries: Int = MAX_CACHE_ENTRIES,
) {
    private data class CacheEntry(
        val expiresAtMs: Long,
        val result: StreamHealthResult,
    )

    private val cacheLock = Any()
    private val lruCache = object : LinkedHashMap<String, CacheEntry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean {
            return size > maxCacheEntries
        }
    }

    private val concurrencySemaphore = Semaphore(MAX_CONCURRENCY)

    suspend fun checkStream(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): StreamHealthResult {
        val trimmed = url.trim()
        val nowIso = Instant.ofEpochMilli(clockMs()).toString()
        if (trimmed.isEmpty()) {
            return StreamHealthResult(
                url = url,
                status = StreamHealthStatus.INVALID,
                detail = "Missing stream URL.",
                checkedAt = nowIso,
            )
        }

        val effectiveHeaders = buildProbeHeaders(headers)
        val cacheKey = buildCacheKey(trimmed, effectiveHeaders)
        getCached(cacheKey)?.let { return it }

        val result = concurrencySemaphore.withPermit {
            getCached(cacheKey)?.let { return@withPermit it }
            probeStream(trimmed, effectiveHeaders)
        }
        putCached(cacheKey, result)
        return result
    }

    suspend fun checkStreams(urls: List<String>): List<StreamHealthResult> {
        if (urls.isEmpty()) return emptyList()
        val capped = urls.take(MAX_URLS_PER_BATCH)
        return coroutineScope {
            capped.map { url ->
                async { checkStream(url) }
            }.awaitAll()
        }
    }

    private fun getCached(url: String): StreamHealthResult? {
        synchronized(cacheLock) {
            val entry = lruCache[url] ?: return null
            if (clockMs() >= entry.expiresAtMs) {
                lruCache.remove(url)
                return null
            }
            return entry.result
        }
    }

    private fun putCached(url: String, result: StreamHealthResult) {
        synchronized(cacheLock) {
            lruCache[url] = CacheEntry(
                expiresAtMs = clockMs() + cacheTtlMs,
                result = result,
            )
        }
    }

    private fun buildProbeHeaders(extraHeaders: Map<String, String>): Map<String, String> {
        val headers = linkedMapOf(
            "Accept" to "application/vnd.apple.mpegurl, audio/x-mpegurl, text/plain, */*",
            "User-Agent" to DEFAULT_USER_AGENT,
        )
        for ((rawName, rawValue) in extraHeaders) {
            val name = SafeNetworkClient.sanitizeHeaderName(rawName) ?: continue
            when (name.lowercase(Locale.US)) {
                "user-agent" -> SafeNetworkClient.sanitizeUserAgent(rawValue)?.let { headers["User-Agent"] = it }
                "referer" -> SafeNetworkClient.sanitizeReferrer(rawValue)?.let { headers["Referer"] = it }
            }
        }
        return headers
    }

    private fun buildCacheKey(url: String, headers: Map<String, String>): String {
        val ua = headers["User-Agent"].orEmpty()
        val ref = headers["Referer"].orEmpty()
        return if (ua == DEFAULT_USER_AGENT && ref.isEmpty()) {
            url
        } else {
            "$url|ua=$ua|ref=$ref"
        }
    }

    private suspend fun probeStream(url: String, headers: Map<String, String>): StreamHealthResult {
        val checkedAt = Instant.ofEpochMilli(clockMs()).toString()
        return try {
            val sample = networkClient.fetchHeadSample(
                url = url,
                maxBytes = PROBE_SAMPLE_BYTES,
                timeoutMs = PROBE_TIMEOUT_MS,
                headers = headers,
            )

            val normalizedLead = sample.sampleText
                .removePrefix("\uFEFF")
                .trimStart()

            if (SafeNetworkClient.looksLikeMarkupOrJson(normalizedLead) ||
                !normalizedLead.startsWith("#EXTM3U")
            ) {
                return StreamHealthResult(
                    url = url,
                    status = StreamHealthStatus.INVALID,
                    httpStatus = sample.statusCode,
                    detail = "Response is not a valid HLS M3U8 playlist.",
                    checkedAt = checkedAt,
                )
            }

            val codecAnalysis = analyzeManifestCodecs(sample.sampleText)
            if (codecAnalysis.hevcOnly && !codecSupport.isHevcSupported()) {
                return StreamHealthResult(
                    url = url,
                    status = StreamHealthStatus.HEVC_ONLY,
                    httpStatus = sample.statusCode,
                    codecs = codecAnalysis.codecsSummary,
                    detail = "Stream only offers H.265/HEVC video.",
                    checkedAt = checkedAt,
                )
            }

            StreamHealthResult(
                url = url,
                status = StreamHealthStatus.OK,
                httpStatus = sample.statusCode,
                codecs = codecAnalysis.codecsSummary,
                checkedAt = checkedAt,
            )
        } catch (e: SsrfException) {
            val status = when (e.code) {
                SsrfErrorCode.SSRF_BLOCKED,
                SsrfErrorCode.UNSUPPORTED_SCHEME -> StreamHealthStatus.BLOCKED
                SsrfErrorCode.UPSTREAM_TIMEOUT -> StreamHealthStatus.TIMEOUT
                SsrfErrorCode.MISSING_URL,
                SsrfErrorCode.INVALID_URL,
                SsrfErrorCode.INVALID_STREAM_CONTENT -> StreamHealthStatus.INVALID
                SsrfErrorCode.UPSTREAM_HTTP_ERROR,
                SsrfErrorCode.REDIRECT_LIMIT,
                SsrfErrorCode.PAYLOAD_TOO_LARGE,
                SsrfErrorCode.UPSTREAM_NETWORK_ERROR -> StreamHealthStatus.DEAD
            }
            StreamHealthResult(
                url = url,
                status = status,
                httpStatus = e.upstreamStatus,
                detail = e.message,
                checkedAt = checkedAt,
            )
        } catch (e: Exception) {
            StreamHealthResult(
                url = url,
                status = StreamHealthStatus.DEAD,
                detail = e.message ?: "Stream probe failed.",
                checkedAt = checkedAt,
            )
        }
    }

    private data class CodecAnalysis(
        val hevcOnly: Boolean,
        val codecsSummary: String?,
    )

    private fun analyzeManifestCodecs(manifestText: String): CodecAnalysis {
        val codecEntries = CODECS_ATTR_REGEX.findAll(manifestText)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .toList()

        if (codecEntries.isEmpty()) {
            return CodecAnalysis(hevcOnly = false, codecsSummary = null)
        }

        val summary = codecEntries.take(4).joinToString(" | ")
        var hasHevc = false
        var hasSupportedNonHevcVideo = false

        for (entry in codecEntries) {
            for (rawPart in entry.split(',')) {
                val codec = rawPart.trim()
                if (codec.isEmpty()) continue
                if (HEVC_CODEC_REGEX.containsMatchIn(codec)) {
                    hasHevc = true
                } else if (NON_HEVC_VIDEO_CODEC_REGEX.containsMatchIn(codec)) {
                    if (codecSupport.isVideoCodecSupported(codec)) {
                        hasSupportedNonHevcVideo = true
                    }
                }
            }
        }

        return CodecAnalysis(
            hevcOnly = hasHevc && !hasSupportedNonHevcVideo,
            codecsSummary = summary,
        )
    }

    companion object {
        const val MAX_URLS_PER_BATCH = 20
        const val MAX_CONCURRENCY = 5
        const val PROBE_TIMEOUT_MS = 4_000L
        const val PROBE_SAMPLE_BYTES = 64L * 1024L
        const val CACHE_TTL_MS = 5L * 60L * 1000L
        const val MAX_CACHE_ENTRIES = 500
        private const val DEFAULT_USER_AGENT = "FreeDish-World-FTA-TV/1.0"

        private val CODECS_ATTR_REGEX = Regex("CODECS=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
        private val HEVC_CODEC_REGEX = Regex("^(hvc1|hev1)\\b", RegexOption.IGNORE_CASE)
        private val NON_HEVC_VIDEO_CODEC_REGEX = Regex("^(avc1|avc3|vp09|vp9|av01)\\b", RegexOption.IGNORE_CASE)
    }
}
