package net.mangadot.scaffold.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDomainsTest {

    @Test
    fun parsesAndNormalizesDomainPatterns() {
        val parsed = AppDomains.parseRules("https://Login.Example.com/oauth\n*.cdn.example.net, www.api.test.org\ninvalid")
        assertEquals(listOf("login.example.com", "*.cdn.example.net", "api.test.org"), parsed)
    }

    @Test
    fun matchesExactAndWildcardSubdomains() {
        assertTrue(AppDomains.matchesHost("login.example.com", "login.example.com"))
        assertTrue(AppDomains.matchesHost("sub.login.example.com", "login.example.com"))
        assertTrue(AppDomains.matchesHost("img.cdn.example.net", "*.cdn.example.net"))
        assertTrue(AppDomains.matchesHost("cdn.example.net", "*.cdn.example.net"))
        assertFalse(AppDomains.matchesHost("evil-example.com", "example.com"))
        assertFalse(AppDomains.matchesHost("other.org", "*.cdn.example.net"))
    }
}
