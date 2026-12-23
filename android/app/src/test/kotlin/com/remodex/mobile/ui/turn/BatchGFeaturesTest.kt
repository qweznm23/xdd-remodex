package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.security.shouldLockAfterBackground
import com.remodex.mobile.ui.shell.shouldUseExpandedTwoPaneLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchGFeaturesTest {

    @Test
    fun normalizesAndValidatesLocalhostPreviewUrlsStrictly() {
        assertEquals("http://localhost:3000/", normalizeLocalhostPreviewUrl("3000"))
        assertEquals("http://localhost:5173/dashboard?a=1", normalizeLocalhostPreviewUrl("localhost:5173/dashboard?a=1"))
        assertEquals("http://127.0.0.1:8080/api", normalizeLocalhostPreviewUrl("http://127.0.0.1:8080/api"))
        assertTrue(isLocalhostPreviewUrl("http://localhost:3000"))
        assertTrue(isLocalhostPreviewUrl("http://127.0.0.1:8080/test"))

        assertNull(normalizeLocalhostPreviewUrl("https://localhost:3000"))
        assertNull(normalizeLocalhostPreviewUrl("http://example.com:3000"))
        assertNull(normalizeLocalhostPreviewUrl("http://192.168.1.10:3000"))
        assertNull(normalizeLocalhostPreviewUrl("http://user:pass@localhost:3000"))
        assertNull(normalizeLocalhostPreviewUrl("99999"))
        assertFalse(isLocalhostPreviewUrl("https://google.com"))
    }

    @Test
    fun switchesToExpandedTwoPaneLayoutAt840DpBreakpoint() {
        assertFalse(shouldUseExpandedTwoPaneLayout(360))
        assertFalse(shouldUseExpandedTwoPaneLayout(600))
        assertFalse(shouldUseExpandedTwoPaneLayout(839))
        assertTrue(shouldUseExpandedTwoPaneLayout(840))
        assertTrue(shouldUseExpandedTwoPaneLayout(1024))
    }

    @Test
    fun enforcesBiometricGracePeriodAfterBackgrounding() {
        assertFalse(shouldLockAfterBackground(enabled = false, backgroundedAtMs = 0L, nowMs = 60_000L))
        assertFalse(shouldLockAfterBackground(enabled = true, backgroundedAtMs = null, nowMs = 60_000L))
        assertFalse(shouldLockAfterBackground(enabled = true, backgroundedAtMs = 10_000L, nowMs = 39_999L))
        assertTrue(shouldLockAfterBackground(enabled = true, backgroundedAtMs = 10_000L, nowMs = 40_000L))
        assertTrue(shouldLockAfterBackground(enabled = true, backgroundedAtMs = 10_000L, nowMs = 120_000L))
    }
}
