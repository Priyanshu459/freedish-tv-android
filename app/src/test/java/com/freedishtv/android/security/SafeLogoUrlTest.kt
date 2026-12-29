package com.freedishtv.android.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeLogoUrlTest {

    @Test
    fun acceptsPublicHttpAndHttpsLogoUrls() {
        val valid = listOf(
            "https://cdn.example.com/logos/dd-national.png",
            "http://static.broadcaster.org/icon.webp?v=2",
            "https://93.184.216.34/assets/logo.jpg",
            "  https://img.example.in:8443/channel.png  ",
        )
        for (url in valid) {
            assertTrue("Expected safe public logo URL: $url", SafeLogoUrl.isSafePublicLogoUrl(url))
        }
    }

    @Test
    fun rejectsUnsafeSchemesLocalhostPrivateNetworksMetadataAndMalformedInputs() {
        val rejected = listOf(
            null,
            "",
            "   ",
            "data:image/png;base64,iVBORw0KGgo=",
            "javascript:alert(1)",
            "file:///sdcard/Download/logo.png",
            "content://media/external/images/1",
            "http://localhost/logo.png",
            "https://LOCALHOST./logo.png",
            "http://printer.local/logo.png",
            "http://internal.internal/logo.png",
            "http://127.0.0.1/logo.png",
            "http://[::1]/logo.png",
            "http://[::ffff:127.0.0.1]/logo.png",
            "http://10.0.0.5/logo.png",
            "http://172.16.10.2/logo.png",
            "http://192.168.1.50/logo.png",
            "http://169.254.169.254/latest/meta-data/",
            "https://user:pass@cdn.example.com/logo.png",
            "https://cdn.example.com/logo with space.png",
        )
        for (url in rejected) {
            assertFalse("Expected rejected logo URL: $url", SafeLogoUrl.isSafePublicLogoUrl(url))
        }
    }

    @Test
    fun validatesMinimumLogoDimensionsOf16x16() {
        assertTrue(SafeLogoUrl.isValidLogoDimensions(16, 16))
        assertTrue(SafeLogoUrl.isValidLogoDimensions(128, 64))
        assertTrue(SafeLogoUrl.isValidLogoDimensions(16, 100))

        assertFalse(SafeLogoUrl.isValidLogoDimensions(15, 16))
        assertFalse(SafeLogoUrl.isValidLogoDimensions(16, 15))
        assertFalse(SafeLogoUrl.isValidLogoDimensions(1, 1))
        assertFalse(SafeLogoUrl.isValidLogoDimensions(0, 0))
        assertFalse(SafeLogoUrl.isValidLogoDimensions(-1, 32))
    }
}
