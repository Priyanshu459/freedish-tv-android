package com.freedishtv.android.data

import com.freedishtv.android.data.health.StreamHealthChecker
import com.freedishtv.android.domain.model.CodecSupport
import com.freedishtv.android.domain.model.SsrfPolicy
import com.freedishtv.android.domain.model.StreamHealthStatus
import com.freedishtv.android.security.SafeNetworkClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class StreamHealthCheckerTest {

    private lateinit var server: MockWebServer

    private class FakeCodecSupport(
        private val hevcSupported: Boolean,
        private val supportedVideoPrefixes: Set<String> = setOf("avc1", "avc3"),
    ) : CodecSupport {
        override fun isHevcSupported(): Boolean = hevcSupported
        override fun isVideoCodecSupported(codec: String): Boolean {
            if (codec.startsWith("hvc1", ignoreCase = true) || codec.startsWith("hev1", ignoreCase = true)) {
                return hevcSupported
            }
            return supportedVideoPrefixes.any { codec.startsWith(it, ignoreCase = true) }
        }
        override fun isAudioCodecSupported(codec: String): Boolean = true
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun classifiesOkHevcOnlyDeadInvalidAndBlockedStreams() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/ok.m3u8" -> MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody(
                            listOf(
                                "#EXTM3U",
                                """#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720,CODECS="avc1.64001f,mp4a.40.2"""",
                                "level0.m3u8",
                            ).joinToString("\n"),
                        )
                    "/hevc-only.m3u8" -> MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody(
                            listOf(
                                "#EXTM3U",
                                """#EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080,CODECS="hvc1.1.4.L120.90,mp4a.40.2"""",
                                "hevc0.m3u8",
                            ).joinToString("\n"),
                        )
                    "/hev1-only.m3u8" -> MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody(
                            listOf(
                                "#EXTM3U",
                                """#EXT-X-STREAM-INF:BANDWIDTH=4500000,CODECS="hev1.1.6.L120.90,mp4a.40.2"""",
                                "hevc0.m3u8",
                            ).joinToString("\n"),
                        )
                    "/mixed-avc-hevc.m3u8" -> MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody(
                            listOf(
                                "#EXTM3U",
                                """#EXT-X-STREAM-INF:BANDWIDTH=4500000,CODECS="hvc1.1.4.L120.90,mp4a.40.2"""",
                                "hevc0.m3u8",
                                """#EXT-X-STREAM-INF:BANDWIDTH=2000000,CODECS="avc1.4d401f,mp4a.40.2"""",
                                "avc0.m3u8",
                            ).joinToString("\n"),
                        )
                    "/missing" -> MockResponse().setResponseCode(404)
                    "/server-err" -> MockResponse().setResponseCode(500)
                    "/html" -> MockResponse()
                        .addHeader("Content-Type", "text/html")
                        .setBody("<!doctype html><html></html>")
                    "/json" -> MockResponse()
                        .addHeader("Content-Type", "application/json")
                        .setBody("{\"error\":\"offline\"}")
                    "/not-m3u" -> MockResponse()
                        .addHeader("Content-Type", "text/plain")
                        .setBody("plain text without extm3u header")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val testClient = SafeNetworkClient(policy = SsrfPolicy.Test(setOf(server.port)))
        val noHevcChecker = StreamHealthChecker(testClient, FakeCodecSupport(hevcSupported = false))
        val hevcSupportedChecker = StreamHealthChecker(testClient, FakeCodecSupport(hevcSupported = true))

        val base = "http://127.0.0.1:${server.port}"
        assertEquals(StreamHealthStatus.OK, noHevcChecker.checkStream("$base/ok.m3u8").status)

        val hvc1Result = noHevcChecker.checkStream("$base/hevc-only.m3u8")
        assertEquals(StreamHealthStatus.HEVC_ONLY, hvc1Result.status)
        assertTrue(hvc1Result.codecs.orEmpty().contains("hvc1"))

        assertEquals(StreamHealthStatus.HEVC_ONLY, noHevcChecker.checkStream("$base/hev1-only.m3u8").status)
        assertEquals(StreamHealthStatus.OK, noHevcChecker.checkStream("$base/mixed-avc-hevc.m3u8").status)

        // Same HEVC stream reports OK when device supports HEVC
        assertEquals(StreamHealthStatus.OK, hevcSupportedChecker.checkStream("$base/hevc-only.m3u8").status)

        val r404 = noHevcChecker.checkStream("$base/missing")
        assertEquals(StreamHealthStatus.DEAD, r404.status)
        assertEquals(404, r404.httpStatus)

        val r500 = noHevcChecker.checkStream("$base/server-err")
        assertEquals(StreamHealthStatus.DEAD, r500.status)
        assertEquals(500, r500.httpStatus)

        assertEquals(StreamHealthStatus.INVALID, noHevcChecker.checkStream("$base/html").status)
        assertEquals(StreamHealthStatus.INVALID, noHevcChecker.checkStream("$base/json").status)
        assertEquals(StreamHealthStatus.INVALID, noHevcChecker.checkStream("$base/not-m3u").status)
        assertEquals(StreamHealthStatus.INVALID, noHevcChecker.checkStream("   ").status)

        // Strict policy classifies SSRF targets as BLOCKED
        val strictChecker = StreamHealthChecker(
            SafeNetworkClient(policy = SsrfPolicy.Strict),
            FakeCodecSupport(hevcSupported = false),
        )
        assertEquals(StreamHealthStatus.BLOCKED, strictChecker.checkStream("http://127.0.0.1:80/secret.m3u8").status)
        assertEquals(StreamHealthStatus.BLOCKED, strictChecker.checkStream("http://169.254.169.254/latest/meta-data/").status)
        assertEquals(StreamHealthStatus.BLOCKED, strictChecker.checkStream("file:///etc/passwd").status)
    }

    @Test
    fun enforces5MinuteLruCacheAndBatchCapAt20AndTimeout() = runBlocking {
        val hitCounts = HashMap<String, AtomicInteger>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path ?: "/"
                hitCounts.getOrPut(path) { AtomicInteger(0) }.incrementAndGet()
                return when (path) {
                    "/slow.m3u8" -> MockResponse()
                        .setBody("#EXTM3U\n")
                        .setHeadersDelay(4_500, TimeUnit.MILLISECONDS)
                    else -> MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody("#EXTM3U\n#EXTINF:-1,Stream\nseg.ts\n")
                }
            }
        }

        val nowMs = AtomicLong(10_000L)
        val client = SafeNetworkClient(policy = SsrfPolicy.Test(setOf(server.port)))
        val checker = StreamHealthChecker(
            networkClient = client,
            codecSupport = FakeCodecSupport(hevcSupported = true),
            clockMs = { nowMs.get() },
            cacheTtlMs = StreamHealthChecker.CACHE_TTL_MS,
            maxCacheEntries = 2,
        )

        val base = "http://127.0.0.1:${server.port}"

        // Cache hit within 5 minutes, re-probe after 5 minutes
        assertEquals(StreamHealthStatus.OK, checker.checkStream("$base/cache-a.m3u8").status)
        assertEquals(1, hitCounts["/cache-a.m3u8"]?.get())

        nowMs.addAndGet(4 * 60 * 1000L)
        assertEquals(StreamHealthStatus.OK, checker.checkStream("$base/cache-a.m3u8").status)
        assertEquals(1, hitCounts["/cache-a.m3u8"]?.get())

        nowMs.addAndGet(2 * 60 * 1000L)
        assertEquals(StreamHealthStatus.OK, checker.checkStream("$base/cache-a.m3u8").status)
        assertEquals(2, hitCounts["/cache-a.m3u8"]?.get())

        // LRU eviction with maxCacheEntries = 2
        checker.checkStream("$base/cache-b.m3u8")
        checker.checkStream("$base/cache-c.m3u8") // evicts cache-a
        checker.checkStream("$base/cache-a.m3u8") // re-fetches cache-a
        assertEquals(3, hitCounts["/cache-a.m3u8"]?.get())

        // Batch cap at 20
        val batchUrls = (1..25).map { "$base/batch-$it.m3u8" }
        val batchResults = checker.checkStreams(batchUrls)
        assertEquals(20, batchResults.size)
        assertTrue(batchResults.all { it.status == StreamHealthStatus.OK })

        // Timeout > 4s classifies as TIMEOUT
        assertEquals(StreamHealthStatus.TIMEOUT, checker.checkStream("$base/slow.m3u8").status)
    }

    @Test
    fun forwardsSanitizedPerChannelHeadersAndSeparatesCacheKeys() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/gated.m3u8") {
                    return MockResponse().setResponseCode(404)
                }
                val ua = request.getHeader("User-Agent").orEmpty()
                val ref = request.getHeader("Referer").orEmpty()
                val injected = request.getHeader("X-Injected")
                return if (injected == null && ua == "CustomPlayer/2.0X-Injected: bad" && ref == "https://public.example.com/") {
                    MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody(
                            listOf(
                                "#EXTM3U",
                                """#EXT-X-STREAM-INF:BANDWIDTH=4500000,CODECS="hvc1.1.4.L120.90,mp4a.40.2"""",
                                "hevc0.m3u8",
                            ).joinToString("\n"),
                        )
                } else {
                    MockResponse().setResponseCode(403)
                }
            }
        }

        val client = SafeNetworkClient(policy = SsrfPolicy.Test(setOf(server.port)))
        val checker = StreamHealthChecker(
            networkClient = client,
            codecSupport = FakeCodecSupport(hevcSupported = false),
        )
        val url = "http://127.0.0.1:${server.port}/gated.m3u8"

        // Clean probe gets 403 -> DEAD
        assertEquals(StreamHealthStatus.DEAD, checker.checkStream(url).status)

        // Header-enabled probe bypasses clean cache key, sends sanitized headers, and detects HEVC_ONLY
        val gatedResult = checker.checkStream(
            url = url,
            headers = mapOf(
                "User-Agent" to "CustomPlayer/2.0\r\nX-Injected: bad",
                "Referer" to "https://public.example.com",
            ),
        )
        assertEquals(StreamHealthStatus.HEVC_ONLY, gatedResult.status)

        // Private/SSRF referer is stripped by SafeNetworkClient.sanitizeReferrer
        val blockedRefResult = checker.checkStream(
            url = url,
            headers = mapOf(
                "User-Agent" to "CustomPlayer/2.0",
                "Referer" to "http://127.0.0.1/admin",
            ),
        )
        assertEquals(StreamHealthStatus.DEAD, blockedRefResult.status)
    }
}
