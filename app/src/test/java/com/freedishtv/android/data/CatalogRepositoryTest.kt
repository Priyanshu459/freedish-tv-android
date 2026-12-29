package com.freedishtv.android.data

import com.freedishtv.android.data.catalog.AssetProvider
import com.freedishtv.android.data.catalog.CatalogFilters
import com.freedishtv.android.data.catalog.CatalogRepository
import com.freedishtv.android.data.catalog.LiveFeedConfig
import com.freedishtv.android.domain.catalog.CatalogFilter
import com.freedishtv.android.domain.model.CatalogSourceStatus
import com.freedishtv.android.domain.model.ChannelSourceType
import com.freedishtv.android.domain.model.SsrfErrorCode
import com.freedishtv.android.domain.model.SsrfException
import com.freedishtv.android.domain.model.SsrfPolicy
import com.freedishtv.android.security.SafeNetworkClient
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class CatalogRepositoryTest {

    private lateinit var server: MockWebServer

    private val realAssetProvider = AssetProvider { fileName ->
        val candidates = listOf(
            File("src/main/assets/$fileName"),
            File("app/src/main/assets/$fileName"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate asset file $fileName from ${File(".").absolutePath}")
        file.readText(Charsets.UTF_8)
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

    private fun newTestClient(policy: SsrfPolicy = SsrfPolicy.Test(setOf(server.port))): SafeNetworkClient {
        return SafeNetworkClient(policy = policy)
    }

    @Test
    fun bundledFallbackCatalogLoadsFreeDishAndInternationalWithoutPakistaniOrDeadHosts() = runBlocking {
        val repo = CatalogRepository(
            networkClient = newTestClient(),
            assetProvider = realAssetProvider,
            disableLiveFetch = true,
        )

        val catalog = repo.getCatalog()
        assertTrue(catalog.meta.usedFallback)
        assertEquals(2, catalog.meta.sources.size)
        assertTrue(catalog.meta.sources.all { it.status == CatalogSourceStatus.FALLBACK })

        val names = catalog.channels.map { it.name }
        assertTrue(names.contains("DD National HD"))
        assertTrue(names.contains("DD News HD"))
        assertTrue(names.contains("Sansad TV 1 HD"))
        assertTrue(names.contains("DW English"))
        assertTrue(names.contains("France 24 English"))
        assertTrue(names.contains("Al Jazeera English"))

        assertTrue(catalog.channels.count { it.sourceType == ChannelSourceType.FREEDISH } >= 20)
        assertTrue(catalog.channels.count { it.sourceType == ChannelSourceType.INTERNATIONAL } >= 10)

        // Fallback loader supplies defaultLanguage ("Hindi" for FreeDish, "English" for International)
        val syntheticRepo = CatalogRepository(
            networkClient = newTestClient(),
            assetProvider = AssetProvider { fileName ->
                when (fileName) {
                    CatalogRepository.ASSET_FREEDISH ->
                        "#EXTM3U\n#EXTINF:-1,Generic Regional FTA\nhttps://cdn.example.in/generic.m3u8\n"
                    CatalogRepository.ASSET_INTERNATIONAL ->
                        "#EXTM3U\n#EXTINF:-1,Generic World FTA\nhttps://cdn.example.org/world.m3u8\n"
                    else -> ""
                }
            },
            disableLiveFetch = true,
        )
        val syntheticFallback = syntheticRepo.getFallbackCatalog()
        assertEquals(
            "Hindi",
            syntheticFallback.channels.first { it.sourceType == ChannelSourceType.FREEDISH }.language,
        )
        assertEquals(
            "English",
            syntheticFallback.channels.first { it.sourceType == ChannelSourceType.INTERNATIONAL }.language,
        )

        val facets = CatalogFilter.extractFacets(catalog.channels)
        assertFalse(facets.countries.contains("Pakistan"))
        assertFalse(facets.countries.contains("PK"))

        assertTrue(
            catalog.channels.any {
                it.name.contains("Disney Channel") &&
                    it.url == "http://edge02.cdn.omxx.net/live/en/us/unit/disney_channel/index.m3u8"
            },
        )
        assertEquals("India", catalog.channels.find { it.name.contains("DD Kashir") }?.country)
        assertEquals("India", catalog.channels.find { it.name.contains("DD Urdu") }?.country)

        val urls = HashSet<String>()
        for (ch in catalog.channels) {
            assertFalse(ch.url.contains("d3eyhgoylams0m.cloudfront.net"))
            assertFalse(ch.url.contains("58.147.140.106"))
            assertFalse(ch.url.contains("bantel-cdn1.iptvperu.tv"))
            assertFalse(ch.url.matches(Regex("^https?://fta\\.ektv\\.in/live/\\d+/\\d+_0\\.m3u8$", RegexOption.IGNORE_CASE)))
            assertTrue("Duplicate URL in fallback: ${ch.url}", urls.add(ch.url))
        }
    }

    @Test
    fun normalizesEktvUrlsPrefersVerifiedFallbackOverFreem3uXyzAndExcludesPakistaniChannels() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/feeds/in.m3u" -> MockResponse()
                        .addHeader("Content-Type", "audio/x-mpegurl")
                        .setBody(
                            listOf(
                                "#EXTM3U",
                                """#EXTINF:-1 tvg-id="DDNews.in@HD" tvg-country="India" tvg-language="Hindi" group-title="News",DD News HD (1080p)""",
                                "https://fta.ektv.in/live/117/117_0.m3u8",
                                """#EXTINF:-1 tvg-id="DDNational.in@HD" tvg-country="India" tvg-language="Hindi" group-title="Public",DD National HD (1080p)""",
                                "https://newer-live.example.in/dd-national-hd/master.m3u8",
                            ).joinToString("\n"),
                        )
                    "/feeds/int.m3u" -> MockResponse()
                        .addHeader("Content-Type", "audio/x-mpegurl")
                        .setBody(
                            listOf(
                                "#EXTM3U",
                                """#EXTINF:-1 tvg-id="France24.fr@English" tvg-logo="https://example.org/f24.png" group-title="News",France 24 English (1080p)""",
                                "https://freem3u.xyz/api/live/play.m3u8?vid=96",
                                """#EXTINF:-1 tvg-id="France24.fr@French" group-title="News",France 24 (1080p)""",
                                "https://freem3u.xyz/api/live/play.m3u8?vid=10007",
                                """#EXTINF:-1 tvg-id="CartoonNetwork.pk@SD" tvg-country="Pakistan" tvg-language="Urdu" group-title="Kids",Cartoon Network (Pakistan)""",
                                "https://vodzong.mjunoon.tv:8087/streamtest/87H/chunks.m3u8",
                                """#EXTINF:-1 tvg-id="HarPalGeo.pk@SD" tvg-country="Pakistan",HarPal Geo""",
                                "https://cdn.example.com/geo/playlist.m3u8",
                                """#EXTINF:-1 tvg-id="ARYNews.pk@HD" tvg-country="PK",ARY News""",
                                "https://live.arynews.pk/ary/index.m3u8",
                                "#EXTINF:-1,Samaa TV",
                                "https://stream.example.com/samaa.m3u8",
                                "#EXTINF:-1,PTV News",
                                "https://stream.example.com/ptv.m3u8",
                            ).joinToString("\n"),
                        )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val repo = CatalogRepository(
            networkClient = newTestClient(),
            assetProvider = realAssetProvider,
            feedConfigs = listOf(
                LiveFeedConfig(
                    id = "mock-in",
                    label = "Mock IN",
                    url = "http://127.0.0.1:${server.port}/feeds/in.m3u",
                    sourceType = ChannelSourceType.FREEDISH,
                    defaultCountry = "India",
                ),
                LiveFeedConfig(
                    id = "mock-int",
                    label = "Mock INT",
                    url = "http://127.0.0.1:${server.port}/feeds/int.m3u",
                    sourceType = ChannelSourceType.INTERNATIONAL,
                    defaultCountry = "International",
                ),
            ),
        )

        val catalog = repo.getCatalog()
        assertFalse(catalog.meta.usedFallback)

        // fta.ektv.in sub-playlist normalized to master.m3u8
        val ddNews = catalog.channels.find { it.tvgId?.equals("DDNews.in@HD", ignoreCase = true) == true }
        assertNotNull(ddNews)
        assertEquals("https://fta.ektv.in/live/117/master.m3u8", ddNews!!.url)

        // Live URL preferred for DD National HD and retains highlight flag
        val ddNat = catalog.channels.filter { it.tvgId?.lowercase()?.startsWith("ddnational.in") == true }
        assertEquals(1, ddNat.size)
        assertEquals("https://newer-live.example.in/dd-national-hd/master.m3u8", ddNat.first().url)
        assertTrue(ddNat.first().isFreeDishHighlight)

        // freem3u.xyz replaced by verified fallback for France 24 English, while preserving live logo
        val f24En = catalog.channels.filter { it.tvgId == "France24.fr@English" }
        assertEquals(1, f24En.size)
        assertTrue(f24En.first().url.contains("amagi.tv"))
        assertEquals("https://example.org/f24.png", f24En.first().logo)

        // France 24 French without verified fallback keeps freem3u.xyz URL
        val f24Fr = catalog.channels.filter { it.tvgId == "France24.fr@French" }
        assertEquals(1, f24Fr.size)
        assertEquals("https://freem3u.xyz/api/live/play.m3u8?vid=10007", f24Fr.first().url)

        // Zero Pakistani channels, DD Kashir & DD Urdu preserved
        val facets = CatalogFilter.extractFacets(catalog.channels)
        assertFalse(facets.countries.contains("Pakistan"))
        assertFalse(facets.countries.contains("PK"))
        for (ch in catalog.channels) {
            assertFalse(ch.url.contains("mjunoon.tv"))
            assertFalse(ch.tvgId.orEmpty().contains(".pk", ignoreCase = true))
        }
        assertEquals("India", catalog.channels.find { it.name.contains("DD Kashir") }?.country)
        assertEquals("India", catalog.channels.find { it.name.contains("DD Urdu") }?.country)
    }

    @Test
    fun excludesBrokenHostsAndRetainsScoredDisneyChannelsAt1500Cap() = runBlocking {
        val fillerLines = buildString {
            appendLine("#EXTM3U")
            appendLine("""#EXTINF:-1 tvg-id="DisneyInternationalHD.in@SD" tvg-country="India" group-title="Kids",Disney International HD""")
            appendLine("http://58.147.140.106:8000/play/a0bi/index.m3u8")
            appendLine("""#EXTINF:-1 tvg-id="DisneyChannelLatinAmericaSouth.ar@SD" group-title="Kids",Disney Channel Latin America South""")
            appendLine("https://bantel-cdn1.iptvperu.tv:1936/btnscrtn/disney-channel-key/chunks.m3u8")
            appendLine("""#EXTINF:-1 tvg-id="DisneyChannel.se@SD" tvg-country="Sweden" group-title="Kids",Disney Channel Scandinavia""")
            appendLine("http://edge02.cdn.omxx.net/live/se/se/disney/disney_channel/index.m3u8")
            for (i in 1..1550) {
                appendLine("""#EXTINF:-1 tvg-logo="https://img.example.com/f$i.png" group-title="General",Filler Channel $i (1080p)""")
                appendLine("https://filler.example.org/stream/$i/index.m3u8")
            }
        }

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/feeds/in.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1,DD News\nhttps://dd.example.in/news.m3u8\n")
                    "/feeds/int-capped.m3u" -> MockResponse().setBody(fillerLines)
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val repo = CatalogRepository(
            networkClient = newTestClient(),
            assetProvider = realAssetProvider,
            feedConfigs = listOf(
                LiveFeedConfig("in", "IN", "http://127.0.0.1:${server.port}/feeds/in.m3u", ChannelSourceType.FREEDISH, "India"),
                LiveFeedConfig("int", "INT", "http://127.0.0.1:${server.port}/feeds/int-capped.m3u", ChannelSourceType.INTERNATIONAL, "International"),
            ),
        )

        val catalog = repo.getCatalog()
        assertTrue(catalog.channels.size <= CatalogFilters.MAX_CATALOG_CHANNELS)
        assertEquals(CatalogFilters.MAX_CATALOG_CHANNELS, catalog.channels.size)
        assertFalse(catalog.channels.any { it.url.contains("58.147.140.106") })
        assertFalse(catalog.channels.any { it.url.contains("bantel-cdn1.iptvperu.tv") })
        assertTrue(
            catalog.channels.any {
                it.url == "http://edge02.cdn.omxx.net/live/en/us/unit/disney_channel/index.m3u8"
            },
        )
        assertTrue(
            catalog.channels.any {
                it.url == "http://edge02.cdn.omxx.net/live/se/se/disney/disney_channel/index.m3u8"
            },
        )
    }

    @Test
    fun enforces15MinuteCacheTtlWithInjectedClockAndForceRefresh() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/feeds/in.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1,DD Live\nhttps://dd.example.in/live.m3u8\n")
                    "/feeds/int.m3u" -> MockResponse().setBody("#EXTM3U\n#EXTINF:-1,World Live\nhttps://world.example.org/live.m3u8\n")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val nowMs = AtomicLong(1_000_000L)
        val repo = CatalogRepository(
            networkClient = newTestClient(),
            assetProvider = realAssetProvider,
            feedConfigs = listOf(
                LiveFeedConfig("in", "IN", "http://127.0.0.1:${server.port}/feeds/in.m3u", ChannelSourceType.FREEDISH, "India"),
                LiveFeedConfig("int", "INT", "http://127.0.0.1:${server.port}/feeds/int.m3u", ChannelSourceType.INTERNATIONAL, "International"),
            ),
            clockMs = { nowMs.get() },
        )

        val first = repo.getCatalog()
        assertEquals(listOf(CatalogSourceStatus.LIVE, CatalogSourceStatus.LIVE), first.meta.sources.map { it.status })
        assertEquals(2, server.requestCount)

        // Within 15 min TTL -> served from cache
        nowMs.addAndGet(14 * 60 * 1000L)
        val cached = repo.getCatalog()
        assertEquals(listOf(CatalogSourceStatus.CACHED, CatalogSourceStatus.CACHED), cached.meta.sources.map { it.status })
        assertEquals(2, server.requestCount)

        // Past 15 min TTL -> live refetch
        nowMs.addAndGet(2 * 60 * 1000L)
        val refreshed = repo.getCatalog()
        assertEquals(listOf(CatalogSourceStatus.LIVE, CatalogSourceStatus.LIVE), refreshed.meta.sources.map { it.status })
        assertEquals(4, server.requestCount)

        // forceRefresh bypasses valid cache
        val forced = repo.getCatalog(forceRefresh = true)
        assertEquals(listOf(CatalogSourceStatus.LIVE, CatalogSourceStatus.LIVE), forced.meta.sources.map { it.status })
        assertEquals(6, server.requestCount)
    }

    @Test
    fun fetchRemotePlaylistParsesValidM3uAndPropagatesContentAndSsrfErrors() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/custom.m3u8" -> MockResponse()
                        .addHeader("Content-Type", "application/vnd.apple.mpegurl")
                        .setBody(
                            listOf(
                                "#EXTM3U",
                                """#EXTINF:-1 tvg-country="India" tvg-language="Hindi" group-title="Documentary",Custom Channel 1 (1080p)""",
                                "https://stream.example.com/c1.m3u8",
                                """#EXTINF:-1 tvg-country="Japan" tvg-language="English",Custom Channel 2""",
                                "https://stream.example.com/c2.m3u8",
                            ).joinToString("\n"),
                        )
                    "/empty.m3u8" -> MockResponse().setBody("#EXTM3U\n# no streams\n")
                    "/html" -> MockResponse()
                        .addHeader("Content-Type", "text/html")
                        .setBody("<!doctype html><html><body>Bad</body></html>")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val testRepo = CatalogRepository(
            networkClient = newTestClient(),
            assetProvider = realAssetProvider,
            disableLiveFetch = true,
        )

        val ok = testRepo.fetchRemotePlaylist(
            rawUrl = "http://127.0.0.1:${server.port}/custom.m3u8",
            customName = "My Remote List",
            playlistId = "pl-1",
        )
        assertEquals("My Remote List", ok.name)
        assertEquals(2, ok.channels.size)
        assertTrue(ok.channels.all { it.sourceType == ChannelSourceType.IMPORTED && it.playlistId == "pl-1" })

        try {
            testRepo.fetchRemotePlaylist("http://127.0.0.1:${server.port}/empty.m3u8")
            fail("Expected INVALID_STREAM_CONTENT for empty playlist")
        } catch (e: SsrfException) {
            assertEquals(SsrfErrorCode.INVALID_STREAM_CONTENT, e.code)
            assertEquals(422, e.httpStatusCode)
        }

        try {
            testRepo.fetchRemotePlaylist("http://127.0.0.1:${server.port}/html")
            fail("Expected INVALID_STREAM_CONTENT for HTML")
        } catch (e: SsrfException) {
            assertEquals(SsrfErrorCode.INVALID_STREAM_CONTENT, e.code)
        }

        val strictRepo = CatalogRepository(
            networkClient = SafeNetworkClient(policy = SsrfPolicy.Strict),
            assetProvider = realAssetProvider,
            disableLiveFetch = true,
        )

        for (pair in listOf(
            "" to SsrfErrorCode.MISSING_URL,
            "not-a-url" to SsrfErrorCode.INVALID_URL,
            "http://169.254.169.254/latest/meta-data/" to SsrfErrorCode.SSRF_BLOCKED,
            "http://127.0.0.1/secret.m3u8" to SsrfErrorCode.SSRF_BLOCKED,
        )) {
            try {
                strictRepo.fetchRemotePlaylist(pair.first)
                fail("Expected ${pair.second} for ${pair.first}")
            } catch (e: SsrfException) {
                assertEquals(pair.second, e.code)
            }
        }
    }
}
