package net.mangadot.scaffold.ui.shelf

import org.junit.Assert.assertEquals
import org.junit.Test

class CleanAddressTest {

    @Test
    fun `an address pasted after the first scheme keeps its own`() {
        assertEquals("https://m.youtube.com/", cleanAddress("https://https://m.youtube.com/"))
        assertEquals("http://example.com", cleanAddress("https:// http://example.com "))
        assertEquals("https://example.com", cleanAddress("https://HTTPS://https://example.com"))
    }

    @Test
    fun `other addresses stay as they are`() {
        assertEquals("https://example.com/a?b=https://c.com", cleanAddress(" https://example.com/a?b=https://c.com"))
        assertEquals("example.com", cleanAddress("example.com"))
        assertEquals("https://", cleanAddress("https://"))
        assertEquals("https://web.archive.org/web/https://example.com", cleanAddress("https://web.archive.org/web/https://example.com"))
    }
}
