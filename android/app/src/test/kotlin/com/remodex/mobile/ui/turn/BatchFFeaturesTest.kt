package com.remodex.mobile.ui.turn

import com.remodex.mobile.AppContainer
import com.remodex.mobile.ui.theme.RemodexSheetHeightTier
import com.remodex.mobile.ui.theme.estimateFilePreviewSheetTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchFFeaturesTest {

    @Test
    fun detectsPdfFilesAndAssignsLargeTierOnlyForPreview() {
        assertTrue(isPdfFile("spec.pdf", null))
        assertTrue(isPdfFile("REPORT.PDF", "application/octet-stream"))
        assertTrue(isPdfFile("download", "application/pdf"))
        assertFalse(isPdfFile("readme.md", "text/markdown"))

        assertEquals(
            RemodexSheetHeightTier.Large,
            estimateFilePreviewSheetTier(
                text = null,
                isMarkdown = false,
                byteLength = 500_000L,
                previewKind = "none",
                downloadOnly = false,
                isPdf = true,
            ),
        )
        assertNull(
            estimateFilePreviewSheetTier(
                text = null,
                isMarkdown = false,
                byteLength = 500_000L,
                previewKind = "none",
                downloadOnly = true,
                isPdf = true,
            ),
        )
    }

    @Test
    fun externalImagePrivacyGatesPublicHttpHostsButAllowsLocalAndPrivatePaths() {
        assertEquals("example.com", extractExternalImageHost("https://example.com/a.png"))
        assertEquals("raw.githubusercontent.com", extractExternalImageHost("http://raw.githubusercontent.com/x/y.jpg"))
        assertNull(extractExternalImageHost("/data/projects/screenshot.png"))
        assertNull(extractExternalImageHost("data:image/png;base64,abc"))
        assertNull(extractExternalImageHost("http://localhost:8080/img.png"))
        assertNull(extractExternalImageHost("http://127.0.0.1:3000/img.png"))
        assertNull(extractExternalImageHost("http://192.168.1.20:8000/a.png"))
        assertNull(extractExternalImageHost("http://10.0.0.5/a.png"))
        assertNull(extractExternalImageHost("http://172.16.0.1/a.png"))
        assertEquals("172.32.0.1", extractExternalImageHost("http://172.32.0.1/a.png"))

        ExternalImageConsentStore.resetForTesting()
        assertFalse(ExternalImageConsentStore.isAllowed("https://cdn.example.com/1.png", "cdn.example.com"))
        ExternalImageConsentStore.allowUrl("https://cdn.example.com/1.png")
        assertTrue(ExternalImageConsentStore.isAllowed("https://cdn.example.com/1.png", "cdn.example.com"))
        assertFalse(ExternalImageConsentStore.isAllowed("https://cdn.example.com/2.png", "cdn.example.com"))
        ExternalImageConsentStore.allowHost("cdn.example.com")
        assertTrue(ExternalImageConsentStore.isAllowed("https://cdn.example.com/2.png", "cdn.example.com"))
        ExternalImageConsentStore.resetForTesting()
    }

    @Test
    fun voiceChatTileSignalTriggersNewChatAndOneShotVoiceInput() {
        val beforeVersion = AppContainer.pendingVoiceInputVersion.value
        AppContainer.requestStartVoiceChat()
        assertTrue(AppContainer.pendingVoiceInputVersion.value > beforeVersion)
        assertTrue(AppContainer.consumePendingStartNewChat())
        assertFalse(AppContainer.consumePendingStartNewChat())
        assertTrue(AppContainer.consumePendingVoiceInput())
        assertFalse(AppContainer.consumePendingVoiceInput())
    }
}
