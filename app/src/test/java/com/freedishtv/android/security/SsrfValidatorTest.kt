package com.freedishtv.android.security

import com.freedishtv.android.domain.model.SsrfErrorCode
import com.freedishtv.android.domain.model.SsrfException
import com.freedishtv.android.domain.model.SsrfPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SsrfValidatorTest {

    private fun assertRejected(
        url: String,
        expectedCode: SsrfErrorCode,
        policy: SsrfPolicy = SsrfPolicy.Strict,
    ) {
        try {
            SsrfValidator.validateUrl(url, policy)
            fail("Expected SsrfException($expectedCode) for URL: $url")
        } catch (e: SsrfException) {
            assertEquals("Unexpected error code for URL: $url", expectedCode, e.code)
        }
    }

    @Test
    fun rejectsEmptyAndMalformedUrlsWithControlCharsOrWhitespace() {
        assertRejected("", SsrfErrorCode.MISSING_URL)

        val invalidUrls = listOf(
            "   ",
            "not-a-url",
            "http://",
            "https://",
            "https:///path/only.m3u8",
            "https://example.com/has space.m3u8",
            "https://example.com/tab\t.m3u8",
            "https://example.com/newline\n.m3u8",
            "https://example.com/cr\r.m3u8",
            "https://example.com/ctrl\u0007.m3u8",
            "https://example.com/del\u007f.m3u8",
            "https://example.com:abc/live.m3u8",
            "https://[::1",
            "https://[]:8080/live.m3u8",
            "http://127.0.0.1\\live.m3u8",
            "http://169.254.169.254\\latest/meta-data/",
        )
        for (url in invalidUrls) {
            assertRejected(url, SsrfErrorCode.INVALID_URL)
        }
    }

    @Test
    fun rejectsIdnaUnicodeCompatibilityHostnamesMappingToLocalhost() {
        assertRejected("http://ⓛⓞⓒⓐⓛⓗⓞⓢⓣ/live.m3u8", SsrfErrorCode.SSRF_BLOCKED)
        assertRejected("http://①②⑦.⓪.⓪.①/live.m3u8", SsrfErrorCode.SSRF_BLOCKED)
    }

    @Test
    fun rejectsNonHttpSchemes() {
        val disallowedSchemes = listOf(
            "file:///etc/passwd",
            "content://media/external/video/1",
            "javascript:alert(1)",
            "data:text/html,<script>alert(1)</script>",
            "rtmp://stream.example.com/live",
            "rtsp://camera.example.com/stream1",
            "ftp://ftp.example.com/playlist.m3u",
            "udp://239.0.0.1:1234",
            "FILE:///data/local/tmp/test.m3u8",
        )
        for (url in disallowedSchemes) {
            assertRejected(url, SsrfErrorCode.UNSUPPORTED_SCHEME)
        }
    }

    @Test
    fun rejectsEmbeddedCredentials() {
        val credentialedUrls = listOf(
            "https://user:pass@example.com/live.m3u8",
            "https://token@example.com/live.m3u8",
            "http://admin:secret@[::1]:8080/live.m3u8",
            "https://user:@cdn.example.com/live.m3u8",
        )
        for (url in credentialedUrls) {
            assertRejected(url, SsrfErrorCode.SSRF_BLOCKED)
        }
    }

    @Test
    fun enforcesAllowedAndBlockedPorts() {
        val blockedPorts = listOf(21, 22, 25, 445, 1433, 3306, 3389, 5432, 6379, 9200, 11211, 27017, 0, 65536)
        for (port in blockedPorts) {
            assertRejected("https://93.184.216.34:$port/live.m3u8", SsrfErrorCode.SSRF_BLOCKED)
        }

        val allowedPorts = listOf(80, 443, 8080, 8443, 1935)
        for (port in allowedPorts) {
            val validated = SsrfValidator.validateUrl("https://93.184.216.34:$port/live.m3u8")
            assertEquals(port, validated.port)
        }
    }

    @Test
    fun rejectsBlockedHostnamesAndSuffixes() {
        val blockedHosts = listOf(
            "http://localhost/live.m3u8",
            "http://LOCALHOST./live.m3u8",
            "http://sub.localhost/live.m3u8",
            "http://sub.LOCALHOST./live.m3u8",
            "http://localhost.localdomain/live.m3u8",
            "http://ip6-localhost/live.m3u8",
            "http://ip6-loopback/live.m3u8",
            "http://printer.local/live.m3u8",
            "http://service.local./live.m3u8",
            "http://db.internal/live.m3u8",
            "http://db.internal./live.m3u8",
            "http://metadata.google.internal/computeMetadata/v1/",
            "http://METADATA.GOOGLE.INTERNAL./computeMetadata/v1/",
            "http://metadata.goog/computeMetadata/v1/",
        )
        for (url in blockedHosts) {
            assertRejected(url, SsrfErrorCode.SSRF_BLOCKED)
        }
    }

    @Test
    fun rejectsNonCanonicalIpv4Obfuscations() {
        val obfuscated = listOf(
            "http://2130706433/",
            "http://0/",
            "http://2852039166/latest/meta-data/",
            "http://167772161/",
            "http://0x7f000001/",
            "http://0xa9fea9fe/latest/meta-data/",
            "http://0x7f.0.0.1/",
            "http://0177.0.0.1/",
            "http://127.00.0.1/",
            "http://127.1/",
            "http://foo.127/",
        )
        for (url in obfuscated) {
            assertRejected(url, SsrfErrorCode.SSRF_BLOCKED)
        }
    }

    @Test
    fun rejectsAllBlockedIpv4CidrRangesAndAcceptsAdjacentPublicIpv4() {
        val blockedIpv4 = listOf(
            "0.0.0.0",       // 0.0.0.0/8
            "0.255.255.254", // 0.0.0.0/8
            "10.0.0.1",      // 10.0.0.0/8
            "10.255.255.254",// 10.0.0.0/8
            "100.64.0.1",    // 100.64.0.0/10
            "100.127.255.254",
            "127.0.0.1",     // 127.0.0.0/8
            "127.255.255.254",
            "169.254.0.1",   // 169.254.0.0/16
            "169.254.169.254",
            "172.16.0.1",    // 172.16.0.0/12
            "172.31.255.254",
            "192.0.0.1",     // 192.0.0.0/24
            "192.0.2.1",     // 192.0.2.0/24
            "192.168.0.1",   // 192.168.0.0/16
            "192.168.255.254",
            "198.18.0.1",    // 198.18.0.0/15
            "198.19.255.254",
            "198.51.100.1",  // 198.51.100.0/24
            "203.0.113.1",   // 203.0.113.0/24
            "224.0.0.1",     // 224.0.0.0/4 multicast
            "239.255.255.255",
            "240.0.0.1",     // 240.0.0.0/4 reserved
            "255.255.255.255",
        )
        for (ip in blockedIpv4) {
            assertTrue("Expected isBlockedIp($ip)", SsrfValidator.isBlockedIp(ip))
            assertRejected("http://$ip/live.m3u8", SsrfErrorCode.SSRF_BLOCKED)
        }

        val publicIpv4 = listOf(
            "93.184.216.34",
            "8.8.8.8",
            "1.1.1.1",
            "100.63.255.254",
            "100.128.0.1",
            "172.15.255.254",
            "172.32.0.1",
            "192.0.1.1",
            "198.17.255.254",
            "198.20.0.1",
        )
        for (ip in publicIpv4) {
            assertFalse("Expected public IPv4 not blocked: $ip", SsrfValidator.isBlockedIp(ip))
            val validated = SsrfValidator.validateUrl("https://$ip/live.m3u8")
            assertEquals(ip, validated.hostname)
            assertFalse(validated.loopbackTestAllowed)
        }
    }

    @Test
    fun rejectsBlockedIpv6RangesAndZoneIdsAndAcceptsPublicIpv6() {
        assertTrue(SsrfValidator.isBlockedIp("fe80::1%eth0"))
        assertTrue(SsrfValidator.isBlockedIp("[fe80::1%wlan0]"))

        val blockedIpv6 = listOf(
            "::1",
            "::",
            "fc00::1",
            "fd12:3456:789a::1",
            "fe80::1",
            "fec0::1",
            "ff02::1",
            "100::1",
            "64:ff9b::7f00:1",
            "64:ff9b:1::1",
            "2002:7f00:1::",
            "2001:0::1",
            "2001:2::1",
            "2001:20::1",
            "2001:db8::1",
            "::ffff:0:127.0.0.1",
            "::ffff:127.0.0.1",
            "0:0:0:0:0:ffff:127.0.0.1",
            "::ffff:7f00:1",
            "::ffff:169.254.169.254",
            "::ffff:a9fe:a9fe",
            "::ffff:10.0.0.1",
            "::ffff:192.168.1.1",
            "::ffff:0:0",
            "::127.0.0.1",
        )
        for (ip in blockedIpv6) {
            assertTrue("Expected isBlockedIp($ip)", SsrfValidator.isBlockedIp(ip))
            assertRejected("http://[$ip]/live.m3u8", SsrfErrorCode.SSRF_BLOCKED)
        }

        val publicIpv6 = listOf(
            "2606:4700:4700::1111",
            "2001:4860:4860::8888",
            "::ffff:93.184.216.34",
        )
        for (ip in publicIpv6) {
            assertFalse("Expected public IPv6 not blocked: $ip", SsrfValidator.isBlockedIp(ip))
            val validated = SsrfValidator.validateUrl("https://[$ip]/live.m3u8")
            assertFalse(validated.loopbackTestAllowed)
        }
    }

    @Test
    fun acceptsPublicDomainsAndDifferentiatesStrictVsTestPolicies() {
        val publicDomain = SsrfValidator.validateUrl("HTTPS://Stream.Example.COM:8080/live/master.m3u8")
        assertEquals("stream.example.com", publicDomain.hostname)
        assertEquals(8080, publicDomain.port)
        assertFalse(publicDomain.loopbackTestAllowed)

        // Strict policy rejects loopback even on port 8080
        assertRejected("http://127.0.0.1:8080/live.m3u8", SsrfErrorCode.SSRF_BLOCKED, SsrfPolicy.Strict)
        assertRejected("http://localhost:8080/live.m3u8", SsrfErrorCode.SSRF_BLOCKED, SsrfPolicy.Strict)
        assertRejected("http://[::1]:8080/live.m3u8", SsrfErrorCode.SSRF_BLOCKED, SsrfPolicy.Strict)

        // Test policy allows loopback ONLY on explicitly allowlisted ports
        val testPolicy = SsrfPolicy.Test(setOf(8080))
        for (allowedUrl in listOf(
            "http://127.0.0.1:8080/live.m3u8",
            "http://localhost:8080/live.m3u8",
            "http://[::1]:8080/live.m3u8",
        )) {
            val res = SsrfValidator.validateUrl(allowedUrl, testPolicy)
            assertTrue("Expected loopbackTestAllowed for $allowedUrl", res.loopbackTestAllowed)
            assertEquals(8080, res.port)
        }

        // Non-allowlisted loopback port, IPv4-mapped loopback, or non-loopback private IP remain blocked
        assertRejected("http://127.0.0.1:9090/live.m3u8", SsrfErrorCode.SSRF_BLOCKED, testPolicy)
        assertRejected("http://localhost:9090/live.m3u8", SsrfErrorCode.SSRF_BLOCKED, testPolicy)
        assertRejected("http://[::ffff:127.0.0.1]:8080/live.m3u8", SsrfErrorCode.SSRF_BLOCKED, testPolicy)
        assertRejected("http://169.254.169.254:8080/latest/meta-data/", SsrfErrorCode.SSRF_BLOCKED, testPolicy)
        assertRejected("http://10.0.0.1:8080/live.m3u8", SsrfErrorCode.SSRF_BLOCKED, testPolicy)
    }
}
