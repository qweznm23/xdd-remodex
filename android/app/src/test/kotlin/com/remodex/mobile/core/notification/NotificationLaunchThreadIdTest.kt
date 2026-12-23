package com.remodex.mobile.core.notification

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationLaunchThreadIdTest {
    @Test
    fun `isValidLaunchThreadId accepts both Codex and Antigravity colon-separated thread ids`() {
        assertTrue(RemodexLocalNotificationPresenter.isValidLaunchThreadId("thread_abc-123"))
        assertTrue(RemodexLocalNotificationPresenter.isValidLaunchThreadId("antigravity:desktop:2fb49c66-38d3-4f9c-939c-4bd7e898fd69"))
        assertTrue(RemodexLocalNotificationPresenter.isValidLaunchThreadId("antigravity:cli-session-1"))
    }

    @Test
    fun `isValidLaunchThreadId rejects blank or unsafe thread ids`() {
        assertFalse(RemodexLocalNotificationPresenter.isValidLaunchThreadId(""))
        assertFalse(RemodexLocalNotificationPresenter.isValidLaunchThreadId("   "))
        assertFalse(RemodexLocalNotificationPresenter.isValidLaunchThreadId("../escape"))
        assertFalse(RemodexLocalNotificationPresenter.isValidLaunchThreadId("has spaces"))
        assertFalse(RemodexLocalNotificationPresenter.isValidLaunchThreadId("a".repeat(161)))
    }
}
