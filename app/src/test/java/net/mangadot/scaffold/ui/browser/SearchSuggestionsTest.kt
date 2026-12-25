package net.mangadot.scaffold.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchSuggestionsTest {

    @Test
    fun `suggestions are read from the engine's answer`() {
        assertEquals(listOf("weather today", "weather map"), SearchSuggestions.parse("""["weather",["weather today"," weather map ",""],[],{"x":[1]}]"""))
        assertTrue(SearchSuggestions.parse("""["weather",[]]""").isEmpty())
    }

    @Test
    fun `an answer in another form gives none`() {
        listOf("", "<html>", "{}", "[]", """["weather"]""", """["weather","text"]""").forEach {
            assertTrue(it, SearchSuggestions.parse(it).isEmpty())
        }
    }

    @Test
    fun `addresses aren't sent to the engine`() {
        listOf("example.com", "localhost:8080", "me@example.com", "https://a", "intranet/page", "a").forEach {
            assertFalse(it, SearchSuggestions.mayAsk(it))
        }
        listOf("weather", "node.js tutorial", "what is 1/2").forEach { assertTrue(it, SearchSuggestions.mayAsk(it)) }
    }
}
