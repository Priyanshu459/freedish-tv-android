package com.freedishtv.android.security

import com.freedishtv.android.domain.model.SsrfErrorCode
import com.freedishtv.android.domain.model.SsrfException
import com.freedishtv.android.domain.model.SsrfPolicy
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Locale

data class ValidatedUrl(
    val httpUrl: HttpUrl,
    val normalizedUrl: String,
    val hostname: String,
    val port: Int,
    val loopbackTestAllowed: Boolean,
)

object SsrfValidator {

    private val BLOCKED_HOSTNAMES = setOf(
        "localhost",
        "localhost.localdomain",
        "ip6-localhost",
        "ip6-loopback",
        "metadata.google.internal",
        "metadata.goog",
    )

    private val DANGEROUS_PORTS = setOf(
        1433, 3306, 3389, 5432, 6379, 9200, 11211, 27017,
    )

    private val SCHEME_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):(.*)$")
    private val NUMERIC_OR_HEX_OR_OCTAL_LABEL_REGEX = Regex("^(?:0[xX][0-9a-fA-F]+|0[0-7]+|\\d+)$")
    private val HEX_SEGMENT_REGEX = Regex("^[0-9a-fA-F]{1,4}$")
    private val ALPHA_REGEX = Regex("[a-z]")

    fun hasControlOrWhitespace(value: String): Boolean {
        for (ch in value) {
            val code = ch.code
            if (code <= 0x20 || code == 0x7f || ch.isWhitespace()) {
                return true
            }
        }
        return false
    }

    fun normalizeHostname(hostname: String): String {
        var clean = hostname.trim().lowercase(Locale.US)
        if (clean.startsWith('[') && clean.endsWith(']') && clean.length >= 2) {
            clean = clean.substring(1, clean.length - 1)
        }
        while (clean.endsWith('.')) {
            clean = clean.dropLast(1)
        }
        return clean
    }

    fun isBlockedHostname(hostname: String): Boolean {
        val clean = normalizeHostname(hostname)
        if (clean.isEmpty()) return true
        if (clean in BLOCKED_HOSTNAMES) return true
        return clean.endsWith(".localhost") ||
            clean.endsWith(".local") ||
            clean.endsWith(".internal")
    }

    fun isBlockedPort(port: Int): Boolean {
        if (port < 1 || port > 65535) return true
        if (port < 1024 && port != 80 && port != 443) return true
        return port in DANGEROUS_PORTS
    }

    fun isLoopbackHostname(hostname: String): Boolean {
        val clean = normalizeHostname(hostname)
        return clean == "127.0.0.1" || clean == "localhost" || clean == "::1"
    }

    fun parseCanonicalIpv4ToUint32(ip: String): Long? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        var result = 0L
        for (part in parts) {
            if (part.isEmpty() || part.length > 3) return null
            if (part.length > 1 && part[0] == '0') return null
            for (ch in part) {
                if (ch !in '0'..'9') return null
            }
            val num = part.toIntOrNull() ?: return null
            if (num < 0 || num > 255) return null
            result = ((result shl 8) or num.toLong()) and 0xffffffffL
        }
        return result
    }

    fun isNonCanonicalIpLiteral(hostname: String): Boolean {
        val clean = normalizeHostname(hostname)
        if (clean.isEmpty() || clean.contains(':')) return false
        if (parseCanonicalIpv4ToUint32(clean) != null) return false

        val labels = clean.split('.')
        if (labels.any { it.isEmpty() }) return true

        // Single numeric/hex/octal label (e.g. 2130706433, 0, 0x7f000001)
        if (labels.size == 1 && NUMERIC_OR_HEX_OR_OCTAL_LABEL_REGEX.matches(labels[0])) {
            return true
        }

        // All numeric/hex/octal labels (e.g. 0177.0.0.1, 127.1, 127.00.0.1, 0x7f.0.0.1)
        if (labels.all { NUMERIC_OR_HEX_OR_OCTAL_LABEL_REGEX.matches(it) }) {
            return true
        }

        // Any domain whose final TLD label has no alphabetic character (e.g. foo.127 or 0x7f.1)
        val tld = labels.last()
        if (!ALPHA_REGEX.containsMatchIn(tld)) {
            return true
        }

        return false
    }

    fun isBlockedIpv4Uint32(n: Long): Boolean {
        val unsigned = n and 0xffffffffL
        val firstOctet = (unsigned ushr 24).toInt()
        val top16 = (unsigned ushr 16).toInt()
        val top24 = (unsigned ushr 8).toInt()

        // 0.0.0.0/8 ("this" network)
        if (firstOctet == 0) return true
        // 10.0.0.0/8 (RFC1918)
        if (firstOctet == 10) return true
        // 100.64.0.0/10 (CGNAT)
        if ((unsigned and 0xffc00000L) == 0x64400000L) return true
        // 127.0.0.0/8 (Loopback)
        if (firstOctet == 127) return true
        // 169.254.0.0/16 (Link-local / cloud metadata)
        if (top16 == 0xa9fe) return true
        // 172.16.0.0/12 (RFC1918)
        if ((unsigned and 0xfff00000L) == 0xac100000L) return true
        // 192.0.0.0/24 (IETF protocol assignments)
        if (top24 == 0xc00000) return true
        // 192.0.2.0/24 (TEST-NET-1)
        if (top24 == 0xc00002) return true
        // 192.168.0.0/16 (RFC1918)
        if (top16 == 0xc0a8) return true
        // 198.18.0.0/15 (Benchmarking)
        if ((unsigned and 0xfffe0000L) == 0xc6120000L) return true
        // 198.51.100.0/24 (TEST-NET-2)
        if (top24 == 0xc63364) return true
        // 203.0.113.0/24 (TEST-NET-3)
        if (top24 == 0xcb0071) return true
        // 224.0.0.0/4 (Multicast) and 240.0.0.0/4 (Reserved / Broadcast)
        if ((unsigned ushr 28) >= 0xeL) return true

        return false
    }

    fun parseIpv6Hextets(ip: String): IntArray? {
        val zoneIdx = ip.indexOf('%')
        val clean = (if (zoneIdx != -1) ip.substring(0, zoneIdx) else ip)
            .trim()
            .removeSurrounding("[", "]")
        if (clean.isEmpty() || !clean.contains(':')) return null

        val doubleColonParts = clean.split("::")
        if (doubleColonParts.size > 2) return null

        fun parseSide(side: String): List<Int>? {
            if (side.isEmpty()) return emptyList()
            val tokens = side.split(':')
            val out = mutableListOf<Int>()
            for (i in tokens.indices) {
                val token = tokens[i]
                if (token.isEmpty()) return null
                if (token.contains('.')) {
                    if (i != tokens.lastIndex) return null
                    val ipv4 = parseCanonicalIpv4ToUint32(token) ?: return null
                    out.add(((ipv4 ushr 16) and 0xffffL).toInt())
                    out.add((ipv4 and 0xffffL).toInt())
                } else {
                    if (!HEX_SEGMENT_REGEX.matches(token)) return null
                    out.add(token.toInt(16))
                }
            }
            return out
        }

        val left = parseSide(doubleColonParts[0]) ?: return null
        if (doubleColonParts.size == 1) {
            return if (left.size == 8) left.toIntArray() else null
        }

        val right = parseSide(doubleColonParts[1]) ?: return null
        val missing = 8 - (left.size + right.size)
        if (missing < 1) return null

        val result = IntArray(8)
        var idx = 0
        for (v in left) result[idx++] = v
        idx += missing
        for (v in right) result[idx++] = v
        return result
    }

    fun isBlockedIpv6Hextets(h: IntArray): Boolean {
        if (h.size != 8) return true

        // ::/128 (unspecified)
        if (h.all { it == 0 }) return true

        // ::1/128 (loopback)
        if (h[0] == 0 && h[1] == 0 && h[2] == 0 && h[3] == 0 &&
            h[4] == 0 && h[5] == 0 && h[6] == 0 && h[7] == 1
        ) {
            return true
        }

        // fc00::/7 (Unique Local Address)
        if ((h[0] and 0xfe00) == 0xfc00) return true

        // fe80::/10 (Link-Local)
        if ((h[0] and 0xffc0) == 0xfe80) return true

        // fec0::/10 (Site-local, deprecated)
        if ((h[0] and 0xffc0) == 0xfec0) return true

        // ff00::/8 (Multicast)
        if ((h[0] and 0xff00) == 0xff00) return true

        // 100::/64 (Discard-Only Address Block)
        if (h[0] == 0x0100 && h[1] == 0 && h[2] == 0 && h[3] == 0) return true

        // 64:ff9b::/96 (NAT64 well-known prefix)
        if (h[0] == 0x0064 && h[1] == 0xff9b && h[2] == 0 && h[3] == 0 && h[4] == 0 && h[5] == 0) {
            return true
        }

        // 64:ff9b:1::/48 (NAT64 local-use prefix)
        if (h[0] == 0x0064 && h[1] == 0xff9b && h[2] == 0x0001) return true

        // 2002::/16 (6to4)
        if (h[0] == 0x2002) return true

        // 2001::/32 (Teredo)
        if (h[0] == 0x2001 && h[1] == 0x0000) return true

        // 2001:2::/48 (Benchmarking)
        if (h[0] == 0x2001 && h[1] == 0x0002 && h[2] == 0x0000) return true

        // 2001:20::/28 (ORCHIDv2)
        if (h[0] == 0x2001 && (h[1] and 0xfff0) == 0x0020) return true

        // 2001:db8::/32 (Documentation)
        if (h[0] == 0x2001 && h[1] == 0x0db8) return true

        // ::ffff:0:0:0/96 (IPv4-translated)
        if (h[0] == 0 && h[1] == 0 && h[2] == 0 && h[3] == 0 && h[4] == 0xffff && h[5] == 0) {
            return true
        }

        // ::ffff:0:0/96 (IPv4-mapped IPv6 — both dotted ::ffff:127.0.0.1 and hex ::ffff:7f00:1)
        if (h[0] == 0 && h[1] == 0 && h[2] == 0 && h[3] == 0 && h[4] == 0 && h[5] == 0xffff) {
            val ipv4 = ((h[6].toLong() shl 16) or h[7].toLong()) and 0xffffffffL
            return isBlockedIpv4Uint32(ipv4)
        }

        // ::/96 (IPv4-compatible IPv6)
        if (h[0] == 0 && h[1] == 0 && h[2] == 0 && h[3] == 0 && h[4] == 0 && h[5] == 0) {
            val ipv4 = ((h[6].toLong() shl 16) or h[7].toLong()) and 0xffffffffL
            return isBlockedIpv4Uint32(ipv4)
        }

        return false
    }

    fun isBlockedIp(ip: String): Boolean {
        val zoneIdx = ip.indexOf('%')
        val clean = (if (zoneIdx != -1) ip.substring(0, zoneIdx) else ip)
            .trim()
            .removeSurrounding("[", "]")
        if (clean.isEmpty()) return true

        if (clean.contains(':')) {
            val hextets = parseIpv6Hextets(clean) ?: return true
            return isBlockedIpv6Hextets(hextets)
        }

        val ipv4 = parseCanonicalIpv4ToUint32(clean) ?: return true
        return isBlockedIpv4Uint32(ipv4)
    }

    fun isBlockedIp(address: InetAddress): Boolean {
        return when (address) {
            is Inet4Address -> {
                val bytes = address.address
                val n = ((bytes[0].toLong() and 0xffL) shl 24) or
                    ((bytes[1].toLong() and 0xffL) shl 16) or
                    ((bytes[2].toLong() and 0xffL) shl 8) or
                    (bytes[3].toLong() and 0xffL)
                isBlockedIpv4Uint32(n)
            }
            is Inet6Address -> {
                val bytes = address.address
                val hextets = IntArray(8) { i ->
                    ((bytes[i * 2].toInt() and 0xff) shl 8) or
                        (bytes[i * 2 + 1].toInt() and 0xff)
                }
                isBlockedIpv6Hextets(hextets)
            }
            else -> isBlockedIp(address.hostAddress ?: "")
        }
    }

    fun isLoopbackIp(address: InetAddress): Boolean {
        if (address.isLoopbackAddress) return true
        val hostAddress = address.hostAddress ?: return false
        val zoneIdx = hostAddress.indexOf('%')
        val clean = if (zoneIdx != -1) hostAddress.substring(0, zoneIdx) else hostAddress
        if (!clean.contains(':')) {
            val ipv4 = parseCanonicalIpv4ToUint32(clean) ?: return false
            return (ipv4 ushr 24) == 127L
        }
        val h = parseIpv6Hextets(clean) ?: return false
        if (h[0] == 0 && h[1] == 0 && h[2] == 0 && h[3] == 0 &&
            h[4] == 0 && h[5] == 0 && h[6] == 0 && h[7] == 1
        ) {
            return true
        }
        if (h[0] == 0 && h[1] == 0 && h[2] == 0 && h[3] == 0 &&
            h[4] == 0 && h[5] == 0xffff
        ) {
            val ipv4 = ((h[6].toLong() shl 16) or h[7].toLong()) and 0xffffffffL
            return (ipv4 ushr 24) == 127L
        }
        return false
    }

    fun validateUrl(
        rawUrl: String,
        policy: SsrfPolicy = SsrfPolicy.Strict,
    ): ValidatedUrl {
        if (rawUrl.isEmpty()) {
            throw SsrfException(
                code = SsrfErrorCode.MISSING_URL,
                httpStatusCode = 400,
                message = "Missing URL.",
            )
        }
        if (hasControlOrWhitespace(rawUrl)) {
            throw SsrfException(
                code = SsrfErrorCode.INVALID_URL,
                httpStatusCode = 400,
                message = "Malformed URL: whitespace or control characters are not allowed.",
            )
        }

        val schemeMatch = SCHEME_REGEX.matchEntire(rawUrl)
            ?: throw SsrfException(
                code = SsrfErrorCode.INVALID_URL,
                httpStatusCode = 400,
                message = "Malformed URL.",
            )

        val scheme = schemeMatch.groupValues[1].lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") {
            throw SsrfException(
                code = SsrfErrorCode.UNSUPPORTED_SCHEME,
                httpStatusCode = 403,
                message = "Unsupported URL scheme \"$scheme\". Only http and https are allowed.",
            )
        }

        val afterScheme = schemeMatch.groupValues[2]
        if (!afterScheme.startsWith("//")) {
            throw SsrfException(
                code = SsrfErrorCode.INVALID_URL,
                httpStatusCode = 400,
                message = "Malformed URL.",
            )
        }
        val rest = afterScheme.substring(2)
        if (rest.isEmpty()) {
            throw SsrfException(
                code = SsrfErrorCode.INVALID_URL,
                httpStatusCode = 400,
                message = "URL is missing an authority.",
            )
        }

        var slashIdx = rest.length
        for (i in rest.indices) {
            val ch = rest[i]
            if (ch == '\\') {
                throw SsrfException(
                    code = SsrfErrorCode.INVALID_URL,
                    httpStatusCode = 400,
                    message = "Malformed URL: backslash is not permitted in authority.",
                )
            }
            if (ch == '/' || ch == '?' || ch == '#') {
                slashIdx = i
                break
            }
        }
        val authority = rest.substring(0, slashIdx)
        if (authority.isEmpty()) {
            throw SsrfException(
                code = SsrfErrorCode.INVALID_URL,
                httpStatusCode = 400,
                message = "URL is missing a hostname.",
            )
        }

        if ('@' in authority) {
            throw SsrfException(
                code = SsrfErrorCode.SSRF_BLOCKED,
                httpStatusCode = 403,
                message = "Embedded URL credentials are not permitted.",
            )
        }

        val rawHost: String
        val explicitPort: Int?
        if (authority.startsWith('[')) {
            val closeBracket = authority.indexOf(']')
            if (closeBracket <= 1) {
                throw SsrfException(
                    code = SsrfErrorCode.INVALID_URL,
                    httpStatusCode = 400,
                    message = "Malformed IPv6 host in URL.",
                )
            }
            rawHost = authority.substring(1, closeBracket)
            val portSuffix = authority.substring(closeBracket + 1)
            explicitPort = parsePortSuffix(portSuffix)
        } else {
            val colonIdx = authority.indexOf(':')
            if (colonIdx != -1) {
                if (authority.indexOf(':', colonIdx + 1) != -1) {
                    throw SsrfException(
                        code = SsrfErrorCode.INVALID_URL,
                        httpStatusCode = 400,
                        message = "Malformed host:port in URL.",
                    )
                }
                rawHost = authority.substring(0, colonIdx)
                explicitPort = parsePortSuffix(authority.substring(colonIdx))
            } else {
                rawHost = authority
                explicitPort = null
            }
        }

        val hostname = normalizeHostname(rawHost)
        if (hostname.isEmpty()) {
            throw SsrfException(
                code = SsrfErrorCode.INVALID_URL,
                httpStatusCode = 400,
                message = "URL is missing a valid hostname.",
            )
        }

        val effectivePort = explicitPort ?: if (scheme == "https") 443 else 80
        val loopbackTestAllowed = policy is SsrfPolicy.Test &&
            isLoopbackHostname(hostname) &&
            effectivePort in policy.allowTestLoopbackPorts

        if (!loopbackTestAllowed) {
            validateHostAndPort(
                hostname = hostname,
                port = effectivePort,
                checkNonAsciiTld = false,
            )
        }

        val httpUrl = rawUrl.toHttpUrlOrNull()
            ?: throw SsrfException(
                code = SsrfErrorCode.INVALID_URL,
                httpStatusCode = 400,
                message = "Malformed upstream URL.",
            )

        if (httpUrl.username.isNotEmpty() || httpUrl.password.isNotEmpty()) {
            throw SsrfException(
                code = SsrfErrorCode.SSRF_BLOCKED,
                httpStatusCode = 403,
                message = "Embedded URL credentials are not permitted.",
            )
        }

        val canonicalHost = normalizeHostname(httpUrl.host)
        val canonicalPort = httpUrl.port
        if (canonicalHost.isEmpty()) {
            throw SsrfException(
                code = SsrfErrorCode.INVALID_URL,
                httpStatusCode = 400,
                message = "URL is missing a valid hostname.",
            )
        }

        if (!loopbackTestAllowed) {
            validateHostAndPort(
                hostname = canonicalHost,
                port = canonicalPort,
                checkNonAsciiTld = true,
            )
        }

        return ValidatedUrl(
            httpUrl = httpUrl,
            normalizedUrl = httpUrl.toString(),
            hostname = canonicalHost,
            port = canonicalPort,
            loopbackTestAllowed = loopbackTestAllowed,
        )
    }

    private fun validateHostAndPort(
        hostname: String,
        port: Int,
        checkNonAsciiTld: Boolean,
    ) {
        if (isBlockedPort(port)) {
            throw SsrfException(
                code = SsrfErrorCode.SSRF_BLOCKED,
                httpStatusCode = 403,
                message = "Blocked target port $port.",
            )
        }

        if (isBlockedHostname(hostname)) {
            throw SsrfException(
                code = SsrfErrorCode.SSRF_BLOCKED,
                httpStatusCode = 403,
                message = "Blocked local or internal hostname \"$hostname\".",
            )
        }

        if (hostname.contains(':')) {
            val hextets = parseIpv6Hextets(hostname)
                ?: throw SsrfException(
                    code = SsrfErrorCode.INVALID_URL,
                    httpStatusCode = 400,
                    message = "Malformed IPv6 address \"$hostname\".",
                )
            if (isBlockedIpv6Hextets(hextets)) {
                throw SsrfException(
                    code = SsrfErrorCode.SSRF_BLOCKED,
                    httpStatusCode = 403,
                    message = "Blocked private or reserved IPv6 address \"$hostname\".",
                )
            }
            return
        }

        val hasNonAscii = hostname.any { it.code > 0x7f }
        if (checkNonAsciiTld || !hasNonAscii) {
            if (isNonCanonicalIpLiteral(hostname)) {
                throw SsrfException(
                    code = SsrfErrorCode.SSRF_BLOCKED,
                    httpStatusCode = 403,
                    message = "Non-canonical IPv4 obfuscation \"$hostname\" is not permitted.",
                )
            }
        }

        val ipv4Uint32 = parseCanonicalIpv4ToUint32(hostname)
        if (ipv4Uint32 != null && isBlockedIpv4Uint32(ipv4Uint32)) {
            throw SsrfException(
                code = SsrfErrorCode.SSRF_BLOCKED,
                httpStatusCode = 403,
                message = "Blocked private or reserved IPv4 address \"$hostname\".",
            )
        }
    }

    private fun parsePortSuffix(portSuffix: String): Int? {
        if (portSuffix.isEmpty()) return null
        if (!portSuffix.startsWith(':')) {
            throw SsrfException(
                code = SsrfErrorCode.INVALID_URL,
                httpStatusCode = 400,
                message = "Malformed port in URL.",
            )
        }
        val portDigits = portSuffix.substring(1)
        if (portDigits.isEmpty() || !portDigits.all { it in '0'..'9' }) {
            throw SsrfException(
                code = SsrfErrorCode.INVALID_URL,
                httpStatusCode = 400,
                message = "Malformed port in URL.",
            )
        }
        val port = portDigits.toIntOrNull()
        if (port == null || port < 1 || port > 65535) {
            throw SsrfException(
                code = SsrfErrorCode.SSRF_BLOCKED,
                httpStatusCode = 403,
                message = "Blocked or out-of-range port.",
            )
        }
        return port
    }
}
