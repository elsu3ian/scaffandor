package net.mangadot.scaffold.ui.browser

import net.mangadot.scaffold.data.db.entity.BrowserHistoryEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale

class PageTextTest {

    private fun at(year: Int, month: Int, day: Int, hour: Int = 12) =
        LocalDateTime.of(year, month, day, hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    @Test
    fun `the address bar names only the site`() {
        assertEquals("example.com", PageText.site("https://www.example.com/a/b?c=d#e"))
        assertEquals("example.com", PageText.site("http://EXAMPLE.com:8080/"))
        assertEquals("m.youtube.com", PageText.site("https://m.youtube.com"))
        assertEquals("[::1]", PageText.site("http://[::1]:3000/x"))
        assertEquals("", PageText.site("about:blank"))
    }

    @Test
    fun `an address can't pass itself off as another site`() {
        assertEquals("evil.com", PageText.site("https://google.com@evil.com/"))
        assertEquals("evil.com", PageText.site("https://google.com:pass@evil.com"))
        assertEquals("evil.com", PageText.site("https://evil.com/https://google.com"))
        assertEquals("evil.com", PageText.site("https://evil.com?@google.com"))
        assertEquals("evil.com", PageText.site("https://evil.com\\@google.com"))
    }

    @Test
    fun `the same page is the same however it's written`() {
        assertTrue(PageText.samePage("http://www.example.com/", "https://example.com"))
        assertFalse(PageText.samePage("https://example.com/a", "https://example.com/b"))
        assertEquals("https://www.example.com/", PageText.home("https://www.example.com/a/b?c"))
    }

    @Test
    fun `suggestions put the likeliest page first`() {
        val pages = listOf(
            KnownPage("https://news.site.com/git", "Something"),
            KnownPage("https://example.com/", "All about git"),
            KnownPage("https://github.com/", "GitHub"),
            KnownPage("https://other.com/", "Nothing here")
        )
        assertEquals(
            listOf("https://github.com/", "https://example.com/", "https://news.site.com/git"),
            PageText.suggest("git", pages, 5).map { it.url }
        )
        assertEquals(1, PageText.suggest("git", pages, 1).size)
    }

    @Test
    fun `every word has to match, in the address or the title`() {
        val pages = listOf(KnownPage("https://example.com/cats", "Funny pictures"), KnownPage("https://example.com/dogs", "Funny pictures"))
        assertEquals(listOf("https://example.com/cats"), PageText.suggest("funny cats", pages, 5).map { it.url })
        assertEquals(2, PageText.suggest("https://www.exam", pages, 5).size)
        assertTrue(PageText.suggest("birds", pages, 5).isEmpty())
    }

    @Test
    fun `a page is suggested once, and nothing typed lists the newest`() {
        val pages = listOf(KnownPage("https://a.com/", "A"), KnownPage("http://www.a.com", "A"), KnownPage("https://b.com/", "B"))
        assertEquals(listOf("https://a.com/", "https://b.com/"), PageText.suggest("", pages, 5).map { it.url })
        assertEquals(1, PageText.suggest("a.com", pages, 5).size)
    }

    @Test
    fun `shortcuts are the sites used most, lately`() {
        val now = at(2026, 12, 25)
        val old = at(2026, 6, 1)
        val visits = listOf(
            BrowserHistoryEntity("https://once.com/x", "", now),
            BrowserHistoryEntity("https://www.often.com/1", "", now),
            BrowserHistoryEntity("https://often.com/2", "", now - 1000),
            BrowserHistoryEntity("https://past.com/1", "", old),
            BrowserHistoryEntity("https://past.com/2", "", old),
            BrowserHistoryEntity("https://past.com/3", "", old),
            BrowserHistoryEntity("https://gone.com/", "", now)
        )
        val sites = PageText.topSites(visits, now, setOf("gone.com"), 8)
        assertEquals(listOf("often.com", "once.com", "past.com"), sites.map { it.title })
        assertEquals("https://www.often.com/", sites.first().url)
        assertEquals(1, PageText.topSites(visits, now, emptySet(), 1).size)
    }

    @Test
    fun `history is headed by day`() {
        val now = at(2026, 12, 25, 1)
        fun day(time: Long) = PageText.day(time, now, ZoneOffset.UTC, Locale.ENGLISH)
        assertEquals("Today", day(at(2026, 12, 25, 0)))
        // A clock that was set wrong for a while
        assertEquals("Today", day(at(2027, 1, 3)))
        assertEquals("Yesterday", day(at(2026, 12, 24, 23)))
        assertEquals("Wednesday, 23 December", day(at(2026, 12, 23)))
        assertEquals("31 December 2025", day(at(2025, 12, 31)))
    }
}
