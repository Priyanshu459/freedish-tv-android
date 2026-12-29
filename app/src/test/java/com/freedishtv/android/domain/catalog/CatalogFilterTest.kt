package com.freedishtv.android.domain.catalog

import com.freedishtv.android.domain.model.CatalogFacets
import com.freedishtv.android.domain.model.CatalogFilterState
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.ChannelSourceType
import com.freedishtv.android.domain.model.MatchSegment
import com.freedishtv.android.domain.model.ScopeTab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogFilterTest {

    private val sampleChannels = listOf(
        Channel(
            id = "freedish_ddnews",
            name = "DD News",
            rawName = "DD News (1080p)",
            url = "https://example.in/ddnews.m3u8",
            tvgId = "DDNews.in@HD",
            categories = listOf("News", "Public"),
            country = "India",
            language = "Hindi",
            qualityBadge = "1080p",
            sourceType = ChannelSourceType.FREEDISH,
            isFreeDishHighlight = true,
        ),
        Channel(
            id = "freedish_ddnational",
            name = "DD National",
            rawName = "DD National (1080p)",
            url = "https://example.in/ddnational.m3u8",
            tvgId = "DDNational.in@HD",
            categories = listOf("General", "Public"),
            country = "India",
            language = "Hindi",
            qualityBadge = "1080p",
            sourceType = ChannelSourceType.FREEDISH,
            isFreeDishHighlight = true,
        ),
        Channel(
            id = "freedish_ddpodhigai",
            name = "DD Podhigai",
            rawName = "DD Podhigai",
            url = "https://example.in/ddpodhigai.m3u8",
            tvgId = "DDPodhigai.in@SD",
            categories = listOf("Regional"),
            country = "India",
            language = "Tamil",
            sourceType = ChannelSourceType.FREEDISH,
            isFreeDishHighlight = true,
        ),
        Channel(
            id = "freedish_9xm",
            name = "9XM",
            rawName = "9XM",
            url = "https://example.in/9xm.m3u8",
            categories = listOf("Music"),
            country = "India",
            language = "Hindi",
            sourceType = ChannelSourceType.FREEDISH,
            isFreeDishHighlight = false,
        ),
        Channel(
            id = "international_dw",
            name = "DW English",
            rawName = "DW English (1080p)",
            url = "https://example.de/dw.m3u8",
            tvgId = "DWEnglish.de@HD",
            categories = listOf("News", "Documentary"),
            country = "Germany",
            language = "English",
            qualityBadge = "1080p",
            sourceType = ChannelSourceType.INTERNATIONAL,
        ),
        Channel(
            id = "imported_custom",
            name = "Custom Studio Feed",
            rawName = "Custom Studio Feed (720p)",
            url = "https://custom.tv/studio.m3u8",
            categories = listOf("Culture"),
            country = "United Kingdom",
            language = "English",
            sourceType = ChannelSourceType.IMPORTED,
            playlistId = "pl-1",
        ),
    )

    @Test
    fun filtersAcrossAllScopesAndMultiFacets() {
        val favs = setOf("freedish_ddnational", "international_dw")

        assertTrue(CatalogFilter.filterChannels(emptyList(), CatalogFilterState(), favs).isEmpty())

        assertEquals(
            listOf(
                "freedish_ddnews",
                "freedish_ddnational",
                "freedish_ddpodhigai",
                "freedish_9xm",
                "international_dw",
                "imported_custom",
            ),
            CatalogFilter.filterChannels(sampleChannels, CatalogFilterState(scope = ScopeTab.ALL), favs).map { it.id },
        )
        assertEquals(
            listOf("freedish_ddnews", "freedish_ddnational", "freedish_ddpodhigai", "freedish_9xm"),
            CatalogFilter.filterChannels(sampleChannels, CatalogFilterState(scope = ScopeTab.FREEDISH), favs).map { it.id },
        )
        assertEquals(
            listOf("international_dw"),
            CatalogFilter.filterChannels(sampleChannels, CatalogFilterState(scope = ScopeTab.INTERNATIONAL), favs).map { it.id },
        )
        assertEquals(
            listOf("freedish_ddnational", "international_dw"),
            CatalogFilter.filterChannels(sampleChannels, CatalogFilterState(scope = ScopeTab.FAVORITES), favs).map { it.id },
        )
        assertEquals(
            listOf("imported_custom"),
            CatalogFilter.filterChannels(sampleChannels, CatalogFilterState(scope = ScopeTab.IMPORTED), favs).map { it.id },
        )

        // Combined query + category + country + language
        assertEquals(
            listOf("international_dw"),
            CatalogFilter.filterChannels(
                sampleChannels,
                CatalogFilterState(
                    query = "  germany  ",
                    category = "News",
                    country = "Germany",
                    language = "English",
                ),
                favs,
            ).map { it.id },
        )

        // Query matching tvgId
        assertEquals(
            listOf("freedish_ddpodhigai"),
            CatalogFilter.filterChannels(
                sampleChannels,
                CatalogFilterState(query = "ddpodhigai.in@sd"),
                favs,
            ).map { it.id },
        )

        // Disjoint facet combination returns empty
        assertTrue(
            CatalogFilter.filterChannels(
                sampleChannels,
                CatalogFilterState(scope = ScopeTab.FREEDISH, category = "News", language = "Tamil"),
                favs,
            ).isEmpty(),
        )
    }

    @Test
    fun extractsSortedUniqueFacets() {
        assertEquals(CatalogFacets(), CatalogFilter.extractFacets(emptyList()))

        assertEquals(
            CatalogFacets(
                categories = listOf("Culture", "Documentary", "General", "Music", "News", "Public", "Regional"),
                countries = listOf("Germany", "India", "United Kingdom"),
                languages = listOf("English", "Hindi", "Tamil"),
            ),
            CatalogFilter.extractFacets(sampleChannels),
        )
    }

    @Test
    fun sortsByFlagshipFreeDishOrderAndSupportsPinFavorites() {
        val sorted = CatalogFilter.sortChannelsForDisplay(
            listOf(
                sampleChannels[3], // 9XM
                sampleChannels[4], // DW English
                sampleChannels[2], // DD Podhigai (non-flagship highlight)
                sampleChannels[0], // DD News (flagship #2)
                sampleChannels[1], // DD National (flagship #1)
                sampleChannels[5], // Custom Studio Feed
            ),
            favoriteIds = emptySet(),
        )

        assertEquals(
            listOf("DD National", "DD News", "DD Podhigai", "9XM", "Custom Studio Feed", "DW English"),
            sorted.map { it.name },
        )

        val favs = setOf("international_dw", "freedish_9xm")
        val unpinned = CatalogFilter.sortChannelsForDisplay(sampleChannels, favs, pinFavorites = false)
        assertEquals("freedish_ddnational", unpinned.first().id)

        val pinned = CatalogFilter.sortChannelsForDisplay(sampleChannels, favs, pinFavorites = true)
        assertEquals(listOf("9XM", "DW English"), pinned.take(2).map { it.name })
        assertEquals(
            listOf("DD National", "DD News", "DD Podhigai", "Custom Studio Feed"),
            pinned.drop(2).map { it.name },
        )
    }

    @Test
    fun ranksFuzzySearchResultsByMatchTier() {
        assertEquals(sampleChannels, CatalogFilter.rankChannelsForQuery(sampleChannels, ""))
        assertEquals(sampleChannels, CatalogFilter.rankChannelsForQuery(sampleChannels, "   "))

        val tieredChannels = listOf(
            Channel(
                id = "meta",
                name = "Alpha Broadcast",
                rawName = "Alpha Broadcast",
                url = "https://example.com/alpha.m3u8",
                categories = listOf("News"),
                country = "India",
                language = "English",
                sourceType = ChannelSourceType.INTERNATIONAL,
            ),
            Channel(
                id = "substring",
                name = "MyNews24",
                rawName = "MyNews24",
                url = "https://example.com/mynews.m3u8",
                categories = listOf("General"),
                country = "India",
                language = "English",
                sourceType = ChannelSourceType.INTERNATIONAL,
            ),
            Channel(
                id = "word",
                name = "DD News",
                rawName = "DD News",
                url = "https://example.com/ddnews.m3u8",
                categories = listOf("News"),
                country = "India",
                language = "Hindi",
                sourceType = ChannelSourceType.FREEDISH,
            ),
            Channel(
                id = "prefix",
                name = "News18 India",
                rawName = "News18 India",
                url = "https://example.com/news18.m3u8",
                categories = listOf("News"),
                country = "India",
                language = "Hindi",
                sourceType = ChannelSourceType.FREEDISH,
            ),
            Channel(
                id = "exact",
                name = "News",
                rawName = "News",
                url = "https://example.com/news.m3u8",
                categories = listOf("News"),
                country = "India",
                language = "English",
                sourceType = ChannelSourceType.INTERNATIONAL,
            ),
        )

        assertEquals(
            listOf("exact", "prefix", "word", "substring", "meta"),
            CatalogFilter.rankChannelsForQuery(tieredChannels, "news").map { it.id },
        )
    }

    @Test
    fun recommendsRelatedChannelsAndHandlesTypoTolerance() {
        val recCatalog = sampleChannels + listOf(
            Channel(
                id = "freedish_ddindia",
                name = "DD India",
                rawName = "DD India (1080p)",
                url = "https://example.in/ddindia.m3u8",
                categories = listOf("News", "Public"),
                country = "India",
                language = "English",
                qualityBadge = "1080p",
                sourceType = ChannelSourceType.FREEDISH,
                isFreeDishHighlight = true,
            ),
            Channel(
                id = "freedish_aajtak",
                name = "Aaj Tak",
                rawName = "Aaj Tak",
                url = "https://example.in/aajtak.m3u8",
                categories = listOf("News"),
                country = "India",
                language = "Hindi",
                sourceType = ChannelSourceType.FREEDISH,
                isFreeDishHighlight = true,
            ),
            Channel(
                id = "international_france24_en",
                name = "France 24 English",
                rawName = "France 24 English (1080p)",
                url = "https://example.fr/f24en.m3u8",
                categories = listOf("News"),
                country = "France",
                language = "English",
                qualityBadge = "1080p",
                sourceType = ChannelSourceType.INTERNATIONAL,
            ),
            Channel(
                id = "international_france24_fr",
                name = "France 24 Francais",
                rawName = "France 24 Francais (1080p)",
                url = "https://example.fr/f24fr.m3u8",
                categories = listOf("News"),
                country = "France",
                language = "French",
                qualityBadge = "1080p",
                sourceType = ChannelSourceType.INTERNATIONAL,
            ),
        )

        assertTrue(CatalogFilter.getRecommendedChannelsForSearch(recCatalog, "", emptyList(), emptySet()).isEmpty())
        assertTrue(CatalogFilter.getRecommendedChannelsForSearch(recCatalog, "DD News", recCatalog.take(1), emptySet(), 0).isEmpty())

        val matchedDdNews = CatalogFilter.filterChannels(recCatalog, CatalogFilterState(query = "DD News"), emptySet())
        val recs = CatalogFilter.getRecommendedChannelsForSearch(recCatalog, "DD News", matchedDdNews, emptySet(), 4)
        assertFalse(recs.any { it.id == "freedish_ddnews" })
        assertTrue(recs.size in 1..4)
        assertEquals("freedish_ddindia", recs.first().id)
        assertTrue(recs.any { it.id == "freedish_ddnational" })
        assertTrue(recs.any { it.id == "freedish_aajtak" })

        // Typo tolerance via Damerau-Levenshtein ("DD Nwes" -> "DD News")
        val typoRecs = CatalogFilter.getRecommendedChannelsForSearch(recCatalog, "DD Nwes", emptyList(), emptySet(), 4)
        assertTrue(typoRecs.isNotEmpty())
        assertEquals("freedish_ddnews", typoRecs.first().id)

        // Unrelated gibberish returns empty
        assertTrue(
            CatalogFilter.getRecommendedChannelsForSearch(recCatalog, "zzzxxyyqq99", emptyList(), emptySet(), 6)
                .isEmpty(),
        )
    }

    @Test
    fun splitMatchSegmentsTreatsRegexMetacharactersLiterallyAndFormatsCounts() {
        assertEquals(
            listOf(MatchSegment("DD News", false)),
            CatalogFilter.splitMatchSegments("DD News", "   "),
        )

        val segments = CatalogFilter.splitMatchSegments(
            "Channel [HD]+ (Test)*? Live",
            " [hd]+ (test)*? ",
        )
        assertEquals(
            listOf(
                MatchSegment("Channel ", false),
                MatchSegment("[HD]+ (Test)*?", true),
                MatchSegment(" Live", false),
            ),
            segments,
        )

        assertEquals("1,500", CatalogFilter.formatChannelCount(1500))
    }
}
