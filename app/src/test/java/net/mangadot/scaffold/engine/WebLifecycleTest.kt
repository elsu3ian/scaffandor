package net.mangadot.scaffold.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebLifecycleTest {

    @Test
    fun pausesTimersOnlyWhenBackgroundedWithoutMedia() {
        assertTrue(WebLifecycle.shouldPauseTimers(startedCount = 0, hasBackgroundMedia = false))
        assertFalse(WebLifecycle.shouldPauseTimers(startedCount = 1, hasBackgroundMedia = false))
        assertFalse(WebLifecycle.shouldPauseTimers(startedCount = 0, hasBackgroundMedia = true))
        assertFalse(WebLifecycle.shouldPauseTimers(startedCount = 2, hasBackgroundMedia = true))
    }

    @Test
    fun pausedMediaLimitIsBounded() {
        assertEquals(90_000L, MediaPlaybackService.PAUSED_LIMIT_MS)
    }
}
