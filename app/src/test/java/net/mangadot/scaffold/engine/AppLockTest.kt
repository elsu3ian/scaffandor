package net.mangadot.scaffold.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {

    @Test
    fun coldStartAlwaysRequiresUnlock() {
        assertTrue(AppLock.isExpired(unlocked = false, backgroundedAt = 0L, nowElapsed = 10_000L, timeoutMs = 60_000L))
    }

    @Test
    fun activeForegroundSessionStaysUnlocked() {
        assertFalse(AppLock.isExpired(unlocked = true, backgroundedAt = 0L, nowElapsed = 500_000L, timeoutMs = 0L))
    }

    @Test
    fun immediateTimeoutRelocksAfterBackground() {
        assertTrue(AppLock.isExpired(unlocked = true, backgroundedAt = 10_000L, nowElapsed = 10_001L, timeoutMs = 0L))
    }

    @Test
    fun gracePeriodHonorsElapsedMonotonicTime() {
        assertFalse(AppLock.isExpired(unlocked = true, backgroundedAt = 10_000L, nowElapsed = 69_999L, timeoutMs = 60_000L))
        assertTrue(AppLock.isExpired(unlocked = true, backgroundedAt = 10_000L, nowElapsed = 70_000L, timeoutMs = 60_000L))
    }
}
