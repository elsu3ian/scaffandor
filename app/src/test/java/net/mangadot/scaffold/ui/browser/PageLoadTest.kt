package net.mangadot.scaffold.ui.browser

import android.webkit.WebViewClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageLoadTest {

    private val url = "https://example.com/"

    private fun error(code: Int, description: String, online: Boolean = true) = PageError.of(url, code, description, online)

    @Test
    fun `an error says what went wrong`() {
        assertEquals(PageError.Kind.NOT_FOUND, error(WebViewClient.ERROR_HOST_LOOKUP, "net::ERR_NAME_NOT_RESOLVED").kind)
        assertEquals(PageError.Kind.OFFLINE, error(WebViewClient.ERROR_HOST_LOOKUP, "net::ERR_INTERNET_DISCONNECTED").kind)
        assertEquals(PageError.Kind.OFFLINE, error(WebViewClient.ERROR_HOST_LOOKUP, "net::ERR_NAME_NOT_RESOLVED", online = false).kind)
        assertEquals(PageError.Kind.TOO_SLOW, error(WebViewClient.ERROR_TIMEOUT, "net::ERR_TIMED_OUT").kind)
        assertEquals(PageError.Kind.REFUSED, error(WebViewClient.ERROR_CONNECT, "net::ERR_CONNECTION_REFUSED").kind)
        assertEquals(PageError.Kind.UNSAFE, error(WebViewClient.ERROR_UNKNOWN, "net::ERR_CERT_DATE_INVALID").kind)
        assertEquals(PageError.Kind.OTHER, error(WebViewClient.ERROR_UNKNOWN, "net::ERR_EMPTY_RESPONSE").kind)
        assertEquals("ERR_TIMED_OUT", error(WebViewClient.ERROR_TIMEOUT, "net::ERR_TIMED_OUT").code)
    }

    @Test
    fun `WebView's own error page arriving doesn't clear the error`() {
        val load = PageLoad()
        load.setOff(url)
        load.fail(error(WebViewClient.ERROR_CONNECT, ""))
        load.started(url)
        assertFalse(load.arrived())
        load.finished()
        assertFalse(load.arrived())
        assertNotNull(load.error)
        assertFalse(load.loading)
    }

    @Test
    fun `trying again keeps the error up until the page is there`() {
        val load = PageLoad()
        load.setOff(url)
        load.fail(error(WebViewClient.ERROR_CONNECT, ""))
        load.setOff(url)
        assertTrue(load.loading)
        load.started(url)
        assertNotNull(load.error)
        assertTrue(load.arrived())
        assertNull(load.error)
    }

    @Test
    fun `failing twice shows the newer error`() {
        val load = PageLoad()
        load.setOff(url)
        load.fail(error(WebViewClient.ERROR_CONNECT, ""))
        load.setOff(url)
        load.fail(error(WebViewClient.ERROR_TIMEOUT, ""))
        assertFalse(load.arrived())
        assertEquals(PageError.Kind.TOO_SLOW, load.error?.kind)
    }
}
