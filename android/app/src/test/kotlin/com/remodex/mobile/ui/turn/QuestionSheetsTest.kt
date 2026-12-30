package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.model.PendingStructuredInputQuestion
import com.remodex.mobile.core.model.PendingStructuredInputRequest
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.data.ConversationQuestionCodec
import com.remodex.mobile.services.skipAllRpcAnswers
import java.lang.reflect.Proxy
import kotlin.test.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest

class QuestionSheetsTest {
    private val pending = PendingStructuredInputRequest(
        "id", "thread", "turn", listOf(
            PendingStructuredInputQuestion("q0", "", "Choose"),
            PendingStructuredInputQuestion("q1", "", "Describe"),
            PendingStructuredInputQuestion("q2", "", "Password", isSecret = true),
        ),
    )
    private val request = ConversationQuestionCodec.fromPending(pending)

    @Test fun skipAllUsesPerItemResponsesForAgyAndPreservesCodexDecline() {
        val skipped = listOf(ConversationQuestionCodec.SKIPPED_ANSWER)
        assertEquals(mapOf("q0" to skipped, "q1" to skipped, "q2" to skipped),
            skipAllRpcAnswers("antigravity:desktop:test", request))
        assertEquals(emptyMap(), skipAllRpcAnswers("codex-thread", request))
    }

    @Test fun closeKeepsOrdinaryDraftAcrossEntriesButDoesNotLeakBetweenRequestsOrDevices() = runTest {
        val device = MutableStateFlow("host1")
        val repo = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(CodexRepository::class.java)) { _, method, _ ->
            when (method.name) {
                "getCurrentTrustedMacDeviceId" -> device
                "getPendingStructuredInputRequests" -> MutableStateFlow(mapOf(pending.id to pending))
                else -> error("Unexpected call: " + method.name)
            }
        } as CodexRepository
        val sheets = QuestionSheets(repo, this)
        sheets.open("thread", request)
        val first = assertNotNull(sheets.active)
        first.draft.selected["q0"] = "A"
        first.draft.typed["q1"] = "note"
        first.draft.skipped["q0"] = true
        first.draft.typed["q2"] = "secret"
        sheets.close(first)
        assertNull(sheets.active)
        sheets.open("thread")
        val restored = assertNotNull(sheets.active)
        assertEquals(mapOf("q0" to "A"), restored.draft.selected.toMap())
        assertEquals(mapOf("q1" to "note"), restored.draft.typed.toMap())
        assertTrue("q0" in restored.draft.skipped)
        sheets.close(first)
        assertSame(restored, sheets.active)
        sheets.open("thread", request.copy(turnId = "next"))
        assertTrue(assertNotNull(sheets.active).draft.typed.isEmpty())
        sheets.open("other", request)
        assertTrue(assertNotNull(sheets.active).draft.typed.isEmpty())
        device.value = "host2"
        sheets.open("thread", request)
        assertTrue(assertNotNull(sheets.active).draft.typed.isEmpty())
    }
}
