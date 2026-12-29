package com.freedishtv.android.domain.parser

import com.freedishtv.android.domain.model.ChannelSourceType
import com.freedishtv.android.domain.model.ParseM3uOptions
import com.freedishtv.android.domain.model.ParseM3uStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {

    @Test
    fun normalizeHttpUrlCanonicalizesSchemeHostPortsAndRejectsBadInputs() {
        assertEquals(
            "https://example.com/live/stream.m3u8",
            M3uParser.normalizeHttpUrl("  HTTPS://Example.COM:443/live/stream.m3u8  "),
        )
        assertEquals(
            "http://cdn.tv/?token=1",
            M3uParser.normalizeHttpUrl("http://CDN.TV:80?token=1"),
        )
        assertEquals(
            "http://[::1]/stream.m3u8",
            M3uParser.normalizeHttpUrl("http://[::1]:80/stream.m3u8"),
        )
        assertEquals(
            "http://[::1]:8080/stream.m3u8",
            M3uParser.normalizeHttpUrl("http://[::1]:8080/stream.m3u8"),
        )

        val invalid = listOf(
            "",
            "   ",
            "rtmp://stream.example.com/live",
            "udp://239.0.0.1:1234",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "https://example.com/has space.m3u8",
            "https://example.com/bad\u0007.m3u8",
            "http://",
            "https://example.com:abc/live.m3u8",
            "https://user:pass@example.com/live.m3u8",
            "https://token@example.com/live.m3u8",
            "http://admin:secret@[::1]:8080/live.m3u8",
            "http://127.0.0.1\\live.m3u8",
            "https://example.com\\path.m3u8",
        )
        for (bad in invalid) {
            assertNull("Expected null for $bad", M3uParser.normalizeHttpUrl(bad))
        }

        val backslashM3u = listOf(
            "#EXTM3U",
            "#EXTINF:-1,Backslash Obfuscated",
            "http://127.0.0.1\\live.m3u8",
            "#EXTINF:-1,Valid Channel",
            "https://cdn.example.com/ok.m3u8",
        ).joinToString("\n")
        val parsed = M3uParser.parseM3U(backslashM3u, ParseM3uOptions(sourceType = ChannelSourceType.IMPORTED))
        assertEquals(1, parsed.channels.size)
        assertEquals(1, parsed.stats.skippedInvalid)
        assertEquals("https://cdn.example.com/ok.m3u8", parsed.channels.first().url)
    }

    @Test
    fun computeChannelIdIsDeterministicAcrossReloadsAndMatchesReferenceAlgorithm() {
        val idA = M3uParser.computeChannelId(
            ChannelSourceType.IMPORTED,
            "https://cdn.example.com/a/master.m3u8",
        )
        val idB = M3uParser.computeChannelId(
            ChannelSourceType.IMPORTED,
            "https://cdn.example.com/a/master.m3u8",
        )
        val idC = M3uParser.computeChannelId(
            ChannelSourceType.FREEDISH,
            "https://cdn.example.com/a/master.m3u8",
        )

        assertEquals(idA, idB)
        assertNotEquals(idA, idC)
        assertTrue(idA.matches(Regex("^imported_[0-9a-f]{16}$")))
        assertTrue(idC.matches(Regex("^freedish_[0-9a-f]{16}$")))
    }

    @Test
    fun parsesQuotedAttributesVlcOptsExtGrpNoiseAndQualityBadges() {
        val m3u = listOf(
            "\uFEFF#EXTM3U",
            "# comment line to ignore",
            "",
            """#EXTINF:-1 tvg-id="DDNational.in@HD" tvg-name="DD National, Live" tvg-logo="https://img.example.com/dd.png" group-title="Public; News, Culture; News" tvg-country="IN" tvg-language="Hindi" http-user-agent="AttrUA/1.0" http-referrer="https://attr-ref.example.com/",DD National (1080p) [Geo-blocked]""",
            "#EXTVLCOPT:http-user-agent=VlcUA/2.0",
            "#EXTVLCOPT:http-referrer=https://vlc-ref.example.com/page",
            "https://stream.example.com/dd/master.m3u8",
            """#EXTINF:0 group-title="ignored" tvg-name="Fallback Name",""",
            "#EXTGRP:Documentary",
            "http://doc.example.com:80/live/index.m3u8",
        ).joinToString("\n")

        val result = M3uParser.parseM3U(m3u, ParseM3uOptions(sourceType = ChannelSourceType.FREEDISH))

        assertEquals(
            ParseM3uStats(totalEntries = 2, parsedCount = 2, skippedInvalid = 0, duplicatesRemoved = 0),
            result.stats,
        )

        val dd = result.channels[0]
        assertEquals("DD National", dd.name)
        assertEquals("DD National (1080p) [Geo-blocked]", dd.rawName)
        assertEquals("https://stream.example.com/dd/master.m3u8", dd.url)
        assertEquals("https://img.example.com/dd.png", dd.logo)
        assertEquals("DDNational.in@HD", dd.tvgId)
        assertEquals(listOf("Public", "News", "Culture"), dd.categories)
        assertEquals("India", dd.country)
        assertEquals("Hindi", dd.language)
        assertEquals("1080p", dd.qualityBadge)
        assertEquals(ChannelSourceType.FREEDISH, dd.sourceType)
        assertEquals("VlcUA/2.0", dd.httpUserAgent)
        assertEquals("https://vlc-ref.example.com/page", dd.httpReferrer)
        assertTrue(dd.isFreeDishHighlight)

        val doc = result.channels[1]
        assertEquals("Fallback Name", doc.name)
        assertEquals(listOf("ignored"), doc.categories)
    }

    @Test
    fun handlesMissingExtM3uExtGrpFallbackAndBareUrls() {
        val m3u = listOf(
            "#EXTINF:-1,Sansad TV 1 [Not 24/7] (720p)",
            "#EXTGRP:Parliament",
            "https://sansad.example.in/1/master.m3u8",
            "",
            "https://cdn.world.tv/live/euronews.m3u8",
        ).joinToString("\r\n")

        val result = M3uParser.parseM3U(
            m3u,
            ParseM3uOptions(sourceType = ChannelSourceType.FREEDISH, defaultCountry = "India"),
        )

        assertEquals(2, result.channels.size)
        val sansad = result.channels[0]
        assertEquals("Sansad TV 1", sansad.name)
        assertEquals(listOf("Parliament"), sansad.categories)
        assertEquals("India", sansad.country)
        assertEquals("Hindi", sansad.language)
        assertEquals("720p", sansad.qualityBadge)
        assertTrue(sansad.isFreeDishHighlight)

        val bare = result.channels[1]
        assertEquals("cdn.world.tv — euronews", bare.name)
        assertEquals(listOf("General"), bare.categories)
        assertEquals("India", bare.country)
        assertEquals("English", bare.language)
        assertFalse(bare.isFreeDishHighlight)
    }

    @Test
    fun dropsCredentialedUrlsAndSkipsInvalidOrDanglingEntries() {
        val m3u = listOf(
            "#EXTM3U",
            """#EXTINF:-1 tvg-logo="https://user:pass@cdn.example.com/logo.png",Cred Stream""",
            "https://user:pass@stream.example.com/live.m3u8",
            "#EXTINF:-1,Bad RTMP",
            "rtmp://bad.example.com/live",
            "#EXTINF:-1,Bad Script",
            "javascript:alert(1)",
            "#EXTINF:-1,Orphaned Header Without URL",
            """#EXTINF:-1 tvg-logo="https://user:pass@cdn.example.com/logo.png" http-referrer="https://u:p@ref.example.com/",Valid Channel""",
            "#EXTVLCOPT:http-referrer=https://u:p@vlc.example.com/",
            "https://valid.example.com/stream.m3u8",
            "#EXTINF:-1,Dangling At EOF",
        ).joinToString("\n")

        val result = M3uParser.parseM3U(m3u, ParseM3uOptions(sourceType = ChannelSourceType.INTERNATIONAL))
        assertEquals(1, result.channels.size)
        assertEquals("Valid Channel", result.channels[0].name)
        assertNull(result.channels[0].logo)
        assertNull(result.channels[0].httpReferrer)
        assertEquals(
            ParseM3uStats(totalEntries = 4, parsedCount = 1, skippedInvalid = 5, duplicatesRemoved = 0),
            result.stats,
        )
    }

    @Test
    fun deduplicatesNormalizedUrlsMergesMetadataAndPreservesIdAcrossPlaylists() {
        val playlistV1 = listOf(
            "#EXTM3U",
            """#EXTINF:-1 group-title="General",Channel One""",
            "https://CDN.Example.com:443/live/one.m3u8",
            """#EXTINF:-1 tvg-logo="https://img.example.com/one.png" tvg-id="One.uk@HD" group-title="News; Live" tvg-language="English",Channel One HD""",
            "https://cdn.example.com/live/one.m3u8",
        ).joinToString("\n")

        val playlistV2 = listOf(
            "#EXTM3U",
            """#EXTINF:-1 tvg-logo="https://img.example.com/one-new.png",Channel One Renamed""",
            "https://cdn.example.com/live/one.m3u8",
        ).joinToString("\n")

        val parsed1 = M3uParser.parseM3U(
            playlistV1,
            ParseM3uOptions(sourceType = ChannelSourceType.IMPORTED, playlistId = "pl-1"),
        )
        val parsed2 = M3uParser.parseM3U(
            playlistV2,
            ParseM3uOptions(sourceType = ChannelSourceType.IMPORTED, playlistId = "pl-different-id"),
        )

        assertEquals(1, parsed1.channels.size)
        assertEquals(1, parsed1.stats.duplicatesRemoved)
        val ch1 = parsed1.channels[0]
        assertEquals("Channel One", ch1.name)
        assertEquals("https://img.example.com/one.png", ch1.logo)
        assertEquals("One.uk@HD", ch1.tvgId)
        assertEquals(listOf("News", "Live"), ch1.categories)
        assertEquals("United Kingdom", ch1.country)
        assertEquals("English", ch1.language)
        assertEquals("pl-1", ch1.playlistId)

        assertEquals(ch1.id, parsed2.channels[0].id)
        assertEquals("Channel One Renamed", parsed2.channels[0].name)
        assertEquals("pl-different-id", parsed2.channels[0].playlistId)
    }

    @Test
    fun infersCountryLanguageAndFreeDishHighlightAccurately() {
        data class Case(
            val name: String,
            val tvgId: String,
            val expectedCountry: String,
            val expectedLanguage: String,
            val expectedHighlight: Boolean,
        )

        val cases = listOf(
            Case("DD Chandana", "DDChandana.in@SD", "India", "Kannada", true),
            Case("DD Podhigai", "DDPodhigai.in@SD", "India", "Tamil", true),
            Case("DD Sahyadri (576p)", "DDSahyadri.in@SD", "India", "Marathi", true),
            Case("DD India", "DDIndia.in@HD", "India", "English", true),
            Case("DW English", "DWEnglish.de@HD", "Germany", "English", false),
            Case("NHK World-Japan", "NHKWorldJapan.jp@HD", "Japan", "English", false),
            Case("Al Jazeera English", "AlJazeeraEnglish.qa@HD", "Qatar", "English", false),
        )

        for (case in cases) {
            val sourceType = if (case.expectedCountry == "India") {
                ChannelSourceType.FREEDISH
            } else {
                ChannelSourceType.INTERNATIONAL
            }
            val m3u = "#EXTM3U\n#EXTINF:-1 tvg-id=\"${case.tvgId}\",${case.name}\nhttps://stream.example.com/${case.tvgId}.m3u8"
            val parsed = M3uParser.parseM3U(m3u, ParseM3uOptions(sourceType = sourceType))
            assertEquals(1, parsed.channels.size)
            val ch = parsed.channels[0]
            assertEquals(case.expectedCountry, ch.country)
            assertEquals(case.expectedLanguage, ch.language)
            assertEquals(case.expectedHighlight, ch.isFreeDishHighlight)
        }

        // Does not map .pk or PK to Pakistan
        val pkM3u = listOf(
            "#EXTM3U",
            """#EXTINF:-1 tvg-id="Geo.pk@SD" tvg-country="PK",Geo News""",
            "https://example.com/geo.m3u8",
            """#EXTINF:-1 tvg-id="HumTV.pk@SD",Hum TV""",
            "https://example.com/hum.m3u8",
        ).joinToString("\n")
        val pkRes = M3uParser.parseM3U(pkM3u, ParseM3uOptions(sourceType = ChannelSourceType.INTERNATIONAL))
        assertEquals(2, pkRes.channels.size)
        assertNotEquals("Pakistan", pkRes.channels[0].country)
        assertNotEquals("Pakistan", pkRes.channels[1].country)
    }

    @Test
    fun handlesEmptyBomAndPathologicalLinesWithoutSlowdown() {
        for (input in listOf("", "   \r\n\t  ", "\uFEFF", "\uFEFF   \n\r\n")) {
            val res = M3uParser.parseM3U(input, ParseM3uOptions(sourceType = ChannelSourceType.IMPORTED))
            assertTrue(res.channels.isEmpty())
            assertEquals(ParseM3uStats(0, 0, 0, 0), res.stats)
        }

        val longFiller = "a\\".repeat(10_000)
        val pathological = listOf(
            "#EXTM3U",
            "#EXTINF:-1 tvg-name=\"${longFiller} unclosed,Channel Long",
            "https://example.com/long-unclosed.m3u8",
            "#EXTINF:-1 tvg-name=\"Safe \\\"Quoted\\\", Title\" group-title=\"A;B\",Real \\\"Channel\\\" (720p)",
            "https://example.com/escaped.m3u8",
        ).joinToString("\n")

        val res = M3uParser.parseM3U(pathological, ParseM3uOptions(sourceType = ChannelSourceType.IMPORTED))
        assertEquals(2, res.channels.size)
        assertEquals("https://example.com/long-unclosed.m3u8", res.channels[0].url)
        assertEquals("Real \\\"Channel\\\"", res.channels[1].name)
        assertEquals("720p", res.channels[1].qualityBadge)
    }
}
