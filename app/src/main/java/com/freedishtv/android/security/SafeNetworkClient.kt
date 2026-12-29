package com.freedishtv.android.security

import com.freedishtv.android.domain.model.SsrfErrorCode
import com.freedishtv.android.domain.model.SsrfException
import com.freedishtv.android.domain.model.SsrfPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class BoundedFetchResult(
    val finalUrl: String,
    val statusCode: Int,
    val contentType: String,
    val text: String,
)

data class HeadSampleResult(
    val finalUrl: String,
    val statusCode: Int,
    val contentType: String,
    val sampleText: String,
)

class SafeNetworkClient(
    private val policy: SsrfPolicy = SsrfPolicy.Strict,
    dnsResolver: (String) -> List<InetAddress> = { host ->
        InetAddress.getAllByName(host).toList()
    },
    defaultTimeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {

    private val redirectInterceptor = Interceptor { chain ->
        var currentRequest = chain.request()
        SsrfValidator.validateUrl(currentRequest.url.toString(), policy)

        for (hop in 0..MAX_REDIRECTS) {
            val response = chain.proceed(currentRequest)
            if (response.code !in REDIRECT_STATUS_CODES) {
                return@Interceptor response
            }

            val location = response.header("Location")?.trim()
            val statusCode = response.code
            response.close()

            if (hop >= MAX_REDIRECTS) {
                throw SsrfException(
                    code = SsrfErrorCode.REDIRECT_LIMIT,
                    httpStatusCode = 502,
                    message = "Exceeded maximum redirect limit ($MAX_REDIRECTS).",
                )
            }

            if (location.isNullOrEmpty()) {
                throw SsrfException(
                    code = SsrfErrorCode.UPSTREAM_NETWORK_ERROR,
                    httpStatusCode = 502,
                    message = "Upstream returned redirect status $statusCode without a Location header.",
                )
            }

            val nextHttpUrl = resolveRedirectLocation(currentRequest.url, location)
            SsrfValidator.validateUrl(nextHttpUrl.toString(), policy)

            val nextBuilder = currentRequest.newBuilder().url(nextHttpUrl)
            if (statusCode == 303 && !currentRequest.method.equals("HEAD", ignoreCase = true)) {
                nextBuilder.method("GET", null)
                nextBuilder.removeHeader("Content-Length")
                nextBuilder.removeHeader("Content-Type")
                nextBuilder.removeHeader("Transfer-Encoding")
            }

            if (!isSameOrigin(currentRequest.url, nextHttpUrl)) {
                nextBuilder.removeHeader("Authorization")
                nextBuilder.removeHeader("Cookie")
                nextBuilder.removeHeader("Proxy-Authorization")
            }

            currentRequest = nextBuilder.build()
        }

        throw SsrfException(
            code = SsrfErrorCode.REDIRECT_LIMIT,
            httpStatusCode = 502,
            message = "Exceeded maximum redirect limit ($MAX_REDIRECTS).",
        )
    }

    private val imageMimeInterceptor = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        if (response.code in REDIRECT_STATUS_CODES) {
            return@Interceptor response
        }
        val mimeType = extractMimeType(response.header("Content-Type"))
        if (isRejectedMimeType(mimeType)) {
            response.close()
            throw SsrfException(
                code = SsrfErrorCode.INVALID_STREAM_CONTENT,
                httpStatusCode = 502,
                message = "Rejected image content type \"$mimeType\".",
            )
        }
        response
    }

    private val hlsManifestByteCapInterceptor = Interceptor { chain ->
        val response = chain.proceed(chain.request())
        if (response.code in REDIRECT_STATUS_CODES) {
            return@Interceptor response
        }
        val path = response.request.url.encodedPath.lowercase(Locale.US)
        val mimeType = extractMimeType(response.header("Content-Type"))
        if (!isHlsManifestResponse(path, mimeType)) {
            return@Interceptor response
        }

        val declaredLength = response.header("Content-Length")?.trim()?.toLongOrNull()
        if (declaredLength != null && declaredLength > MAX_CATALOG_BYTES) {
            response.close()
            throw SsrfException(
                code = SsrfErrorCode.PAYLOAD_TOO_LARGE,
                httpStatusCode = 502,
                message = "HLS manifest exceeds the $MAX_CATALOG_BYTES byte maximum size limit.",
            )
        }

        val body = response.body ?: return@Interceptor response
        val cappedSource = object : ForwardingSource(body.source()) {
            private var totalRead = 0L

            override fun read(sink: Buffer, byteCount: Long): Long {
                val read = super.read(sink, byteCount)
                if (read > 0L) {
                    totalRead += read
                    if (totalRead > MAX_CATALOG_BYTES) {
                        throw SsrfException(
                            code = SsrfErrorCode.PAYLOAD_TOO_LARGE,
                            httpStatusCode = 502,
                            message = "HLS manifest exceeds the $MAX_CATALOG_BYTES byte maximum size limit.",
                        )
                    }
                }
                return read
            }
        }
        response.newBuilder()
            .body(cappedSource.buffer().asResponseBody(body.contentType(), body.contentLength()))
            .build()
    }

    private val streamingConnectionPool = ConnectionPool(
        CONNECTION_POOL_MAX_IDLE,
        CONNECTION_POOL_KEEP_ALIVE_MINUTES,
        TimeUnit.MINUTES,
    )

    private val streamingDispatcher = Dispatcher().apply {
        maxRequests = DEFAULT_MAX_REQUESTS
        maxRequestsPerHost = DEFAULT_MAX_REQUESTS_PER_HOST
    }

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectionPool(streamingConnectionPool)
        .dispatcher(streamingDispatcher)
        .dns(SsrfDns(policy, dnsResolver))
        .connectTimeout(defaultTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(defaultTimeoutMs, TimeUnit.MILLISECONDS)
        .writeTimeout(defaultTimeoutMs, TimeUnit.MILLISECONDS)
        .addInterceptor(redirectInterceptor)
        .build()

    val imageOkHttpClient: OkHttpClient = okHttpClient.newBuilder()
        .addInterceptor(imageMimeInterceptor)
        .build()

    val hlsOkHttpClient: OkHttpClient = okHttpClient.newBuilder()
        .addInterceptor(hlsManifestByteCapInterceptor)
        .build()

    suspend fun fetchTextBounded(
        url: String,
        maxBytes: Long,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        rejectHtmlMimeAndSniff: Boolean = true,
        headers: Map<String, String> = emptyMap(),
    ): BoundedFetchResult = withContext(Dispatchers.IO) {
        val validated = SsrfValidator.validateUrl(url, policy)
        val request = buildRequest(validated.httpUrl, headers)
        val client = clientWithTimeout(timeoutMs)
        val call = client.newCall(request)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }

        try {
            val response: Response = call.execute()
            response.use { res ->
                if (res.code >= 400) {
                    throw SsrfException(
                        code = SsrfErrorCode.UPSTREAM_HTTP_ERROR,
                        httpStatusCode = 502,
                        message = "Upstream server returned HTTP ${res.code}.",
                        upstreamStatus = res.code,
                    )
                }

                val mimeType = extractMimeType(res.header("Content-Type"))
                if (rejectHtmlMimeAndSniff && isRejectedMimeType(mimeType)) {
                    throw SsrfException(
                        code = SsrfErrorCode.INVALID_STREAM_CONTENT,
                        httpStatusCode = 502,
                        message = "Upstream returned unsupported content type \"$mimeType\".",
                    )
                }

                val declaredLength = res.header("Content-Length")?.trim()?.toLongOrNull()
                if (declaredLength != null && declaredLength > maxBytes) {
                    throw SsrfException(
                        code = SsrfErrorCode.PAYLOAD_TOO_LARGE,
                        httpStatusCode = 502,
                        message = "Payload exceeds the $maxBytes byte maximum size limit.",
                    )
                }

                val body = res.body
                val text = if (body == null) {
                    ""
                } else {
                    readBodyTextBounded(
                        stream = body.byteStream(),
                        maxBytes = maxBytes,
                        rejectMarkupSniff = rejectHtmlMimeAndSniff,
                        onAbort = { call.cancel() },
                    )
                }

                if (rejectHtmlMimeAndSniff && looksLikeMarkupOrJson(text)) {
                    throw SsrfException(
                        code = SsrfErrorCode.INVALID_STREAM_CONTENT,
                        httpStatusCode = 502,
                        message = "Upstream returned HTML, XML, SVG, script, or JSON instead of a valid stream.",
                    )
                }

                BoundedFetchResult(
                    finalUrl = res.request.url.toString(),
                    statusCode = res.code,
                    contentType = mimeType,
                    text = text,
                )
            }
        } catch (e: SsrfException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw SsrfException(
                code = SsrfErrorCode.UPSTREAM_TIMEOUT,
                httpStatusCode = 504,
                message = "Upstream request timed out.",
                cause = e,
            )
        } catch (e: InterruptedIOException) {
            throw SsrfException(
                code = SsrfErrorCode.UPSTREAM_TIMEOUT,
                httpStatusCode = 504,
                message = "Upstream request timed out.",
                cause = e,
            )
        } catch (e: IOException) {
            throw SsrfException(
                code = SsrfErrorCode.UPSTREAM_NETWORK_ERROR,
                httpStatusCode = 502,
                message = "Upstream connection failed: ${e.message ?: "network error"}",
                cause = e,
            )
        } finally {
            cancelHandle?.dispose()
        }
    }

    suspend fun fetchHeadSample(
        url: String,
        maxBytes: Long = DEFAULT_SAMPLE_MAX_BYTES,
        timeoutMs: Long = DEFAULT_SAMPLE_TIMEOUT_MS,
        headers: Map<String, String> = emptyMap(),
    ): HeadSampleResult = withContext(Dispatchers.IO) {
        val validated = SsrfValidator.validateUrl(url, policy)
        val request = buildRequest(validated.httpUrl, headers)
        val client = clientWithTimeout(timeoutMs)
        val call = client.newCall(request)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }

        try {
            val response: Response = call.execute()
            response.use { res ->
                if (res.code >= 400) {
                    throw SsrfException(
                        code = SsrfErrorCode.UPSTREAM_HTTP_ERROR,
                        httpStatusCode = 502,
                        message = "HTTP ${res.code}",
                        upstreamStatus = res.code,
                    )
                }

                val mimeType = extractMimeType(res.header("Content-Type"))
                if (isRejectedMimeType(mimeType)) {
                    throw SsrfException(
                        code = SsrfErrorCode.INVALID_STREAM_CONTENT,
                        httpStatusCode = 502,
                        message = "Unsupported content type \"$mimeType\"",
                    )
                }

                val body = res.body
                val sampleText = if (body == null) {
                    ""
                } else {
                    readSampleTextUpTo(
                        stream = body.byteStream(),
                        maxBytes = maxBytes,
                        onStop = { call.cancel() },
                    )
                }

                HeadSampleResult(
                    finalUrl = res.request.url.toString(),
                    statusCode = res.code,
                    contentType = mimeType,
                    sampleText = sampleText,
                )
            }
        } catch (e: SsrfException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw SsrfException(
                code = SsrfErrorCode.UPSTREAM_TIMEOUT,
                httpStatusCode = 504,
                message = "Upstream request timed out.",
                cause = e,
            )
        } catch (e: InterruptedIOException) {
            throw SsrfException(
                code = SsrfErrorCode.UPSTREAM_TIMEOUT,
                httpStatusCode = 504,
                message = "Upstream request timed out.",
                cause = e,
            )
        } catch (e: IOException) {
            throw SsrfException(
                code = SsrfErrorCode.UPSTREAM_NETWORK_ERROR,
                httpStatusCode = 502,
                message = "Upstream connection failed: ${e.message ?: "network error"}",
                cause = e,
            )
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun clientWithTimeout(timeoutMs: Long): OkHttpClient {
        val safeMs = timeoutMs.coerceAtLeast(100L)
        return okHttpClient.newBuilder()
            .connectTimeout(safeMs, TimeUnit.MILLISECONDS)
            .readTimeout(safeMs, TimeUnit.MILLISECONDS)
            .writeTimeout(safeMs, TimeUnit.MILLISECONDS)
            .callTimeout(safeMs, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun buildRequest(httpUrl: HttpUrl, headers: Map<String, String>): Request {
        val builder = Request.Builder().url(httpUrl).get()
        for ((rawName, rawValue) in headers) {
            val name = sanitizeHeaderName(rawName) ?: continue
            val value = when (name.lowercase(Locale.US)) {
                "user-agent" -> sanitizeUserAgent(rawValue)
                "referer" -> sanitizeReferrer(rawValue)
                else -> sanitizeHeaderValue(rawValue)
            } ?: continue
            builder.header(name, value)
        }
        return builder.build()
    }

    private fun resolveRedirectLocation(baseUrl: HttpUrl, location: String): HttpUrl {
        val resolved = baseUrl.resolve(location)
        if (resolved != null) {
            return resolved
        }
        // Check if location uses a disallowed scheme (e.g., file://, javascript:, ftp:)
        if (SCHEME_PREFIX_REGEX.containsMatchIn(location)) {
            SsrfValidator.validateUrl(location, policy)
        }
        throw SsrfException(
            code = SsrfErrorCode.UPSTREAM_NETWORK_ERROR,
            httpStatusCode = 502,
            message = "Upstream returned a malformed redirect Location header.",
        )
    }

    private fun isSameOrigin(a: HttpUrl, b: HttpUrl): Boolean {
        return a.scheme == b.scheme &&
            a.host.equals(b.host, ignoreCase = true) &&
            a.port == b.port
    }

    private fun readBodyTextBounded(
        stream: java.io.InputStream,
        maxBytes: Long,
        rejectMarkupSniff: Boolean,
        onAbort: () -> Unit,
    ): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var totalBytes = 0L
        var sniffChecked = false

        while (true) {
            val read = stream.read(buffer)
            if (read == -1) break
            if (read == 0) continue

            totalBytes += read
            if (totalBytes > maxBytes) {
                onAbort()
                throw SsrfException(
                    code = SsrfErrorCode.PAYLOAD_TOO_LARGE,
                    httpStatusCode = 502,
                    message = "Payload exceeds the $maxBytes byte maximum size limit.",
                )
            }
            out.write(buffer, 0, read)

            if (rejectMarkupSniff && !sniffChecked && out.size() >= LEAD_PEEK_BYTES) {
                sniffChecked = true
                val lead = out.toByteArray().copyOfRange(0, LEAD_PEEK_BYTES).toString(Charsets.UTF_8)
                if (looksLikeMarkupOrJson(lead)) {
                    onAbort()
                    throw SsrfException(
                        code = SsrfErrorCode.INVALID_STREAM_CONTENT,
                        httpStatusCode = 502,
                        message = "Upstream returned HTML, XML, SVG, script, or JSON instead of a valid stream.",
                    )
                }
            }
        }

        return out.toByteArray().toString(Charsets.UTF_8)
    }

    private fun readSampleTextUpTo(
        stream: java.io.InputStream,
        maxBytes: Long,
        onStop: () -> Unit,
    ): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var totalBytes = 0L

        try {
            while (totalBytes < maxBytes) {
                val toRead = minOf(buffer.size.toLong(), maxBytes - totalBytes).toInt()
                val read = stream.read(buffer, 0, toRead)
                if (read == -1) break
                if (read == 0) continue
                out.write(buffer, 0, read)
                totalBytes += read
            }
        } catch (e: IOException) {
            if (out.size() == 0) {
                throw e
            }
        } finally {
            if (totalBytes >= maxBytes) {
                onStop()
            }
        }

        return out.toByteArray().toString(Charsets.UTF_8)
    }

    companion object {
        const val MAX_REDIRECTS = 5
        const val DEFAULT_TIMEOUT_MS = 10_000L
        const val DEFAULT_MAX_REQUESTS = 64
        const val DEFAULT_MAX_REQUESTS_PER_HOST = 12
        const val CONNECTION_POOL_MAX_IDLE = 16
        const val CONNECTION_POOL_KEEP_ALIVE_MINUTES = 5L
        const val DEFAULT_SAMPLE_MAX_BYTES = 64L * 1024L
        const val DEFAULT_SAMPLE_TIMEOUT_MS = 4_000L
        const val MAX_PLAYLIST_BYTES = 5L * 1024L * 1024L
        const val MAX_CATALOG_BYTES = 10L * 1024L * 1024L
        const val MAX_USER_AGENT_LENGTH = 512
        const val MAX_REFERER_LENGTH = 2048
        private const val LEAD_PEEK_BYTES = 4096

        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
        private val SCHEME_PREFIX_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

        val REJECTED_MIME_PREFIXES: List<String> = listOf(
            "text/html",
            "application/xhtml+xml",
            "application/json",
            "application/xml",
            "text/xml",
            "image/svg+xml",
            "application/javascript",
            "text/javascript",
            "application/ecmascript",
            "text/ecmascript",
            "application/pdf",
            "text/css",
            "application/x-shockwave-flash",
        )

        fun extractMimeType(contentTypeHeader: String?): String {
            if (contentTypeHeader.isNullOrBlank()) return ""
            return contentTypeHeader.substringBefore(';').trim().lowercase(Locale.US)
        }

        fun isRejectedMimeType(mimeType: String): Boolean {
            if (mimeType.isEmpty()) return false
            val lower = mimeType.lowercase(Locale.US)
            return REJECTED_MIME_PREFIXES.any { lower.startsWith(it) }
        }

        fun isHlsManifestResponse(encodedPath: String, mimeType: String): Boolean {
            val lowerPath = encodedPath.lowercase(Locale.US)
            if (lowerPath.endsWith(".m3u8") || lowerPath.endsWith(".m3u")) {
                return true
            }
            val lowerMime = mimeType.lowercase(Locale.US)
            return lowerMime.startsWith("application/vnd.apple.mpegurl") ||
                lowerMime.startsWith("application/x-mpegurl") ||
                lowerMime.startsWith("audio/mpegurl") ||
                lowerMime.startsWith("audio/x-mpegurl") ||
                lowerMime.startsWith("text/")
        }

        fun looksLikeMarkupOrJson(text: String): Boolean {
            val trimmed = text
                .removePrefix("\uFEFF")
                .trimStart()
                .lowercase(Locale.US)
            return trimmed.startsWith("<!doctype") ||
                trimmed.startsWith("<html") ||
                trimmed.startsWith("<?xml") ||
                trimmed.startsWith("<svg") ||
                trimmed.startsWith("<script") ||
                trimmed.startsWith("{")
        }

        fun sanitizeHeaderName(rawName: String?): String? {
            if (rawName.isNullOrBlank()) return null
            val clean = sanitizeHeaderValue(rawName) ?: return null
            if (clean.any { it == ':' || it.isWhitespace() }) return null
            return clean
        }

        fun sanitizeHeaderValue(rawValue: String?): String? {
            if (rawValue == null) return null
            val sb = StringBuilder(rawValue.length)
            for (ch in rawValue) {
                val code = ch.code
                if (code >= 0x20 && code != 0x7f) {
                    sb.append(ch)
                }
            }
            val clean = sb.toString().trim()
            return clean.ifEmpty { null }
        }

        fun sanitizeUserAgent(rawUa: String?): String? {
            val clean = sanitizeHeaderValue(rawUa) ?: return null
            return clean.take(MAX_USER_AGENT_LENGTH).ifEmpty { null }
        }

        fun sanitizeReferrer(rawRef: String?): String? {
            if (rawRef == null) return null
            val clean = sanitizeHeaderValue(rawRef) ?: return null
            if (clean.length > MAX_REFERER_LENGTH) return null
            if (SsrfValidator.hasControlOrWhitespace(clean)) return null
            return try {
                val validated = SsrfValidator.validateUrl(clean, SsrfPolicy.Strict)
                val normalized = validated.normalizedUrl
                if (normalized.length <= MAX_REFERER_LENGTH) normalized else null
            } catch (_: SsrfException) {
                null
            }
        }
    }
}
