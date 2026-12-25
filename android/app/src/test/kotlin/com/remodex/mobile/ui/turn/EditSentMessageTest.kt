package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.model.*
import kotlin.test.*

class EditSentMessageTest {
    private fun row(id: String, state: CodexMessageDeliveryState = CodexMessageDeliveryState.confirmed) = CodexMessage(
        id = id, threadId = "thread", turnId = "turn-$id", itemId = "item-$id", role = CodexMessageRole.user,
        text = id, createdAt = java.time.Instant.EPOCH, deliveryState = state)
    @Test fun editTargetsLatestConfirmedNativeMessageAndNeverFallsBackToAnOlderOne() {
        val first = row("first"); val last = row("last")
        assertEquals(last, latestEditableMessage(listOf(first,last)))
        assertNull(latestEditableMessage(listOf(first,last.copy(deliveryState=CodexMessageDeliveryState.pending))))
        assertNull(latestEditableMessage(listOf(first,last.copy(turnId="ipc-turn-abc"))))
        assertEquals(last.copy(itemId=null), latestEditableMessage(listOf(first,last.copy(itemId=null))))
        assertNull(latestEditableMessage(listOf(first,last.copy(turnId=null))))
        assertNull(latestEditableMessage(listOf(first,last.copy(deliveryState=CodexMessageDeliveryState.failed))))
    }
    @Test fun acceptedLocalBubbleCanEnterComposerBeforeHistorySuppliesItemIdentity() = kotlinx.coroutines.test.runTest {
        val store = com.remodex.mobile.data.MessageTimelineStore()
        val image = CodexImageAttachment(id="photo",thumbnailBase64JPEG="",sourceURL="/tmp/photo.png")
        val id = store.appendPendingUserMessage("thread", "original", listOf(image))
        store.markUserMessageOutcome("thread", id, CodexMessageDeliveryState.confirmed, "native-turn")
        val target = assertNotNull(latestEditableMessage(store.messagesByThread.value.getValue("thread")))
        assertNull(target.itemId)
        assertEquals(listOf(image), target.attachments)
        val draft = SentMessageEditDraft(target.threadId, assertNotNull(target.turnId), target.itemId)
        assertFalse(draft.params().objectValue!!.containsKey("itemId"))
        val prepared = draft.prepared(mapOf(
            "threadId" to JSONValue.Str("thread"), "turnId" to JSONValue.Str("native-turn"),
            "itemId" to JSONValue.Str("native-user-item"), "fingerprint" to JSONValue.Str("a".repeat(64)),
            "texts" to JSONValue.Arr(listOf(JSONValue.Str("original"))), "attachmentCount" to JSONValue.NumLong(1)))
        assertEquals("native-user-item", prepared.itemId)
        assertEquals("original", prepared.composerText(0))
        assertEquals(1, prepared.attachmentCount)
        assertTrue(prepared.composerModel(true,false,false).derived.canSend)
    }
    @Test fun submittedSnapshotAndRequestIdentitySurviveComposerExitAndRestore() {
        val draft = SentMessageEditDraft("thread","turn","item",fingerprint="a".repeat(64),texts=listOf("中文修改","another block"),submitted=true)
        val restored = SentMessageEditDraft.decode(draft.encoded())
        assertEquals(draft, restored)
        assertEquals(draft.requestId, restored.params().objectValue?.get("requestId")?.stringValue)
        assertEquals(listOf("中文修改","another block"), restored.params().objectValue?.get("texts")?.arrayValue?.map { it.stringValue })
    }
    @Test fun preparationRejectsWrongThreadAndPreservesEachNativeTextBlock() {
        val draft = SentMessageEditDraft("thread","turn","item")
        val data = mapOf("threadId" to JSONValue.Str("thread"),"turnId" to JSONValue.Str("turn"),"fingerprint" to JSONValue.Str("a".repeat(64)),
            "texts" to JSONValue.Arr(listOf(JSONValue.Str("one"),JSONValue.Str("two"))),"attachmentCount" to JSONValue.NumLong(2))
        val prepared=draft.prepared(data)
        assertEquals(listOf("one","two"),prepared.texts);assertEquals(2,prepared.attachmentCount)
        assertFailsWith<IllegalArgumentException>{draft.prepared(data+("threadId" to JSONValue.Str("different")))}
    }
    @Test fun composerEditsOneNativeTextBlockAndFreezesSubmittedText() {
        val draft = SentMessageEditDraft("thread", "turn", "item", texts = listOf("one", "two"), fingerprint = "a".repeat(64))
        val edited = draft.withComposerText(1, "two changed")
        assertEquals(listOf("one", "two changed"), edited.texts)
        assertEquals("one", edited.composerText(0))
        assertEquals(edited.copy(submitted=true), edited.copy(submitted=true).withComposerText(1,"must not change"))
        assertEquals(draft, draft.withComposerText(99, "invalid index"))
        assertEquals(true, draft.params().objectValue?.get("requireStopped")?.boolValue)
    }
    @Test fun editorRequiresStopAndOnlineStateButAllowsReceiptCheckWhileReplacementRuns() {
        val draft = SentMessageEditDraft("thread", "turn", "item", texts = listOf("edit"), fingerprint = "a".repeat(64))
        assertFalse(draft.composerModel(ready=true,busy=false,running=true).derived.canSend)
        assertTrue(TurnComposerToolbarActionsBuilder.build(draft.composerModel(true,false,true)).stopButtonVisible)
        assertTrue(draft.composerModel(true,false,false).derived.canSend)
        assertFalse(draft.composerModel(false,false,false).derived.canSend)
        assertFalse(draft.composerModel(true,true,false).derived.canSend)
        assertTrue(draft.copy(submitted=true).composerModel(true,false,true).derived.canSend)
        assertFalse(TurnComposerToolbarActionsBuilder.build(draft.copy(submitted=true).composerModel(true,false,true)).stopButtonVisible)
    }

    @Test fun supersededSentEditDetectsNewerConfirmedTurnsWithoutClearingActiveOrAcceptedEdits() {
        val t1 = row("1")
        val t2 = row("2")
        val draftOn1 = SentMessageEditDraft("thread", "turn-1", "item-1", submitted = true)
        assertFalse(isSentEditSuperseded(draftOn1, emptyList()))
        assertFalse(isSentEditSuperseded(draftOn1, listOf(t1)))
        assertTrue(isSentEditSuperseded(draftOn1, listOf(t1, t2)))
        assertFalse(isSentEditSuperseded(draftOn1.copy(accepted = true), listOf(t1, t2)))
        assertFalse(isSentEditSuperseded(SentMessageEditDraft("thread", "turn-2", "item-2", submitted = true), listOf(t1, t2)))
        // Target turn already scrolled out of loaded tail window while a newer confirmed user turn exists.
        assertTrue(isSentEditSuperseded(SentMessageEditDraft("thread", "turn-old", "item-old", submitted = true), listOf(t2)))
    }

    @Test fun onlySubmittedSentEditsPersistAcrossScreenExit() {
        val unsubmitted = SentMessageEditDraft("thread", "turn-1", "item-1", submitted = false)
        val submitted = unsubmitted.copy(submitted = true)
        assertFalse(shouldPersistSentEdit(null))
        assertFalse(shouldPersistSentEdit(unsubmitted))
        assertTrue(shouldPersistSentEdit(submitted))
    }

    @Test fun editErrorResetRulesCoverStaleRevertNotAppliedAndKeepUnconfirmedLocked() {
        fun rpcErr(code: Int = -32000, data: Map<String, JSONValue>) =
            com.remodex.mobile.core.error.CodexServiceError.RpcFailure(
                com.remodex.mobile.core.model.RPCError(code = code, message = "err", data = JSONValue.Obj(data)),
            )
        assertTrue(shouldResetSubmittedOnEditError(rpcErr(data = mapOf("errorCode" to JSONValue.Str("EDIT_STALE"), "stage" to JSONValue.Str("superseded")))))
        assertTrue(shouldResetSubmittedOnEditError(rpcErr(data = mapOf("errorCode" to JSONValue.Str("EDIT_REVERT_NOT_APPLIED"), "stage" to JSONValue.Str("prepared")))))
        assertTrue(shouldResetSubmittedOnEditError(rpcErr(data = mapOf("notSubmitted" to JSONValue.Bool(true), "stage" to JSONValue.Str("reverting")))))
        assertFalse(shouldResetSubmittedOnEditError(rpcErr(data = mapOf("errorCode" to JSONValue.Str("EDIT_UNCONFIRMED"), "stage" to JSONValue.Str("starting")))))
    }

}
