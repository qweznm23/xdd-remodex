package com.remodex.mobile.ui.settings

import org.junit.Assert.*
import org.junit.Test

class AuthShareBufferTest {
    @Test fun selectionIsReadOnlyByKeyAndExpiresEvenIfCleanupIsDelayed() {
        var now = 100L
        val shares = AuthShareBuffer { now }
        val source = "sample".toByteArray()
        shares.replace("first", source)
        source.fill(0)
        val out = ByteArray(3)
        assertNull(shares.read("unknown", 0, 3, out))
        assertEquals(3, shares.read("first", 1, 3, out))
        assertArrayEquals("amp".toByteArray(), out)
        assertEquals(0, shares.read("first", 6, 3, out))
        assertEquals(1, shares.read("first", 5, 3, out))
        now += AuthShareBuffer.LIFETIME_MS
        assertNull(shares.read("first", 0, 3, out))
        assertNull(shares.size("first"))
    }

    @Test fun newShareInvalidatesOldUriAndIgnoresLateCleanup() {
        val shares = AuthShareBuffer { 0 }
        shares.replace("a", byteArrayOf(1))
        shares.replace("b", byteArrayOf(2))
        shares.clear("a")
        val out = ByteArray(1)
        assertNull(shares.read("a", 0, 1, out))
        assertEquals(1, shares.read("b", 0, 1, out))
        assertArrayEquals(byteArrayOf(2), out)
        shares.clear("b")
        assertNull(shares.size("b"))
    }
}
