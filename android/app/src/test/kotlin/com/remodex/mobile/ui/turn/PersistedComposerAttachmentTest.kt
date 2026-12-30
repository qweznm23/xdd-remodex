package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.model.CodexFileAttachment
import com.remodex.mobile.core.model.CodexImageAttachment
import com.remodex.mobile.core.model.decodePersistedComposerAttachments
import com.remodex.mobile.core.model.encodePersistedComposerAttachments
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistedComposerAttachmentTest {
    @Test
    fun `ready image and file attachments round-trip in exact order while transient slots are ignored`() {
        val firstSharedImage = CodexImageAttachment(
            id = "img-1",
            thumbnailBase64JPEG = "",
            sourceURL = "/root/.codex/remodex_uploads/11111111-1111-1111-1111-111111111111/photo1.jpg",
            mimeType = "image/jpeg",
            remotePath = "/root/.codex/remodex_uploads/11111111-1111-1111-1111-111111111111/photo1.jpg",
        )
        val secondSharedFile = CodexFileAttachment(
            id = "file-2",
            fileName = "report.pdf",
            mimeType = "application/pdf",
            sizeBytes = 20480,
            textContent = null,
            sourceUri = "content://media/external/file/99",
            remotePath = "/root/.codex/remodex_uploads/22222222-2222-2222-2222-222222222222/report.pdf",
        )

        val liveSlots = listOf(
            TurnComposerAttachment(id = "slot-a", state = TurnComposerAttachmentState.ReadyImage(firstSharedImage)),
            TurnComposerAttachment(id = "slot-uploading", state = TurnComposerAttachmentState.Uploading(bytes = 512, total = 1024)),
            TurnComposerAttachment(id = "slot-b", state = TurnComposerAttachmentState.ReadyFile(secondSharedFile)),
            TurnComposerAttachment(id = "slot-failed", state = TurnComposerAttachmentState.Failed("timeout", canRetry = true)),
        )

        val snapshot = liveSlots.toPersistedComposerAttachments()
        assertEquals(2, snapshot.size)
        assertEquals("slot-a", snapshot[0].id)
        assertEquals("slot-b", snapshot[1].id)

        val encoded = encodePersistedComposerAttachments(snapshot)
        val restored = decodePersistedComposerAttachments(encoded).toTurnComposerAttachments()
        assertEquals(2, restored.size)
        assertEquals("slot-a", restored[0].id)
        assertEquals(TurnComposerAttachmentState.ReadyImage(firstSharedImage), restored[0].state)
        assertEquals("slot-b", restored[1].id)
        assertEquals(TurnComposerAttachmentState.ReadyFile(secondSharedFile), restored[1].state)

        // Appending a newly shared attachment preserves previously restored attachments.
        val afterSecondShare = restored.withLoadingAttachment("slot-c")
        assertEquals(listOf("slot-a", "slot-b", "slot-c"), afterSecondShare.map { it.id })
    }

    @Test
    fun `malformed or empty attachment json safely degrades to empty list`() {
        assertTrue(decodePersistedComposerAttachments(null).isEmpty())
        assertTrue(decodePersistedComposerAttachments("   ").isEmpty())
        assertTrue(decodePersistedComposerAttachments("{corrupted-json").isEmpty())
        assertEquals("", encodePersistedComposerAttachments(emptyList()))
    }

    @Test
    fun `MainActivity uses singleTask launchMode so cross-app shares route back to primary instance`() {
        val candidates = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
            File("android/app/src/main/AndroidManifest.xml"),
        )
        val manifestFile = candidates.firstOrNull { it.isFile }
            ?: error("AndroidManifest.xml not found from working dir ${File(".").absolutePath}")
        val xml = manifestFile.readText()
        val mainActivityBlock = Regex("""<activity[^>]*android:name="\.MainActivity"[^>]*>""")
            .find(xml)?.value ?: error("MainActivity declaration missing in AndroidManifest.xml")
        assertTrue(
            "Expected MainActivity to declare android:launchMode=\"singleTask\", actual: $mainActivityBlock",
            mainActivityBlock.contains("""android:launchMode="singleTask""""),
        )
    }
}
