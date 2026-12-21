package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.CodexThreadSyncState
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.ui.sidebar.SidebarThreadGroupKind
import com.remodex.mobile.ui.sidebar.SidebarThreadGrouping
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class ConversationLinksTest {
    private val id = "01a273b7-abcd-4567-8123-0123456789ab"
    private val source = "antigravity:desktop:source"
    private val target = "antigravity:desktop:$id"
    private val active = MutableStateFlow<String?>(source)
    private val device = MutableStateFlow<String?>("phone-host")
    private val ready = MutableStateFlow(true)
    private val threads = MutableStateFlow(emptyList<CodexThread>())
    private var refresh: () -> Unit = { fail("unexpected refresh") }
    private val repo = Proxy.newProxyInstance(CodexRepository::class.java.classLoader, arrayOf(CodexRepository::class.java)) { _, method, args ->
        when (method.name) {
            "getActiveThreadId" -> active
            "getCurrentTrustedMacDeviceId" -> device
            "isSessionReady", "getIsSessionReady" -> ready
            "getThreads" -> threads
            "refreshThreads" -> refresh()
            "setActiveThreadId" -> { active.value = args[0] as String; Unit }
            else -> fail("unexpected call ${method.name}")
        }
    } as CodexRepository

    @Test fun linksAreBoundToNativeSourceAndDoNotDispatchArbitraryUris() {
        assertEquals(target, linkedThreadId("conversation://$id", source))
        assertEquals("antigravity:$id", linkedThreadId("conversation://$id", "antigravity:cli-id"))
        assertEquals(id, linkedThreadId("codex://threads/$id", source))
        for (url in listOf("conversation://wrong", "conversation://$id?host=other", "conversation://$id/file",
            "codex://threads/new", "https://example.org", "conversation://host@$id")) assertNull(linkedThreadId(url, source))
    }
    @Test fun missingConversationIsRefreshedAndOpensInChatsWithoutACwd() = runTest {
        val thread = assertNotNull(CodexThread.fromJsonObject(Json.parseToJsonElement(
            """{"id":"$target","title":"VIWI","projectless":true,"runtimeProvider":"antigravity"}"""
        ).jsonObject))
        assertNull(thread.cwd)
        assertEquals(SidebarThreadGroupKind.Chats, SidebarThreadGrouping.makeGroups(listOf(thread)).single().kind)
        refresh = { threads.value = listOf(thread) }
        assertEquals(LinkResult.Opened, openLinkedThread(repo, source, device.value, target))
        assertEquals(target, active.value)
        refresh = { fail("already available") }
        active.value = source
        assertEquals(LinkResult.Opened, openLinkedThread(repo, source, device.value, target))
    }
    @Test fun changingHostOrConversationDuringLookupCancelsNavigation() = runTest {
        refresh = { threads.value = listOf(CodexThread(target)); device.value = "other" }
        assertEquals(LinkResult.Stale, openLinkedThread(repo, source, device.value, target))
        assertEquals(source, active.value)
        threads.value = emptyList()
        refresh = { threads.value = listOf(CodexThread(target)); active.value = "changed" }
        assertEquals(LinkResult.Stale, openLinkedThread(repo, source, device.value, target))
        assertEquals("changed", active.value)
    }
    @Test fun noFallbackForDisconnectedMissingOrArchivedThreads() = runTest {
        ready.value = false
        assertEquals(LinkResult.Disconnected, openLinkedThread(repo, source, device.value, target))
        ready.value = true
        refresh = { threads.value = listOf(CodexThread(id), CodexThread(target, syncState = CodexThreadSyncState.archivedLocal)) }
        assertEquals(LinkResult.Missing, openLinkedThread(repo, source, device.value, target))
        assertEquals(source, active.value)
    }
}
