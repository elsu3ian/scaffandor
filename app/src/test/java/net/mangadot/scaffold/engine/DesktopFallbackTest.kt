package net.mangadot.scaffold.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DesktopFallbackTest {

    @Test
    fun aCheckThatPassesIsNotALoop() {
        assertFalse(DesktopFallback.isLooping("passes.example", 0))
        assertFalse(DesktopFallback.isLooping("passes.example", 5_000))
        // Another visit, long after
        assertFalse(DesktopFallback.isLooping("passes.example", 600_000))
    }

    @Test
    fun aCheckThatKeepsComingBackIs() {
        assertFalse(DesktopFallback.isLooping("loops.example", 0))
        assertFalse(DesktopFallback.isLooping("other.example", 1_000))
        assertFalse(DesktopFallback.isLooping("loops.example", 6_000))
        assertTrue(DesktopFallback.isLooping("loops.example", 12_000))
    }
}
