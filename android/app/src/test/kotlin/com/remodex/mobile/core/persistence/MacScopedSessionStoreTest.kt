package com.remodex.mobile.core.persistence

import android.content.SharedPreferences
import com.remodex.mobile.core.model.CodexCollaborationModeKind
import com.remodex.mobile.core.model.CodexFileAttachment
import com.remodex.mobile.core.model.CodexImageAttachment
import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.CodexThreadSyncState
import com.remodex.mobile.core.model.PersistedComposerAttachment
import java.lang.reflect.Proxy
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MacScopedSessionStoreTest {
    @Test
    fun formatScopedKey_prefixesMacDeviceId() {
        assertEquals(
            "mac.mac-a.codex.ui.lastActiveThreadId",
            MacScopedSessionStore.formatScopedKey("codex.ui.lastActiveThreadId", "mac-a"),
        )
        assertEquals(
            "mac.mac-a.codex.composer.draftsByThread",
            MacScopedSessionStore.formatScopedKey(MacScopedSessionStore.KEY_COMPOSER_DRAFTS, "mac-a"),
        )
        assertEquals(
            "codex.ui.lastActiveThreadId",
            MacScopedSessionStore.formatScopedKey("codex.ui.lastActiveThreadId", null),
        )
        assertEquals(
            "codex.ui.lastActiveThreadId",
            MacScopedSessionStore.formatScopedKey("codex.ui.lastActiveThreadId", "  "),
        )
    }

    @Test
    fun cachedThreadSnapshot_roundTripsMetadataAndEscapedText() {
        val original =
            CodexThread(
                id = "thread-1",
                title = "Title\twith tab",
                name = "Name\nwith newline",
                preview = "Preview with symbols %20",
                createdAt = Instant.parse("2026-05-01T10:00:00Z"),
                updatedAt = Instant.parse("2026-05-02T10:00:00Z"),
                cwd = "C:\\Users\\andre\\Project",
                syncState = CodexThreadSyncState.archivedLocal,
                forkedFromThreadId = "thread-0",
                parentThreadId = "parent-1",
                agentId = "agent-1",
                agentNickname = "Agent",
                agentRole = "reviewer",
                model = "gpt-5",
                modelProvider = "openai",
                collaborationMode = CodexCollaborationModeKind.plan,
            )

        val encoded = MacScopedSessionStore.encodeCachedThreadSnapshot(listOf(original))
        val decoded = MacScopedSessionStore.decodeCachedThreadSnapshot(encoded)

        assertEquals(listOf(original), decoded)
    }

    @Test
    fun composerDraftAttachments_persistAppendIsolateByDeviceAndClearTogetherWithText() {
        val store = MacScopedSessionStore(sessionPersistence = null, prefs = inMemoryPrefs())
        val first = PersistedComposerAttachment(
            id = "slot-1",
            image = CodexImageAttachment(
                id = "img-1",
                thumbnailBase64JPEG = "",
                sourceURL = "/root/.codex/remodex_uploads/11111111-1111-1111-1111-111111111111/a.png",
                mimeType = "image/png",
                remotePath = "/root/.codex/remodex_uploads/11111111-1111-1111-1111-111111111111/a.png",
            ),
        )
        val second = PersistedComposerAttachment(
            id = "slot-2",
            file = CodexFileAttachment(
                id = "file-2",
                fileName = "log.txt",
                mimeType = "text/plain",
                sizeBytes = 512,
                textContent = null,
                remotePath = "/root/.codex/remodex_uploads/22222222-2222-2222-2222-222222222222/log.txt",
            ),
        )

        // First share imported into thread-A on mac-1
        store.saveComposerDraft("mac-1", "thread-A", "first caption")
        store.saveComposerDraftAttachments("mac-1", "thread-A", listOf(first))
        assertEquals(listOf(first), store.loadComposerDraftAttachments("mac-1", "thread-A"))
        assertTrue(store.loadComposerDraftAttachments("mac-1", "thread-B").isEmpty())
        assertTrue(store.loadComposerDraftAttachments("mac-2", "thread-A").isEmpty())

        // Second share appended to restored attachments in thread-A on mac-1
        val appended = store.loadComposerDraftAttachments("mac-1", "thread-A") + second
        store.saveComposerDraftAttachments("mac-1", "thread-A", appended)
        assertEquals(listOf(first, second), store.loadComposerDraftAttachments("mac-1", "thread-A"))

        // Other thread on same host keeps its own attachments untouched
        store.saveComposerDraftAttachments("mac-1", "thread-B", listOf(second))

        // Clearing thread-A draft clears both text and attachments without touching thread-B
        store.clearComposerDraft("mac-1", "thread-A")
        assertTrue(store.loadComposerDrafts("mac-1")["thread-A"].isNullOrEmpty())
        assertTrue(store.loadComposerDraftAttachments("mac-1", "thread-A").isEmpty())
        assertEquals(listOf(second), store.loadComposerDraftAttachments("mac-1", "thread-B"))

        // Unpairing/clearing device wipes remaining attachment drafts
        store.clearDevice("mac-1")
        assertTrue(store.loadComposerDraftAttachments("mac-1", "thread-B").isEmpty())
    }

    @Suppress("UNCHECKED_CAST")
    private fun inMemoryPrefs(): SharedPreferences {
        val data = mutableMapOf<String, Any?>()
        val editor = Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "putString" -> { data[args[0] as String] = args[1] as String?; proxy }
                "putStringSet" -> { data[args[0] as String] = (args[1] as? Set<String>)?.toSet(); proxy }
                "putBoolean" -> { data[args[0] as String] = args[1] as Boolean; proxy }
                "remove" -> { data.remove(args[0] as String); proxy }
                "clear" -> { data.clear(); proxy }
                "apply" -> Unit
                "commit" -> true
                else -> proxy
            }
        } as SharedPreferences.Editor

        return Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getString" -> (data[args[0] as String] as? String) ?: args[1]
                "getStringSet" -> (data[args[0] as String] as? Set<String>) ?: args[1]
                "getBoolean" -> (data[args[0] as String] as? Boolean) ?: args[1]
                "edit" -> editor
                else -> null
            }
        } as SharedPreferences
    }
}
