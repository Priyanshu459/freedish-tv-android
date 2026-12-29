package com.freedishtv.android.data.catalog

import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.ChannelSourceType
import com.freedishtv.android.domain.parser.M3uParser
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.text.Collator
import java.util.Locale

object CatalogFilters {

    const val MAX_CATALOG_CHANNELS = 1_500

    private val UNRELIABLE_LIVE_HOSTS = setOf("freem3u.xyz")
    private val BROKEN_LIVE_HOSTS = setOf("58.147.140.106", "bantel-cdn1.iptvperu.tv")

    private val EKTV_VIDEO_ONLY_RE = Regex(
        "^(https?://fta\\.ektv\\.in/live/\\d+)/\\d+_0\\.m3u8$",
        RegexOption.IGNORE_CASE,
    )
    private val PAKISTANI_TVG_ID_RE = Regex("\\.pk(?:@|$)", RegexOption.IGNORE_CASE)
    private val PAKISTANI_NAME_RE = Regex("\\bpakistan\\b", RegexOption.IGNORE_CASE)
    private val PAKISTANI_BROADCASTER_RE = Regex(
        "\\b(geo\\s*(?:news|tv|super|kahani|tez|entertainment)|harpal\\s*geo|ary\\s*(?:news|digital|qtv|zindagi|musik)|hum\\s*(?:tv|news|masala|sitaray)|samaa|ptv\\s*(?:home|news|sports|world|global|national|bolan|parliament)|dunya\\s*news|express\\s*(?:news|entertainment)|bol\\s*(?:news|entertainment)|dawn\\s*news|92\\s*news|aaj\\s*(?:news|entertainment)|neo\\s*news|abb\\s*takk|24\\s*news\\s*hd|city\\s*42|lahore\\s*news|discover\\s*pakistan|madani\\s*channel)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val QUALIFIER_QUALITY_RE = Regex("^(hd|sd|fhd|uhd|4k|1080p|720p|576p|480p)$")
    private val NAME_QUALITY_TOKENS_RE = Regex("\\b(hd|sd|fhd|uhd|4k|1080p|720p|576p|480p)\\b")
    private val NON_ALNUM_RE = Regex("[^a-z0-9]+")

    private fun extractHostname(rawUrl: String): String? {
        return rawUrl.toHttpUrlOrNull()?.host?.lowercase(Locale.US)
    }

    fun normalizeLiveStreamUrl(rawUrl: String): String {
        val match = EKTV_VIDEO_ONLY_RE.matchEntire(rawUrl)
        return if (match != null) {
            "${match.groupValues[1]}/master.m3u8"
        } else {
            rawUrl
        }
    }

    fun isUnreliableLiveHost(rawUrl: String): Boolean {
        val host = extractHostname(rawUrl) ?: return false
        return host in UNRELIABLE_LIVE_HOSTS
    }

    fun isBrokenLiveHost(rawUrl: String): Boolean {
        val host = extractHostname(rawUrl) ?: return false
        return host in BROKEN_LIVE_HOSTS
    }

    fun isExcludedPakistaniChannel(channel: Channel): Boolean {
        val country = channel.country.trim().lowercase(Locale.US)
        if (country == "pakistan" || country == "pk") {
            return true
        }
        val tvgId = channel.tvgId?.trim()
        if (!tvgId.isNullOrEmpty() && PAKISTANI_TVG_ID_RE.containsMatchIn(tvgId)) {
            return true
        }
        if (PAKISTANI_NAME_RE.containsMatchIn(channel.name) ||
            PAKISTANI_NAME_RE.containsMatchIn(channel.rawName) ||
            PAKISTANI_BROADCASTER_RE.containsMatchIn(channel.name) ||
            PAKISTANI_BROADCASTER_RE.containsMatchIn(channel.rawName)
        ) {
            return true
        }
        val hostname = extractHostname(channel.url) ?: return false
        return hostname == "mjunoon.tv" ||
            hostname.endsWith(".mjunoon.tv") ||
            hostname.endsWith(".pk")
    }

    fun isAllowedCatalogChannel(channel: Channel): Boolean {
        return !isExcludedPakistaniChannel(channel) && !isBrokenLiveHost(channel.url)
    }

    fun scoreChannelForCap(ch: Channel): Int {
        var score = 0
        if (ch.isFreeDishHighlight) score += 1000
        if (ch.sourceType == ChannelSourceType.FREEDISH) score += 200
        val host = extractHostname(ch.url)
        if (host == "edge02.cdn.omxx.net") {
            score += 150
        }
        if (ch.categories.any { it.equals("kids", ignoreCase = true) }) {
            score += 60
        }
        if (ch.url.startsWith("https://")) score += 50
        if (ch.logo != null) score += 25
        if (ch.qualityBadge == "1080p") {
            score += 15
        } else if (ch.qualityBadge == "720p") {
            score += 10
        }
        return score
    }

    fun capCatalogChannels(
        channels: List<Channel>,
        limit: Int = MAX_CATALOG_CHANNELS,
    ): List<Channel> {
        if (channels.size <= limit) {
            return channels
        }
        val collator = Collator.getInstance(Locale.US).apply {
            strength = Collator.PRIMARY
        }
        return channels
            .sortedWith { a, b ->
                val diff = scoreChannelForCap(b) - scoreChannelForCap(a)
                if (diff != 0) return@sortedWith diff
                val byName = collator.compare(a.name, b.name)
                if (byName != 0) byName else a.name.compareTo(b.name, ignoreCase = true)
            }
            .take(limit)
    }

    private fun enrichChannel(target: Channel, source: Channel): Channel {
        val mergedCategories = if (source.categories.isNotEmpty()) {
            val set = LinkedHashSet(target.categories)
            for (cat in source.categories) {
                if (cat.isNotEmpty()) {
                    set.add(cat)
                }
            }
            set.toList()
        } else {
            target.categories
        }

        return target.copy(
            logo = target.logo ?: source.logo,
            tvgId = target.tvgId ?: source.tvgId,
            qualityBadge = target.qualityBadge ?: source.qualityBadge,
            isFreeDishHighlight = target.isFreeDishHighlight || source.isFreeDishHighlight,
            language = if (target.language == "Multilingual" && source.language != "Multilingual") {
                source.language
            } else {
                target.language
            },
            categories = mergedCategories,
        )
    }

    private fun getChannelIdentityKey(channel: Channel): String? {
        val rawTvg = channel.tvgId?.trim()?.lowercase(Locale.US)
        if (!rawTvg.isNullOrEmpty()) {
            val atIdx = rawTvg.indexOf('@')
            val base = if (atIdx >= 0) rawTvg.substring(0, atIdx) else rawTvg
            val qualifier = if (atIdx >= 0) rawTvg.substring(atIdx + 1) else ""
            if (base.isNotEmpty()) {
                val normalizedQualifier =
                    if (qualifier.isEmpty() || QUALIFIER_QUALITY_RE.matches(qualifier)) {
                        ""
                    } else {
                        "@$qualifier"
                    }
                return "tvg:$base$normalizedQualifier"
            }
        }

        val normalizedName = channel.name
            .lowercase(Locale.US)
            .replace(NAME_QUALITY_TOKENS_RE, "")
            .replace(NON_ALNUM_RE, " ")
            .trim()
        if (normalizedName.isEmpty()) {
            return null
        }
        return "name:${channel.sourceType.wireName}|${channel.country.lowercase(Locale.US)}|$normalizedName"
    }

    fun mergeChannels(
        primary: List<Channel>,
        secondary: List<Channel>,
    ): List<Channel> {
        val byUrl = LinkedHashMap<String, Channel>()

        fun insert(channel: Channel) {
            val key = M3uParser.normalizeHttpUrl(channel.url) ?: channel.url
            val existing = byUrl[key]
            byUrl[key] = if (existing == null) {
                channel
            } else {
                enrichChannel(existing, channel)
            }
        }

        for (ch in primary) insert(ch)
        for (ch in secondary) insert(ch)

        return byUrl.values.toList()
    }

    fun mergeChannelsWithPreference(
        liveChannels: List<Channel>,
        fallbackChannels: List<Channel>,
    ): List<Channel> {
        val normalizedLive = liveChannels.map { ch ->
            val nextUrl = normalizeLiveStreamUrl(ch.url)
            if (nextUrl == ch.url) ch else ch.copy(url = nextUrl)
        }
        val mergedLive = mergeChannels(normalizedLive, emptyList())
        val byUrl = LinkedHashMap<String, Channel>()
        val byIdentity = HashMap<String, String>() // idKey -> urlKey

        for (ch in mergedLive) {
            val urlKey = M3uParser.normalizeHttpUrl(ch.url) ?: ch.url
            byUrl[urlKey] = ch
            val idKey = getChannelIdentityKey(ch)
            if (idKey != null && !byIdentity.containsKey(idKey)) {
                byIdentity[idKey] = urlKey
            }
        }

        for (rawFb in fallbackChannels) {
            val normalizedFbUrl = normalizeLiveStreamUrl(rawFb.url)
            val fb = if (normalizedFbUrl == rawFb.url) rawFb else rawFb.copy(url = normalizedFbUrl)
            val urlKey = M3uParser.normalizeHttpUrl(fb.url) ?: fb.url
            val existingByUrl = byUrl[urlKey]
            if (existingByUrl != null) {
                byUrl[urlKey] = enrichChannel(existingByUrl, fb)
                continue
            }

            val idKey = getChannelIdentityKey(fb)
            val existingUrlKey = if (idKey != null) byIdentity[idKey] else null
            val existingById = if (existingUrlKey != null) byUrl[existingUrlKey] else null
            if (existingById != null && existingUrlKey != null) {
                if (isUnreliableLiveHost(existingById.url) && !isUnreliableLiveHost(fb.url)) {
                    byUrl.remove(existingUrlKey)
                    val preferred = enrichChannel(fb, existingById)
                    byUrl[urlKey] = preferred
                    byIdentity[idKey!!] = urlKey
                    continue
                }
                byUrl[existingUrlKey] = enrichChannel(existingById, fb)
                continue
            }

            byUrl[urlKey] = fb
            if (idKey != null && !byIdentity.containsKey(idKey)) {
                byIdentity[idKey] = urlKey
            }
        }

        return byUrl.values.toList()
    }

    fun mergeCatalogChannels(
        liveChannels: List<Channel>,
        fallbackChannels: List<Channel>,
        limit: Int = MAX_CATALOG_CHANNELS,
    ): List<Channel> {
        val merged = mergeChannelsWithPreference(liveChannels, fallbackChannels)
            .filter { isAllowedCatalogChannel(it) }
        return capCatalogChannels(merged, limit)
    }
}
