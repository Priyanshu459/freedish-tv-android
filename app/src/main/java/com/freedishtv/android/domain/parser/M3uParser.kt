package com.freedishtv.android.domain.parser

import com.freedishtv.android.domain.model.Channel
import com.freedishtv.android.domain.model.ChannelSourceType
import com.freedishtv.android.domain.model.ParseM3uOptions
import com.freedishtv.android.domain.model.ParseM3uResult
import com.freedishtv.android.domain.model.ParseM3uStats
import java.util.Locale

object M3uParser {

    private data class PendingExtInf(
        val rawTitle: String,
        val attrs: Map<String, String>,
    )

    private data class PendingVlcOpts(
        val userAgent: String? = null,
        val referrer: String? = null,
    )

    private val COUNTRY_CODE_MAP: Map<String, String> = mapOf(
        "in" to "India",
        "uk" to "United Kingdom",
        "gb" to "United Kingdom",
        "us" to "United States",
        "de" to "Germany",
        "fr" to "France",
        "jp" to "Japan",
        "qa" to "Qatar",
        "ae" to "UAE",
        "es" to "Spain",
        "sg" to "Singapore",
        "au" to "Australia",
        "ca" to "Canada",
        "it" to "Italy",
        "ru" to "Russia",
        "kr" to "South Korea",
        "cn" to "China",
        "br" to "Brazil",
        "bd" to "Bangladesh",
        "np" to "Nepal",
        "lk" to "Sri Lanka",
        "int" to "International",
    )

    private val LANGUAGE_PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("\\b(telugu|dd\\s*yadagiri|dd\\s*saptagiri)\\b", RegexOption.IGNORE_CASE) to "Telugu",
        Regex("\\b(tamil|dd\\s*podhigai|dd\\s*tamil)\\b", RegexOption.IGNORE_CASE) to "Tamil",
        Regex("\\b(bengali|bangla|dd\\s*bangla)\\b", RegexOption.IGNORE_CASE) to "Bengali",
        Regex("\\b(marathi|dd\\s*sahyadri)\\b", RegexOption.IGNORE_CASE) to "Marathi",
        Regex("\\b(punjabi|dd\\s*punjabi)\\b", RegexOption.IGNORE_CASE) to "Punjabi",
        Regex("\\b(malayalam|dd\\s*malayalam)\\b", RegexOption.IGNORE_CASE) to "Malayalam",
        Regex("\\b(kannada|dd\\s*chandana)\\b", RegexOption.IGNORE_CASE) to "Kannada",
        Regex("\\b(gujarati|dd\\s*girnar)\\b", RegexOption.IGNORE_CASE) to "Gujarati",
        Regex("\\b(odia|oriya|dd\\s*odia)\\b", RegexOption.IGNORE_CASE) to "Odia",
        Regex("\\b(urdu|dd\\s*kashir|dd\\s*urdu)\\b", RegexOption.IGNORE_CASE) to "Urdu",
        Regex("\\b(bhojpuri|dd\\s*bihar)\\b", RegexOption.IGNORE_CASE) to "Bhojpuri",
        Regex("\\b(assamese|dd\\s*assam|dd\\s*north\\s*east)\\b", RegexOption.IGNORE_CASE) to "Assamese",
        Regex(
            "\\b(dd\\s*india|wion|dw\\s*english|france\\s*24|al\\s*jazeera|nhk\\s*world|cna|euronews|bbc|cnn|ndtv\\s*24x7|times\\s*now|republic\\s*world|cnbc|english)\\b",
            RegexOption.IGNORE_CASE,
        ) to "English",
        Regex(
            "\\b(dd\\s*national|dd\\s*news|dd\\s*bharati|dd\\s*kisan|dd\\s*sports|sansad\\s*tv|aaj\\s*tak|abp\\s*news|zee\\s*news|india\\s*tv|news18\\s*india|hindi)\\b",
            RegexOption.IGNORE_CASE,
        ) to "Hindi",
    )

    private val QUALITY_REGEX = Regex(
        "\\((2160p|1440p|1080p|720p|576p|480p|360p|240p)\\)|\\[(2160p|1440p|1080p|720p|576p|480p|360p|240p)\\]|\\b(2160p|1440p|1080p|720p|576p|480p|360p|240p)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val NOISE_TAG_REGEX = Regex(
        "\\s*(?:\\[(?:geo-blocked|not\\s*24\\/7|offline|2160p|1440p|1080p|720p|576p|480p|360p|240p)\\]|\\((?:geo-blocked|not\\s*24\\/7|offline|2160p|1440p|1080p|720p|576p|480p|360p|240p)\\))",
        RegexOption.IGNORE_CASE,
    )

    private val SCHEME_REGEX = Regex("^(https?)://(.*)$", RegexOption.IGNORE_CASE)
    private val PORT_DIGITS_REGEX = Regex("^:\\d+$")
    private val DURATION_PREFIX_REGEX = Regex("^[+-]?\\d+(?:\\.\\d+)?(?=\\s|$)")
    private val TVG_COUNTRY_SUFFIX_REGEX = Regex("\\.([a-z]{2,3})(?:@|$)", RegexOption.IGNORE_CASE)
    private val FREEDISH_NAME_HIGHLIGHT_REGEX = Regex("^(dd\\b|doordarshan\\b|sansad\\s*tv\\b)", RegexOption.IGNORE_CASE)
    private val FREEDISH_TVG_HIGHLIGHT_REGEX = Regex("^(dd|doordarshan|sansadtv)", RegexOption.IGNORE_CASE)
    private val MULTI_SPACE_REGEX = Regex("\\s{2,}")
    private val LINE_SPLIT_REGEX = Regex("\\r?\\n")

    private fun hasControlOrWhitespace(value: String): Boolean {
        for (ch in value) {
            val code = ch.code
            if (code <= 0x20 || code == 0x7f || ch.isWhitespace()) {
                return true
            }
        }
        return false
    }

    fun normalizeHttpUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || hasControlOrWhitespace(trimmed)) {
            return null
        }

        val schemeMatch = SCHEME_REGEX.matchEntire(trimmed) ?: return null
        val scheme = schemeMatch.groupValues[1].lowercase(Locale.US)
        val rest = schemeMatch.groupValues[2]
        if (rest.isEmpty()) {
            return null
        }

        var slashIdx = rest.length
        for (i in rest.indices) {
            val ch = rest[i]
            if (ch == '\\') {
                return null
            }
            if (ch == '/' || ch == '?' || ch == '#') {
                slashIdx = i
                break
            }
        }

        val authority = rest.substring(0, slashIdx)
        var suffix = rest.substring(slashIdx)
        if (authority.isEmpty()) {
            return null
        }

        if (authority.lastIndexOf('@') != -1) {
            return null
        }

        val normalizedHostPort: String
        if (authority.startsWith('[')) {
            val closeBracket = authority.indexOf(']')
            if (closeBracket == -1 || closeBracket == 1) {
                return null
            }
            val ipv6Host = authority.substring(0, closeBracket + 1).lowercase(Locale.US)
            val portPart = authority.substring(closeBracket + 1)
            if (portPart.isNotEmpty() && !PORT_DIGITS_REGEX.matches(portPart)) {
                return null
            }
            val isDefaultPort =
                (scheme == "http" && portPart == ":80") ||
                    (scheme == "https" && portPart == ":443")
            normalizedHostPort = if (isDefaultPort) ipv6Host else "$ipv6Host$portPart"
        } else {
            val colonIdx = authority.indexOf(':')
            var host = authority
            var portPart = ""
            if (colonIdx != -1) {
                host = authority.substring(0, colonIdx)
                portPart = authority.substring(colonIdx)
                if (!PORT_DIGITS_REGEX.matches(portPart)) {
                    return null
                }
            }
            host = host.lowercase(Locale.US)
            if (host.isEmpty()) {
                return null
            }
            val isDefaultPort =
                (scheme == "http" && portPart == ":80") ||
                    (scheme == "https" && portPart == ":443")
            normalizedHostPort = if (isDefaultPort) host else "$host$portPart"
        }

        suffix = when {
            suffix.isEmpty() -> "/"
            suffix.startsWith('?') || suffix.startsWith('#') -> "/$suffix"
            else -> suffix
        }

        return "$scheme://$normalizedHostPort$suffix"
    }

    fun computeChannelId(
        sourceType: ChannelSourceType,
        normalizedUrl: String,
    ): String {
        val input = "${sourceType.wireName}\u0000$normalizedUrl"
        var h1: Int = 0x811c9dc5.toInt()
        var h2: Int = 0x9e3779b9.toInt()

        for (i in input.indices) {
            val code = input[i].code
            h1 = h1 xor code
            h1 *= 0x01000193

            h2 = h2 xor (code + ((i and 0xff) shl 8))
            h2 *= 0x85ebca6b.toInt()
            h2 = (h2 shl 13) or (h2 ushr 19)
        }

        val hex1 = (h1.toLong() and 0xffffffffL).toString(16).padStart(8, '0')
        val hex2 = (h2.toLong() and 0xffffffffL).toString(16).padStart(8, '0')
        return "${sourceType.wireName}_${hex1}${hex2}"
    }

    private fun unescapeQuoted(value: String): String {
        if ('\\' !in value) return value.trim()
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '\\' && i + 1 < value.length) {
                val next = value[i + 1]
                if (next == '"' || next == '\'' || next == '\\') {
                    sb.append(next)
                    i += 2
                    continue
                }
            }
            sb.append(ch)
            i += 1
        }
        return sb.toString().trim()
    }

    private fun isAttrKeyChar(ch: Char): Boolean {
        return ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_' || ch == '-'
    }

    private fun parseExtInf(line: String): PendingExtInf {
        val colonIdx = line.indexOf(':')
        val rest = if (colonIdx >= 0) line.substring(colonIdx + 1) else line
        var quoteChar: Char? = null
        var escaped = false
        var commaIdx = -1

        for (i in rest.indices) {
            val ch = rest[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (quoteChar != null) {
                if (ch == '\\') {
                    escaped = true
                } else if (ch == quoteChar) {
                    quoteChar = null
                }
                continue
            }
            if (ch == '"' || ch == '\'') {
                quoteChar = ch
            } else if (ch == ',') {
                commaIdx = i
                break
            }
        }

        val headerPart = (if (commaIdx >= 0) rest.substring(0, commaIdx) else rest).trim()
        val rawTitle = if (commaIdx >= 0) rest.substring(commaIdx + 1).trim() else ""

        val attrsPart = DURATION_PREFIX_REGEX.replaceFirst(headerPart, "").trim()
        val attrs = LinkedHashMap<String, String>()

        var i = 0
        val n = attrsPart.length
        while (i < n) {
            while (i < n && attrsPart[i].isWhitespace()) {
                i += 1
            }
            if (i >= n) break

            val keyStart = i
            while (i < n && isAttrKeyChar(attrsPart[i])) {
                i += 1
            }
            if (i == keyStart) {
                i += 1
                continue
            }
            val key = attrsPart.substring(keyStart, i).lowercase(Locale.US)

            var lookahead = i
            while (lookahead < n && attrsPart[lookahead].isWhitespace()) {
                lookahead += 1
            }
            if (lookahead >= n || attrsPart[lookahead] != '=') {
                i = lookahead
                continue
            }
            i = lookahead + 1
            while (i < n && attrsPart[i].isWhitespace()) {
                i += 1
            }
            if (i >= n) break

            val valStartChar = attrsPart[i]
            if (valStartChar == '"' || valStartChar == '\'') {
                val closingQuote = valStartChar
                i += 1
                val valStart = i
                var esc = false
                var foundEnd = -1
                while (i < n) {
                    val c = attrsPart[i]
                    if (esc) {
                        esc = false
                    } else if (c == '\\') {
                        esc = true
                    } else if (c == closingQuote) {
                        foundEnd = i
                        break
                    }
                    i += 1
                }
                if (foundEnd != -1) {
                    val rawVal = attrsPart.substring(valStart, foundEnd)
                    val unescaped = unescapeQuoted(rawVal)
                    if (unescaped.isNotEmpty()) {
                        attrs[key] = unescaped
                    }
                    i = foundEnd + 1
                } else {
                    break
                }
            } else {
                val valStart = i
                while (i < n && !attrsPart[i].isWhitespace() && attrsPart[i] != '"' && attrsPart[i] != '\'') {
                    i += 1
                }
                val rawVal = attrsPart.substring(valStart, i).trim()
                if (rawVal.isNotEmpty()) {
                    attrs[key] = rawVal
                }
            }
        }

        return PendingExtInf(rawTitle = rawTitle, attrs = attrs)
    }

    private fun extractNameFromUrl(normalizedUrl: String): String {
        val withoutScheme = normalizedUrl.replaceFirst(Regex("^https?://", RegexOption.IGNORE_CASE), "")
        val slashIdx = withoutScheme.indexOf('/')
        val host = (if (slashIdx == -1) withoutScheme else withoutScheme.substring(0, slashIdx))
            .replaceFirst(Regex(":\\d+$"), "")
        val pathPart = if (slashIdx == -1) {
            ""
        } else {
            withoutScheme.substring(slashIdx + 1).substringBefore('?').substringBefore('#')
        }
        val segments = pathPart.split('/').filter { it.isNotEmpty() }
        val lastSeg = segments.lastOrNull() ?: ""
        val stem = lastSeg.replaceFirst(Regex("\\.(m3u8?|ts|mp4)$", RegexOption.IGNORE_CASE), "")
        if (stem.isNotEmpty() && !stem.equals("index", ignoreCase = true) && !stem.equals("playlist", ignoreCase = true)) {
            return "$host — $stem"
        }
        return host.ifEmpty { "Live Stream" }
    }

    private fun parseCategories(groupTitle: String?): List<String> {
        if (groupTitle.isNullOrBlank()) {
            return listOf("General")
        }
        val parts = groupTitle.split(';', ',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val unique = mutableListOf<String>()
        val seen = HashSet<String>()
        for (part in parts) {
            val key = part.lowercase(Locale.US)
            if (seen.add(key)) {
                unique.add(part)
            }
        }
        return if (unique.isNotEmpty()) unique else listOf("General")
    }

    private fun normalizeCountryValue(rawCountry: String?): String? {
        if (rawCountry.isNullOrBlank()) return null
        val first = rawCountry.split(';', ',').firstOrNull()?.trim() ?: return null
        if (first.isEmpty()) return null
        return COUNTRY_CODE_MAP[first.lowercase(Locale.US)] ?: first
    }

    private fun inferCountryFromTvgId(tvgId: String?): String? {
        if (tvgId.isNullOrBlank()) return null
        val match = TVG_COUNTRY_SUFFIX_REGEX.find(tvgId.trim()) ?: return null
        return COUNTRY_CODE_MAP[match.groupValues[1].lowercase(Locale.US)]
    }

    private fun normalizeLanguageValue(rawLanguage: String?): String? {
        if (rawLanguage.isNullOrBlank()) return null
        val first = rawLanguage.split(';', ',').firstOrNull()?.trim() ?: return null
        return first.ifEmpty { null }
    }

    private fun inferLanguage(
        rawName: String,
        tvgId: String?,
        categories: List<String>,
        defaultLanguage: String?,
    ): String {
        val haystack = "$rawName ${tvgId ?: ""} ${categories.joinToString(" ")}"
        for ((pattern, language) in LANGUAGE_PATTERNS) {
            if (pattern.containsMatchIn(haystack)) {
                return language
            }
        }
        return defaultLanguage ?: "Multilingual"
    }

    private fun extractQualityBadge(rawName: String): String? {
        val match = QUALITY_REGEX.find(rawName) ?: return null
        val badge = match.groupValues.drop(1).firstOrNull { it.isNotEmpty() } ?: return null
        return badge.lowercase(Locale.US)
    }

    private fun cleanChannelName(rawName: String): String {
        val cleaned = NOISE_TAG_REGEX.replace(rawName, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        return cleaned.ifEmpty { rawName.trim() }
    }

    private fun detectFreeDishHighlight(
        sourceType: ChannelSourceType,
        name: String,
        tvgId: String?,
    ): Boolean {
        if (sourceType != ChannelSourceType.FREEDISH) return false
        if (FREEDISH_NAME_HIGHLIGHT_REGEX.containsMatchIn(name)) return true
        if (!tvgId.isNullOrBlank() && FREEDISH_TVG_HIGHLIGHT_REGEX.containsMatchIn(tvgId)) {
            return true
        }
        return false
    }

    private fun sanitizeHeaderValue(value: String?): String? {
        if (value.isNullOrEmpty()) return null
        val sb = StringBuilder(value.length)
        for (ch in value) {
            val code = ch.code
            if (code >= 0x20 && code != 0x7f) {
                sb.append(ch)
            }
        }
        val cleaned = sb.toString().trim()
        return cleaned.ifEmpty { null }
    }

    private fun mergeDuplicateChannel(existing: Channel, incoming: Channel): Channel {
        val mergedCategories = if (
            existing.categories.size == 1 &&
            existing.categories[0] == "General" &&
            !(incoming.categories.size == 1 && incoming.categories[0] == "General")
        ) {
            incoming.categories
        } else {
            val list = existing.categories.toMutableList()
            val seen = existing.categories.map { it.lowercase(Locale.US) }.toHashSet()
            for (cat in incoming.categories) {
                if (cat != "General" && seen.add(cat.lowercase(Locale.US))) {
                    list.add(cat)
                }
            }
            list
        }

        return existing.copy(
            logo = existing.logo ?: incoming.logo,
            tvgId = existing.tvgId ?: incoming.tvgId,
            qualityBadge = existing.qualityBadge ?: incoming.qualityBadge,
            httpUserAgent = existing.httpUserAgent ?: incoming.httpUserAgent,
            httpReferrer = existing.httpReferrer ?: incoming.httpReferrer,
            categories = mergedCategories,
            country = if (existing.country == "International" && incoming.country != "International") {
                incoming.country
            } else {
                existing.country
            },
            language = if (existing.language == "Multilingual" && incoming.language != "Multilingual") {
                incoming.language
            } else {
                existing.language
            },
            isFreeDishHighlight = existing.isFreeDishHighlight || incoming.isFreeDishHighlight,
        )
    }

    fun parseM3U(
        content: String,
        options: ParseM3uOptions,
    ): ParseM3uResult {
        val normalizedContent = content.removePrefix("\uFEFF")
        val lines = normalizedContent.split(LINE_SPLIT_REGEX)

        val channels = mutableListOf<Channel>()
        val indexByUrl = HashMap<String, Int>()
        val usedIds = HashSet<String>()

        var totalEntries = 0
        var parsedCount = 0
        var skippedInvalid = 0
        var duplicatesRemoved = 0

        var pendingExtInf: PendingExtInf? = null
        var pendingVlcOpts = PendingVlcOpts()
        var pendingExtGrp: String? = null

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (line.startsWith('#')) {
                val upper = line.uppercase(Locale.US)
                when {
                    upper.startsWith("#EXTINF:") -> {
                        if (pendingExtInf != null) {
                            skippedInvalid += 1
                        }
                        pendingExtInf = parseExtInf(line)
                        pendingVlcOpts = PendingVlcOpts()
                        pendingExtGrp = null
                    }
                    upper.startsWith("#EXTVLCOPT:") -> {
                        val optBody = line.substring(line.indexOf(':') + 1).trim()
                        val eqIdx = optBody.indexOf('=')
                        if (eqIdx > 0) {
                            val optKey = optBody.substring(0, eqIdx).trim().lowercase(Locale.US)
                            val optVal = optBody.substring(eqIdx + 1).trim()
                            if (optKey == "http-user-agent") {
                                pendingVlcOpts = pendingVlcOpts.copy(
                                    userAgent = sanitizeHeaderValue(optVal),
                                )
                            } else if (optKey == "http-referrer" || optKey == "http-referer") {
                                val refUrl = normalizeHttpUrl(optVal)
                                if (refUrl != null) {
                                    pendingVlcOpts = pendingVlcOpts.copy(referrer = refUrl)
                                }
                            }
                        }
                    }
                    upper.startsWith("#EXTGRP:") -> {
                        val grp = line.substring(line.indexOf(':') + 1).trim()
                        if (grp.isNotEmpty()) {
                            pendingExtGrp = grp
                        }
                    }
                }
                continue
            }

            totalEntries += 1
            val normalizedUrl = normalizeHttpUrl(line)
            if (normalizedUrl == null) {
                skippedInvalid += 1
                pendingExtInf = null
                pendingVlcOpts = PendingVlcOpts()
                pendingExtGrp = null
                continue
            }

            val attrs = pendingExtInf?.attrs ?: emptyMap()
            val rawName = pendingExtInf?.rawTitle?.ifEmpty { null }
                ?: attrs["tvg-name"]
                ?: extractNameFromUrl(normalizedUrl)

            val qualityBadge = extractQualityBadge(rawName)
            val name = cleanChannelName(rawName)
            val tvgId = attrs["tvg-id"]?.ifEmpty { null }
            val logo = attrs["tvg-logo"]?.let { normalizeHttpUrl(it) }
            val categories = parseCategories(attrs["group-title"] ?: pendingExtGrp)
            val country = normalizeCountryValue(attrs["tvg-country"])
                ?: inferCountryFromTvgId(tvgId)
                ?: options.defaultCountry
                ?: "International"
            val language = normalizeLanguageValue(attrs["tvg-language"])
                ?: inferLanguage(rawName, tvgId, categories, options.defaultLanguage)

            val httpUserAgent = pendingVlcOpts.userAgent ?: sanitizeHeaderValue(attrs["http-user-agent"])
            val attrReferrer = attrs["http-referrer"] ?: attrs["http-referer"]
            val httpReferrer = pendingVlcOpts.referrer ?: attrReferrer?.let { normalizeHttpUrl(it) }

            var id = computeChannelId(options.sourceType, normalizedUrl)
            val existingIndex = indexByUrl[normalizedUrl]

            val channel = Channel(
                id = id,
                name = name,
                rawName = rawName,
                url = normalizedUrl,
                logo = logo,
                tvgId = tvgId,
                categories = categories,
                country = country,
                language = language,
                qualityBadge = qualityBadge,
                sourceType = options.sourceType,
                playlistId = if (options.sourceType == ChannelSourceType.IMPORTED) options.playlistId else null,
                httpUserAgent = httpUserAgent,
                httpReferrer = httpReferrer,
                isFreeDishHighlight = detectFreeDishHighlight(options.sourceType, name, tvgId),
            )

            pendingExtInf = null
            pendingVlcOpts = PendingVlcOpts()
            pendingExtGrp = null

            if (existingIndex != null) {
                duplicatesRemoved += 1
                channels[existingIndex] = mergeDuplicateChannel(channels[existingIndex], channel)
                continue
            }

            if (!usedIds.add(id)) {
                var suffix = 2
                while (!usedIds.add("${id}_${suffix}")) {
                    suffix += 1
                }
                id = "${id}_${suffix}"
                channels.add(channel.copy(id = id))
            } else {
                channels.add(channel)
            }
            indexByUrl[normalizedUrl] = channels.lastIndex
            parsedCount += 1
        }

        if (pendingExtInf != null) {
            skippedInvalid += 1
        }

        return ParseM3uResult(
            channels = channels,
            stats = ParseM3uStats(
                totalEntries = totalEntries,
                parsedCount = parsedCount,
                skippedInvalid = skippedInvalid,
                duplicatesRemoved = duplicatesRemoved,
            ),
        )
    }
}
