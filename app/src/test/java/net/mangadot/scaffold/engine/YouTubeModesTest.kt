package net.mangadot.scaffold.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YouTubeModesTest {

    @Test
    fun onlyTheRightNumberOfTapsFindsASwitch() {
        assertEquals(YouTubeModes.Mode.SOUND, YouTubeModes.foundBy(5))
        assertEquals(YouTubeModes.Mode.MUSIC, YouTubeModes.foundBy(9))
        listOf(0, 1, 4, 6, 7, 8, 10).forEach { assertNull(YouTubeModes.foundBy(it)) }
    }

    @Test
    fun youTubePagesOpenOnYouTubeMusic() {
        assertEquals("https://music.youtube.com/", YouTubeModes.toMusic("https://m.youtube.com"))
        assertEquals("https://music.youtube.com/", YouTubeModes.toMusic("https://www.youtube.com/?app=m"))
        assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RD1", YouTubeModes.toMusic("https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=RD1"))
        assertEquals("https://music.youtube.com/playlist?list=PL1", YouTubeModes.toMusic("https://m.youtube.com/playlist?list=PL1"))
    }

    @Test
    fun otherPagesStayAsTheyAre() {
        listOf(
            "https://music.youtube.com/library",
            "https://www.youtube.com/signin?next=%2F",
            "https://accounts.google.com/",
            "https://notyoutube.com/watch?v=dQw4w9WgXcQ",
            "https://youtube.com:x@example.com/watch?v=dQw4w9WgXcQ",
            "not a link"
        ).forEach { assertEquals(it, YouTubeModes.toMusic(it)) }
    }
}
