package net.mangadot.scaffold.ui.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {

    @Test
    fun versionCodeOrdering() {
        assertEquals(100030, Updates.versionCodeOf("1.0.3-beta"))
        assertEquals(101000, Updates.versionCodeOf("1.1.0-beta"))
        assertEquals(101009, Updates.versionCodeOf("1.1.0"))
        assertEquals(102000, Updates.versionCodeOf("1.2.0-beta"))
        assertEquals(102009, Updates.versionCodeOf("1.2.0"))
        assertEquals(102019, Updates.versionCodeOf("1.2.1"))
        assertNull(Updates.versionCodeOf("1.2"))
        assertNull(Updates.versionCodeOf("1.100.0"))
    }

    @Test
    fun trustedApkUrlValidation() {
        val direct = Updates.releaseApkUrl("elsu3ian/scaffandor", "1.2.1")
        assertEquals(
            "https://github.com/elsu3ian/scaffandor/releases/download/v1.2.1/Scaffandor-app-release.apk",
            direct
        )
        assertTrue(Updates.isTrustedApkUrl(direct))
        assertFalse(Updates.isTrustedApkUrl("https://github.com/elsu3ian/scaffandor/releases"))
        assertFalse(Updates.isTrustedApkUrl("http://github.com/elsu3ian/scaffandor/releases/download/v1.2.0-beta/app.apk"))
        assertFalse(Updates.isTrustedApkUrl("https://evil.example/Scaffandor.apk"))
    }
}
