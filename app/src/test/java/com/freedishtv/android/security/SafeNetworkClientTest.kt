package com.freedishtv.android.security

import com.freedishtv.android.domain.model.SsrfErrorCode
import com.freedishtv.android.domain.model.SsrfException
import com.freedishtv.android.domain.model.SsrfPolicy
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SafeNetworkClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun testClient(
        policy: SsrfPolicy = SsrfPolicy.Test(setOf(server.port)),
        dnsResolver: (String) -> List<InetAddress> = { host ->
            InetAddress.getAllByName(host).toList()
        },
        timeoutMs: Long = SafeNetworkClient.DEFAULT_TIMEOUT_MS,
    ): SafeNetworkClient {
        return SafeNetworkClient(
            policy = policy,
            dnsResolver = dnsResolver,
            defaultTimeoutMs = timeoutMs,
        )
    }

    private fun assertSsrfThrows(expectedCode: SsrfErrorCode, block: suspend () -> Unit) {
        try {
            runBlocking { block() }
            fail("Expected SsrfException($expectedCode)")
        } catch (e: SsrfException) {
            assertEquals(expectedCode, e.code)
        }
    }

    @Test
    fun okHttpClientDisablesSystemProxySilentRetriesAndAutoRedirects() {
        val client = SafeNetworkClient(policy = SsrfPolicy.Strict)
        assertEquals(Proxy.NO_PROXY, client.okHttpClient.proxy)
        assertFalse(client.okHttpClient.retryOnConnectionFailure)
        assertFalse(client.okHttpClient.followRedirects)
        assertFalse(client.okHttpClient.followSslRedirects)
    }

    @Test
    fun okHttpClientConfiguresStreamingDispatcherAndPreservesSecurityFlags() {
        val client = SafeNetworkClient(policy = SsrfPolicy.Strict)
        assertEquals(64, client.okHttpClient.dispatcher.maxRequests)
        assertEquals(12, client.okHttpClient.dispatcher.maxRequestsPerHost)
        assertFalse(client.okHttpClient.retryOnConnectionFailure)
        assertEquals(Proxy.NO_PROXY, client.okHttpClient.proxy)
        assertFalse(client.okHttpClient.followRedirects)
        assertFalse(client.okHttpClient.followSslRedirects)
    }

    @Test
    fun blocksDnsRebindingToLoopbackAndMetadataAndMixedRecords() {
        val loopbackIp = InetAddress.getByAddress("rebind.example.com", byteArrayOf(127, 0, 0, 1))
        val metadataIp = InetAddress.getByAddress("rebind.example.com", byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))
        val publicIp = InetAddress.getByAddress("rebind.example.com", byteArrayOf(93, 184.toByte(), 216.toByte(), 34))

        // Public domain resolving to 127.0.0.1 is blocked even under SsrfPolicy.Test(setOf(server.port))
        val rebindLoopbackClient = testClient(
            policy = SsrfPolicy.Test(setOf(server.port)),
            dnsResolver = { listOf(loopbackIp) },
        )
        assertSsrfThrows(SsrfErrorCode.SSRF_BLOCKED) {
            rebindLoopbackClient.fetchTextBounded(
                url = "http://rebind.example.com:${server.port}/playlist.m3u8",
                maxBytes = 1024 * 1024,
            )
        }

        // Public domain resolving to 169.254.169.254 is blocked
        val rebindMetadataClient = testClient(
            policy = SsrfPolicy.Strict,
            dnsResolver = { listOf(metadataIp) },
        )
        assertSsrfThrows(SsrfErrorCode.SSRF_BLOCKED) {
            rebindMetadataClient.fetchTextBounded(
                url = "https://rebind.example.com/playlist.m3u8",
                maxBytes = 1024 * 1024,
            )
        }

        // Mixed DNS response containing one public IP and one private IP must still fail
        val mixedDnsClient = testClient(
            policy = SsrfPolicy.Strict,
            dnsResolver = { listOf(publicIp, metadataIp) },
        )
        assertSsrfThrows(SsrfErrorCode.SSRF_BLOCKED) {
            mixedDnsClient.fetchTextBounded(
                url = "https://dual.example.com/playlist.m3u8",
                maxBytes = 1024 * 1024,
            )
        }

        // TOCTOU simulation on SsrfDns: first lookup public, second lookup 127.0.0.1
        val callCount = AtomicInteger(0)
        val toctouDns = SsrfDns(policy = SsrfPolicy.Test(setOf(server.port))) {
            if (callCount.incrementAndGet() == 1) listOf(publicIp) else listOf(loopbackIp)
        }
        assertEquals(listOf(publicIp), toctouDns.lookup("toctou.example.com"))
        try {
            toctouDns.lookup("toctou.example.com")
            fail("Expected SsrfException on rebound second DNS lookup")
        } catch (e: SsrfException) {
            assertEquals(SsrfErrorCode.SSRF_BLOCKED, e.code)
        }
    }

    @Test
    fun blocksRedirectsToLoopbackMetadataAndFileScheme() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/to-loopback" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "http://127.0.0.1:65432/secret.m3u8")
                    "/to-metadata" -> MockResponse()
                        .setResponseCode(307)
                        .addHeader("Location", "http://169.254.169.254/latest/meta-data/")
                    "/to-file" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "file:///etc/passwd")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = testClient()
        assertSsrfThrows(SsrfErrorCode.SSRF_BLOCKED) {
            client.fetchTextBounded("http://127.0.0.1:${server.port}/to-loopback", 65536)
        }
        assertSsrfThrows(SsrfErrorCode.SSRF_BLOCKED) {
            client.fetchTextBounded("http://127.0.0.1:${server.port}/to-metadata", 65536)
        }
        assertSsrfThrows(SsrfErrorCode.UNSUPPORTED_SCHEME) {
            client.fetchTextBounded("http://127.0.0.1:${server.port}/to-file", 65536)
        }
    }

    @Test
    fun enforcesRedirectLimitAndResolvesRelativeRedirectsCleanly() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: "/"
                return when {
                    path.startsWith("/loop/") -> {
                        val step = path.removePrefix("/loop/").toInt()
                        MockResponse()
                            .setResponseCode(302)
                            .addHeader("Location", "/loop/${step + 1}")
                    }
                    path == "/rel-start" -> MockResponse()
                        .setResponseCode(301)
                        .addHeader("Location", "/nested/hop2")
                    path == "/nested/hop2" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Location", "final.m3u8?v=2")
                    path == "/nested/final.m3u8?v=2" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody("#EXTM3U\n#EXTINF:-1,Redirected\nhttps://cdn.example.com/live.m3u8\n")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = testClient()

        // 6 hops > MAX_REDIRECTS (5) -> REDIRECT_LIMIT
        assertSsrfThrows(SsrfErrorCode.REDIRECT_LIMIT) {
            client.fetchTextBounded("http://127.0.0.1:${server.port}/loop/0", 65536)
        }

        // Relative redirects resolve cleanly and update finalUrl
        val result = client.fetchTextBounded("http://127.0.0.1:${server.port}/rel-start", 65536)
        assertEquals("http://127.0.0.1:${server.port}/nested/final.m3u8?v=2", result.finalUrl)
        assertTrue(result.text.contains("#EXTM3U"))
    }

    @Test
    fun rejectsDisallowedMimeTypesAndDisguisedMarkupOrJsonPayloads() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/mime-html" -> MockResponse().addHeader("Content-Type", "text/html; charset=utf-8").setBody("#EXTM3U")
                    "/mime-json" -> MockResponse().addHeader("Content-Type", "application/json").setBody("{\"ok\":false}")
                    "/mime-xml" -> MockResponse().addHeader("Content-Type", "application/xml").setBody("<err/>")
                    "/mime-svg" -> MockResponse().addHeader("Content-Type", "image/svg+xml").setBody("<svg/>")
                    "/mime-js" -> MockResponse().addHeader("Content-Type", "application/javascript").setBody("alert(1)")
                    "/mime-pdf" -> MockResponse().addHeader("Content-Type", "application/pdf").setBody("%PDF-1.4")
                    "/sniff-doctype" -> MockResponse().addHeader("Content-Type", "text/plain").setBody("\uFEFF  \n<!DOCTYPE html><html></html>")
                    "/sniff-html" -> MockResponse().addHeader("Content-Type", "text/plain").setBody("  <html><body>blocked</body></html>")
                    "/sniff-xml" -> MockResponse().addHeader("Content-Type", "text/plain").setBody("<?xml version=\"1.0\"?><err/>")
                    "/sniff-svg" -> MockResponse().addHeader("Content-Type", "text/plain").setBody(" <svg onload=alert(1)>")
                    "/sniff-script" -> MockResponse().addHeader("Content-Type", "application/octet-stream").setBody("<script>alert(1)</script>")
                    "/sniff-json" -> MockResponse().addHeader("Content-Type", "text/plain").setBody("  {\"error\":\"expired\"}")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = testClient()
        val paths = listOf(
            "/mime-html",
            "/mime-json",
            "/mime-xml",
            "/mime-svg",
            "/mime-js",
            "/mime-pdf",
            "/sniff-doctype",
            "/sniff-html",
            "/sniff-xml",
            "/sniff-svg",
            "/sniff-script",
            "/sniff-json",
        )
        for (path in paths) {
            assertSsrfThrows(SsrfErrorCode.INVALID_STREAM_CONTENT) {
                client.fetchTextBounded("http://127.0.0.1:${server.port}$path", 65536)
            }
        }

        // imageOkHttpClient also rejects SVG and HTML MIME responses
        val svgCall = client.imageOkHttpClient.newCall(
            Request.Builder().url("http://127.0.0.1:${server.port}/mime-svg").build(),
        )
        try {
            svgCall.execute()
            fail("Expected SsrfException for SVG image MIME")
        } catch (e: SsrfException) {
            assertEquals(SsrfErrorCode.INVALID_STREAM_CONTENT, e.code)
        }
    }

    @Test
    fun imageOkHttpClientFollowsHtmlRedirectToValidPngWhileBlockingSvgAndSsrfRedirects() {
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/redirect-html-to-png" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Content-Type", "text/html; charset=utf-8")
                        .addHeader("Location", "/logo.png")
                    "/logo.png" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "image/png")
                        .setBody(okio.Buffer().write(pngBytes))
                    "/redirect-to-svg" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Content-Type", "text/html")
                        .addHeader("Location", "/logo.svg")
                    "/logo.svg" -> MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Type", "image/svg+xml")
                        .setBody("<svg xmlns=\"http://www.w3.org/2000/svg\"/>")
                    "/redirect-to-metadata" -> MockResponse()
                        .setResponseCode(302)
                        .addHeader("Content-Type", "text/html")
                        .addHeader("Location", "http://169.254.169.254/logo.png")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = testClient()
        val okRes = client.imageOkHttpClient.newCall(
            Request.Builder().url("http://127.0.0.1:${server.port}/redirect-html-to-png").build(),
        ).execute()
        okRes.use { res ->
            assertEquals(200, res.code)
            assertEquals("image/png", SafeNetworkClient.extractMimeType(res.header("Content-Type")))
            assertTrue(pngBytes.contentEquals(res.body!!.bytes()))
        }

        try {
            client.imageOkHttpClient.newCall(
                Request.Builder().url("http://127.0.0.1:${server.port}/redirect-to-svg").build(),
            ).execute()
            fail("Expected SsrfException for final image/svg+xml target")
        } catch (e: SsrfException) {
            assertEquals(SsrfErrorCode.INVALID_STREAM_CONTENT, e.code)
        }

        try {
            client.imageOkHttpClient.newCall(
                Request.Builder().url("http://127.0.0.1:${server.port}/redirect-to-metadata").build(),
            ).execute()
            fail("Expected SsrfException for SSRF redirect target")
        } catch (e: SsrfException) {
            assertEquals(SsrfErrorCode.SSRF_BLOCKED, e.code)
        }
    }

    @Test
    fun enforcesStreamingByteCapWithAndWithoutContentLength() = runBlocking {
        val maxBytes = 4096L
        val exactPayload = "#EXTM3U\n" + "A".repeat((maxBytes - 8).toInt())
        val overPayload = "#EXTM3U\n" + "B".repeat((maxBytes - 8 + 1).toInt())

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/cl-over" -> MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody(overPayload) // sets Content-Length = 4097
                    "/chunked-exact" -> MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setChunkedBody(exactPayload, 512)
                    "/chunked-over" -> MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setChunkedBody(overPayload, 512)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = testClient()

        // Declared Content-Length > maxBytes fails immediately
        assertSsrfThrows(SsrfErrorCode.PAYLOAD_TOO_LARGE) {
            client.fetchTextBounded("http://127.0.0.1:${server.port}/cl-over", maxBytes)
        }

        // Chunked exact maxBytes succeeds
        val exactRes = client.fetchTextBounded("http://127.0.0.1:${server.port}/chunked-exact", maxBytes)
        assertEquals(maxBytes.toInt(), exactRes.text.toByteArray(Charsets.UTF_8).size)

        // Chunked maxBytes + 1 fails with PAYLOAD_TOO_LARGE
        assertSsrfThrows(SsrfErrorCode.PAYLOAD_TOO_LARGE) {
            client.fetchTextBounded("http://127.0.0.1:${server.port}/chunked-over", maxBytes)
        }
    }

    @Test
    fun sanitizesHeadersAgainstCrlfControlCharsAndUnsafeReferrers() = runBlocking {
        assertEquals(
            "CleanUA/1.0X-Evil: injected",
            SafeNetworkClient.sanitizeUserAgent("  CleanUA/1.0\r\nX-Evil: injected\u0007  "),
        )
        assertEquals(512, SafeNetworkClient.sanitizeUserAgent("X".repeat(700))?.length)
        assertNull(SafeNetworkClient.sanitizeUserAgent("  \r\n\t  "))

        assertEquals(
            "https://origin.example.com/watch",
            SafeNetworkClient.sanitizeReferrer("  https://origin.example.com/watch  "),
        )
        assertNull(SafeNetworkClient.sanitizeReferrer("https://origin.example.com/\r\nX-Evil: 1"))
        assertNull(SafeNetworkClient.sanitizeReferrer("https://user:pass@origin.example.com/"))
        assertNull(SafeNetworkClient.sanitizeReferrer("http://127.0.0.1/internal"))
        assertNull(SafeNetworkClient.sanitizeReferrer("javascript:alert(1)"))

        server.enqueue(
            MockResponse()
                .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                .setBody("#EXTM3U\n#EXTINF:-1,Ok\nhttps://cdn.example.com/ok.m3u8\n"),
        )

        val client = testClient()
        client.fetchTextBounded(
            url = "http://127.0.0.1:${server.port}/headers",
            maxBytes = 65536,
            headers = mapOf(
                "User-Agent" to "Player/2.0\r\nX-Injected: evil",
                "Referer" to "https://user:secret@evil.example.com/watch",
            ),
        )

        val recorded = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(recorded)
        assertNull(recorded!!.getHeader("X-Injected"))
        assertEquals("Player/2.0X-Injected: evil", recorded.getHeader("User-Agent"))
        assertNull(recorded.getHeader("Referer"))
    }

    @Test
    fun mapsHttpErrorsAndTimeoutsToStructuredSsrfExceptions() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/404" -> MockResponse().setResponseCode(404).setBody("Not Found")
                    "/slow" -> MockResponse()
                        .setBody("#EXTM3U\n")
                        .setHeadersDelay(800, TimeUnit.MILLISECONDS)
                    else -> MockResponse().setResponseCode(500)
                }
            }
        }

        val client = testClient(timeoutMs = 200L)

        try {
            runBlocking {
                client.fetchTextBounded("http://127.0.0.1:${server.port}/404", 65536)
            }
            fail("Expected SsrfException for 404")
        } catch (e: SsrfException) {
            assertEquals(SsrfErrorCode.UPSTREAM_HTTP_ERROR, e.code)
            assertEquals(404, e.upstreamStatus)
        }

        assertSsrfThrows(SsrfErrorCode.UPSTREAM_TIMEOUT) {
            client.fetchTextBounded("http://127.0.0.1:${server.port}/slow", 65536, timeoutMs = 200L)
        }
    }

    @Test
    fun hlsOkHttpClientCapsOversizedManifestsButAllowsBinarySegments() {
        val oversizedSize = SafeNetworkClient.MAX_CATALOG_BYTES.toInt() + 1024
        val bigPayload = ByteArray(oversizedSize) { 'a'.code.toByte() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/big.m3u8" -> MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody(String(bigPayload, Charsets.US_ASCII))
                    "/chunked-big.m3u8" -> MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setChunkedBody(String(bigPayload, Charsets.US_ASCII), 65536)
                    "/seg.ts" -> MockResponse()
                        .addHeader("Content-Type", "video/mp2t")
                        .setBody(okio.Buffer().write(bigPayload))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val client = SafeNetworkClient(policy = SsrfPolicy.Test(setOf(server.port)))
        val base = "http://127.0.0.1:${server.port}"

        // Declared Content-Length > 10 MB on .m3u8 is rejected before reading body
        try {
            client.hlsOkHttpClient.newCall(Request.Builder().url("$base/big.m3u8").build()).execute().use {
                fail("Expected PAYLOAD_TOO_LARGE for oversized .m3u8")
            }
        } catch (e: SsrfException) {
            assertEquals(SsrfErrorCode.PAYLOAD_TOO_LARGE, e.code)
        }

        // Chunked .m3u8 without Content-Length > 10 MB is aborted during streaming read
        try {
            client.hlsOkHttpClient.newCall(Request.Builder().url("$base/chunked-big.m3u8").build()).execute().use { res ->
                res.body?.bytes()
                fail("Expected PAYLOAD_TOO_LARGE for chunked oversized .m3u8")
            }
        } catch (e: SsrfException) {
            assertEquals(SsrfErrorCode.PAYLOAD_TOO_LARGE, e.code)
        }

        // Binary .ts media segment > 10 MB is NOT capped
        client.hlsOkHttpClient.newCall(Request.Builder().url("$base/seg.ts").build()).execute().use { res ->
            assertEquals(200, res.code)
            assertEquals(oversizedSize, res.body?.bytes()?.size)
        }
    }
}
