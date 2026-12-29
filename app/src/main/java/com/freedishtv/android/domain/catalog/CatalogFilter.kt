package com.freedishtv.android.domain.catalog

import com.freedishtv.android.domain.model.CatalogFacets
import com.freedishtv.android.domain.model.CatalogFilterState
import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.ChannelSourceType
import com.freedishtv.android.domain.model.MatchSegment
import com.freedishtv.android.domain.model.ScopeTab
import java.text.Collator
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs

object CatalogFilter {

    private val FLAGSHIP_FREEDISH_ORDER: List<Regex> = listOf(
        Regex("^dd\\s*national\\b", RegexOption.IGNORE_CASE),
        Regex("^dd\\s*news\\b", RegexOption.IGNORE_CASE),
        Regex("^dd\\s*india\\b", RegexOption.IGNORE_CASE),
        Regex("^dd\\s*bharati\\b", RegexOption.IGNORE_CASE),
        Regex("^dd\\s*sports\\b", RegexOption.IGNORE_CASE),
        Regex("^sansad\\s*tv(\\s*1)?\\b", RegexOption.IGNORE_CASE),
        Regex("^sansad\\s*tv\\s*2\\b", RegexOption.IGNORE_CASE),
    )

    private val GENERIC_CHANNEL_TOKENS: Set<String> = setOf(
        "tv", "hd", "sd", "uhd", "fhd", "4k", "1080p", "720p", "live",
        "the", "and", "of", "in", "channel", "network", "plus",
    )

    private val TOKEN_SPLIT_REGEX = Regex("[^a-z0-9]+")

    private val enPrimaryCollator: ThreadLocal<Collator> = ThreadLocal.withInitial {
        Collator.getInstance(Locale.US).apply {
            strength = Collator.PRIMARY
        }
    }

    private fun baseEnCompare(a: String, b: String): Int {
        val res = enPrimaryCollator.get()!!.compare(a, b)
        return if (res != 0) res else a.compareTo(b, ignoreCase = true)
    }

    private fun getHighlightRank(channel: Channel): Int {
        if (!channel.isFreeDishHighlight) {
            return Int.MAX_VALUE
        }
        for (i in FLAGSHIP_FREEDISH_ORDER.indices) {
            if (FLAGSHIP_FREEDISH_ORDER[i].containsMatchIn(channel.name)) {
                return i
            }
        }
        return FLAGSHIP_FREEDISH_ORDER.size
    }

    fun filterChannels(
        channels: List<Channel>,
        filter: CatalogFilterState,
        favoriteIds: Set<String>,
    ): List<Channel> {
        val normalizedQuery = filter.query.trim().lowercase(Locale.US)

        return channels.filter { channel ->
            val matchesScope = when (filter.scope) {
                ScopeTab.FREEDISH -> channel.sourceType == ChannelSourceType.FREEDISH
                ScopeTab.INTERNATIONAL -> channel.sourceType == ChannelSourceType.INTERNATIONAL
                ScopeTab.FAVORITES -> channel.id in favoriteIds
                ScopeTab.IMPORTED -> channel.sourceType == ChannelSourceType.IMPORTED
                ScopeTab.ALL -> true
            }
            if (!matchesScope) return@filter false

            if (filter.category != "ALL" && filter.category !in channel.categories) {
                return@filter false
            }
            if (filter.country != "ALL" && channel.country != filter.country) {
                return@filter false
            }
            if (filter.language != "ALL" && channel.language != filter.language) {
                return@filter false
            }

            if (normalizedQuery.isNotEmpty()) {
                val searchable = buildString {
                    append(channel.name)
                    append(' ')
                    append(channel.rawName)
                    append(' ')
                    append(channel.categories.joinToString(" "))
                    append(' ')
                    append(channel.country)
                    append(' ')
                    append(channel.language)
                    append(' ')
                    append(channel.tvgId ?: "")
                }.lowercase(Locale.US)

                if (!searchable.contains(normalizedQuery)) {
                    return@filter false
                }
            }

            true
        }
    }

    fun extractFacets(channels: List<Channel>): CatalogFacets {
        val categorySet = HashSet<String>()
        val countrySet = HashSet<String>()
        val languageSet = HashSet<String>()

        for (channel in channels) {
            for (cat in channel.categories) {
                if (cat.isNotEmpty()) {
                    categorySet.add(cat)
                }
            }
            if (channel.country.isNotEmpty()) {
                countrySet.add(channel.country)
            }
            if (channel.language.isNotEmpty()) {
                languageSet.add(channel.language)
            }
        }

        val comparator = Comparator<String> { a, b -> baseEnCompare(a, b) }
        return CatalogFacets(
            categories = categorySet.sortedWith(comparator),
            countries = countrySet.sortedWith(comparator),
            languages = languageSet.sortedWith(comparator),
        )
    }

    fun sortChannelsForDisplay(
        channels: List<Channel>,
        favoriteIds: Set<String>,
        pinFavorites: Boolean = false,
    ): List<Channel> {
        return channels.sortedWith { a, b ->
            if (pinFavorites) {
                val favA = if (a.id in favoriteIds) 0 else 1
                val favB = if (b.id in favoriteIds) 0 else 1
                if (favA != favB) {
                    return@sortedWith favA - favB
                }
            }
            val rankA = getHighlightRank(a)
            val rankB = getHighlightRank(b)
            if (rankA != rankB) {
                return@sortedWith rankA - rankB
            }
            val byName = baseEnCompare(a.name, b.name)
            if (byName != 0) {
                return@sortedWith byName
            }
            a.id.compareTo(b.id)
        }
    }

    private fun getQueryMatchTier(channel: Channel, normalizedQuery: String): Int {
        val name = channel.name.lowercase(Locale.US)
        if (name == normalizedQuery) return 0
        if (name.startsWith(normalizedQuery)) return 1
        val idx = name.indexOf(normalizedQuery)
        if (idx > 0) {
            val prev = name[idx - 1]
            if (prev == ' ' || prev == '-' || prev == '_' || prev == '/' || prev == ':') {
                return 2
            }
            return 3
        }
        return 4
    }

    fun rankChannelsForQuery(
        channels: List<Channel>,
        query: String,
    ): List<Channel> {
        val normalizedQuery = query.trim().lowercase(Locale.US)
        if (normalizedQuery.isEmpty()) {
            return channels.toList()
        }
        data class RankedEntry(val channel: Channel, val index: Int, val tier: Int)
        return channels
            .mapIndexed { index, channel ->
                RankedEntry(channel, index, getQueryMatchTier(channel, normalizedQuery))
            }
            .sortedWith { a, b ->
                if (a.tier != b.tier) a.tier - b.tier else a.index - b.index
            }
            .map { it.channel }
    }

    private fun tokenizeForSimilarity(text: String): List<String> {
        return text.lowercase(Locale.US)
            .split(TOKEN_SPLIT_REGEX)
            .filter { it.length >= 2 }
    }

    private fun getPrimaryBrandToken(name: String): String? {
        val tokens = tokenizeForSimilarity(name)
        for (token in tokens) {
            if (token !in GENERIC_CHANNEL_TOKENS) {
                return token
            }
        }
        return tokens.firstOrNull()
    }

    private fun damerauLevenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        if (abs(m - n) > 2) return 3

        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) dp[i][0] = i
        for (j in 0..n) dp[0][j] = j

        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = minOf(v, dp[i - 2][j - 2] + 1)
                }
                dp[i][j] = v
            }
        }
        return dp[m][n]
    }

    private fun scoreTokenMatch(queryToken: String, candidateTokens: List<String>): Double {
        var best = 0.0
        for (token in candidateTokens) {
            if (token == queryToken) {
                return 6.0
            }
            if (queryToken.length >= 2 && token.startsWith(queryToken)) {
                best = maxOf(best, 4.0)
                continue
            }
            if (queryToken.length >= 3 && token.contains(queryToken)) {
                best = maxOf(best, 2.5)
                continue
            }
            if (queryToken.length >= 3 && token.length >= 3) {
                val maxEdits = if (maxOf(queryToken.length, token.length) >= 6) 2 else 1
                val dist = damerauLevenshtein(queryToken, token)
                if (dist <= maxEdits) {
                    best = maxOf(best, if (dist == 1) 3.5 else 2.0)
                }
            }
        }
        return best
    }

    fun getRecommendedChannelsForSearch(
        allChannels: List<Channel>,
        query: String,
        matchedChannels: List<Channel>,
        favoriteIds: Set<String>,
        limit: Int = 8,
    ): List<Channel> {
        val normalizedQuery = query.trim().lowercase(Locale.US)
        if (normalizedQuery.isEmpty() || allChannels.isEmpty() || limit <= 0) {
            return emptyList()
        }

        val matchedIds = matchedChannels.map { it.id }.toHashSet()
        val queryTokens = tokenizeForSimilarity(normalizedQuery)

        data class Anchor(
            val channel: Channel,
            val weight: Int,
            val brandToken: String?,
            val nameTokens: Set<String>,
            val categories: Set<String>,
        )

        val anchors = matchedChannels.take(3).mapIndexed { index, channel ->
            Anchor(
                channel = channel,
                weight = 3 - index,
                brandToken = getPrimaryBrandToken(channel.name),
                nameTokens = tokenizeForSimilarity(channel.name)
                    .filter { it !in GENERIC_CHANNEL_TOKENS }
                    .toHashSet(),
                categories = channel.categories.toHashSet(),
            )
        }

        data class ScoredCandidate(val channel: Channel, val score: Double)
        val scored = mutableListOf<ScoredCandidate>()

        for (candidate in allChannels) {
            if (candidate.id in matchedIds) continue

            var relevance = 0.0
            val candidateNameTokens = tokenizeForSimilarity(candidate.name)
            val candidateBrand = getPrimaryBrandToken(candidate.name)

            if (anchors.isNotEmpty()) {
                val candidateMeaningful = candidateNameTokens.filter { it !in GENERIC_CHANNEL_TOKENS }
                for (anchor in anchors) {
                    var anchorScore = 0.0
                    if (anchor.brandToken != null && candidateBrand != null && anchor.brandToken == candidateBrand) {
                        anchorScore += 6.0
                    }
                    var sharedNameTokens = 0
                    for (token in candidateMeaningful) {
                        if (token in anchor.nameTokens && token != anchor.brandToken) {
                            sharedNameTokens += 1
                        }
                    }
                    anchorScore += minOf(sharedNameTokens, 3) * 2.0

                    var sharedCategories = 0
                    for (cat in candidate.categories) {
                        if (cat in anchor.categories) {
                            sharedCategories += 1
                        }
                    }
                    anchorScore += minOf(sharedCategories, 3) * 3.5
                    if (anchor.channel.categories.firstOrNull() != null &&
                        candidate.categories.firstOrNull() == anchor.channel.categories.firstOrNull()
                    ) {
                        anchorScore += 2.0
                    }

                    if (anchor.channel.language.isNotEmpty() && candidate.language == anchor.channel.language) {
                        anchorScore += 4.0
                    }
                    if (anchor.channel.country.isNotEmpty() && candidate.country == anchor.channel.country) {
                        anchorScore += 2.0
                    }
                    relevance += anchorScore * anchor.weight
                }
            } else if (queryTokens.isNotEmpty()) {
                val metadataTokens = tokenizeForSimilarity(
                    "${candidate.categories.joinToString(" ")} ${candidate.country} ${candidate.language}",
                )
                var matchedTokenCount = 0
                var tokenScore = 0.0
                for (qToken in queryTokens) {
                    val nameScore = scoreTokenMatch(qToken, candidateNameTokens)
                    val metaScore = scoreTokenMatch(qToken, metadataTokens) * 0.5
                    val s = maxOf(nameScore, metaScore)
                    if (s > 0.0) {
                        matchedTokenCount += 1
                        tokenScore += s
                    }
                }
                if (matchedTokenCount > 0) {
                    relevance = tokenScore + matchedTokenCount * 2.0
                }
            }

            if (relevance <= 0.0) continue

            var tieBreakBonus = 0.0
            if (candidate.isFreeDishHighlight) tieBreakBonus += 1.5
            if (candidate.id in favoriteIds) tieBreakBonus += 1.0
            if (candidate.qualityBadge == "1080p") tieBreakBonus += 0.5

            scored.add(ScoredCandidate(candidate, relevance + tieBreakBonus))
        }

        return scored
            .sortedWith { a, b ->
                val cmp = b.score.compareTo(a.score)
                if (cmp != 0) return@sortedWith cmp
                val byName = baseEnCompare(a.channel.name, b.channel.name)
                if (byName != 0) return@sortedWith byName
                a.channel.id.compareTo(b.channel.id)
            }
            .take(limit)
            .map { it.channel }
    }

    fun splitMatchSegments(text: String, query: String): List<MatchSegment> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return listOf(MatchSegment(text = text, match = false))
        }

        val lowerText = text.lowercase(Locale.US)
        val lowerQuery = trimmed.lowercase(Locale.US)
        val segments = mutableListOf<MatchSegment>()

        var cursor = 0
        while (cursor < text.length) {
            val hit = lowerText.indexOf(lowerQuery, startIndex = cursor)
            if (hit == -1) {
                segments.add(MatchSegment(text = text.substring(cursor), match = false))
                break
            }
            if (hit > cursor) {
                segments.add(MatchSegment(text = text.substring(cursor, hit), match = false))
            }
            segments.add(
                MatchSegment(
                    text = text.substring(hit, hit + trimmed.length),
                    match = true,
                ),
            )
            cursor = hit + trimmed.length
        }

        return if (segments.isNotEmpty()) segments else listOf(MatchSegment(text = text, match = false))
    }

    fun formatChannelCount(count: Int): String {
        return NumberFormat.getIntegerInstance(Locale.US).format(count)
    }
}
