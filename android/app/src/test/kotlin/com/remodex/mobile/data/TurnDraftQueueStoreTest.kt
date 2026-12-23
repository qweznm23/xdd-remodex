package com.remodex.mobile.data

import com.remodex.mobile.core.model.*
import com.remodex.mobile.services.QueueOutbox
import com.remodex.mobile.services.RemoteTurnQueue
import com.remodex.mobile.services.AgySteerTargetChanged
import com.remodex.mobile.services.isUnsubmittedQuestionWait
import com.remodex.mobile.services.isUnsubmittedAgySteerChange
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class TurnDraftQueueStoreTest {
    private val dir = Files.createTempDirectory("host-queue").toFile()
    private val key = ByteArray(32) { 7 }
    private var device = "host-a"
    private var online = false
    private val calls = mutableListOf<String>()
    private val native = mutableMapOf<String, JSONValue>()
    private var failAdd = false
    private var failSteer = false
    private var steerRpcError: RPCError? = null
    private val agy = "antigravity:desktop:test"
    private var waitingThread: String? = null
    private var latestStatus = "inProgress"
    private var readFailure: Throwable? = null

    private var steerTimeline: MessageTimelineStore? = null

    private fun service() = RemoteTurnQueue(QueueOutbox({dir}, {key}), { device }, { online }, { 1L }, { "thread" }, { method, body, _, _ ->
        calls += method
        val p = body.map
        when (method) {
            "turn/steer" -> {
                // Simulate the server echo before the steer acknowledgement.
                steerTimeline?.appendMirroredUser(p.getValue("threadId").stringValue!!,
                    p.getValue("expectedTurnId").stringValue, "queued text", itemId = "input",
                    clientId = p.getValue("clientUserMessageId").stringValue)
                if (failSteer) throw java.net.SocketTimeoutException("steer outcome unknown")
                steerRpcError?.let { return@RemoteTurnQueue RPCMessage.failure(JSONValue.NumLong(1), it) }
            }
        }
        val result = when (method) {
            "thread/turns/list" -> {
                assertEquals(agy, p["threadId"]?.stringValue)
                assertEquals(1L, p["limit"]?.longValue)
                assertEquals("notLoaded", p["itemsView"]?.stringValue)
                readFailure?.let { throw it }
                val turn = JSONValue.Obj(mapOf("id" to JSONValue.Str("$agy:step:3015"), "status" to JSONValue.Str(latestStatus)))
                mapOf("data" to JSONValue.Arr(listOf(turn)), "nextCursor" to JSONValue.Null)
            }
            "remodex/queue/add" -> {
                val id = "host-" + p["clientUserMessageId"]!!.stringValue
                native[id] = JSONValue.Obj(p + ("id" to JSONValue.Str(id)))
                if (failAdd) throw java.net.SocketTimeoutException("lost reply")
                mapOf("queuedSubmissionId" to JSONValue.Str(id))
            }
            "thread/queue/list" -> mapOf("data" to JSONValue.Arr(native.values.toList()))
            "thread/queue/delete" -> mapOf("deleted" to JSONValue.Bool(native.remove(p["queuedSubmissionId"]?.stringValue) != null))
            "turn/steer" -> emptyMap()
            else -> error("Unexpected method $method")
        }
        RPCMessage.success(JSONValue.NumLong(1), JSONValue.Obj(result))
    }, { _, _ -> }, waitingForAnswer = { it == waitingThread },
        expectSteer = { thread, turn, id -> steerTimeline?.expectSteer(thread, turn, id) })
    private val draft = QueuedTurnDraft("id", "queued text", listOf(CodexImageAttachment(thumbnailBase64JPEG="", remotePath="/upload/p.png")),
        listOf(CodexTurnSkillMention("name","name","/skill")), listOf(CodexTurnMention("A","/a")), null, "editor text",
        listOf(CodexFileAttachment(fileName="file", mimeType="text/plain",sizeBytes=1,textContent="x",remotePath="/file")))

    @Test fun queueSteerCorrelatesAnEarlyOrdinaryUserMessage() = runTest {
        val timeline = MessageTimelineStore()
        steerTimeline = timeline
        timeline.appendThinkingDelta("thread", "active", "progress", "working")
        val app = service()
        online = true
        app.enqueue(device, "thread", draft)
        app.sync()
        app.steer(device, "thread", "host-id", "active")
        assertEquals(listOf("progress", "input"), timeline.messagesByThread.value.getValue("thread").map { it.itemId })
        assertTrue(native.isEmpty())
    }

    @AfterTest fun cleanup() { dir.deleteRecursively() }

    @Test fun blockingQuestionRetainsQueueAndAllowsSteerWhenTheSameTurnResumes() = runTest {
        val app = service()
        online = true
        app.enqueue(device, agy, draft)
        app.sync()
        val before = native.toMap()
        waitingThread = agy
        val rejected = assertFailsWith<com.remodex.mobile.services.SteerWaitingForAnswer> {
            app.steer(device, agy, "host-id", "$agy:step:3015")
        }
        assertTrue(rejected.isUnsubmittedQuestionWait())
        assertEquals(before, native)
        assertFalse("thread/queue/delete" in calls || "turn/steer" in calls)
        waitingThread = "unrelated"
        app.steer(device, agy, "host-id", "$agy:step:3015")
        assertEquals(1, calls.count { it == "turn/steer" })
    }

    @Test fun questionReportedDuringSteerRequiresExplicitNonSubmissionForRecovery() = runTest {
        val app = service()
        online = true
        app.enqueue(device, agy, draft)
        app.sync()
        fun rejected(safe: Boolean) = RPCError(-32000, "Waiting",
            JSONValue.Obj(mapOf("errorCode" to JSONValue.Str("WAITING_ON_USER_INPUT"), "stage" to JSONValue.Str("turn/steer"),
                "notSubmitted" to JSONValue.Bool(safe))))
        steerRpcError = rejected(true)
        val failure = assertFailsWith<com.remodex.mobile.core.error.CodexServiceError.RpcFailure> {
            app.steer(device, agy, "host-id", "$agy:step:3015")
        }
        assertEquals(steerRpcError, failure.rpcError)
        assertTrue(failure.isUnsubmittedQuestionWait())
        assertFalse(com.remodex.mobile.core.error.CodexServiceError.RpcFailure(rejected(false)).isUnsubmittedQuestionWait())
        assertTrue(app.previews.value.getValue(agy).single().waiting)
    }

    @Test fun staleAgySteerRetainsTheOriginalQueueEntryUntilTheUserTargetsTheNewTurn() = runTest {
        val app = service()
        online = true
        app.enqueue(device, agy, draft)
        app.sync()
        val before = native.toMap()
        val changed = assertFailsWith<AgySteerTargetChanged> { app.steer(device, agy, "host-id", "$agy:step:2895") }
        assertTrue(changed.isUnsubmittedAgySteerChange())
        assertContains(changed.message.orEmpty(), "stage=steer_preflight")
        assertContains(changed.message.orEmpty(), "actualTurnId=$agy:step:3015")
        assertEquals(before, native)
        assertFalse("thread/queue/delete" in calls || "turn/steer" in calls)
        assertEquals("host-id", app.previews.value.getValue(agy).single().id)
        app.steer(device, agy, "host-id", "$agy:step:3015")
        assertEquals(1, calls.count { it == "turn/steer" })
        assertTrue(native.isEmpty())
    }

    @Test fun finishedAgyTurnOrFailedCheckCannotClaimQueueEntry() = runTest {
        val app = service()
        online = true
        app.enqueue(device, agy, draft)
        app.sync()
        latestStatus = "completed"
        assertFailsWith<AgySteerTargetChanged> { app.steer(device, agy, "host-id", "$agy:step:3015") }
        for (error in listOf(java.net.SocketTimeoutException("no reply"), kotlinx.coroutines.CancellationException("host changed"))) {
            readFailure = error
            val failure = assertFails { app.steer(device, agy, "host-id", "$agy:step:3015") }
            assertEquals(error::class, failure::class)
            assertEquals(error.message, failure.message)
            assertTrue(generateSequence(failure) { it.cause }.any { it === error })
            assertFalse(failure.isUnsubmittedAgySteerChange())
        }
        assertFalse("thread/queue/delete" in calls || "turn/steer" in calls)
        assertEquals(setOf("host-id"), native.keys)
    }

    @Test fun agyTurnChangesDuringSteerKeepsRpcEvidenceAndRequeuesOnlyOnce() = runTest {
        val app = service()
        online = true
        app.enqueue(device, agy, draft)
        app.sync()
        fun rejected(notSubmitted: Boolean) = RPCError(-32000, "The active Antigravity turn changed before steering",
            JSONValue.Obj(mapOf("errorCode" to JSONValue.Str("TURN_MISMATCH"), "stage" to JSONValue.Str("turn/steer"),
                "notSubmitted" to JSONValue.Bool(notSubmitted))))
        steerRpcError = rejected(true)
        val failure = assertFailsWith<com.remodex.mobile.core.error.CodexServiceError.RpcFailure> {
            app.steer(device, agy, "host-id", "$agy:step:3015")
        }
        assertEquals(steerRpcError, failure.rpcError)
        assertTrue(failure.isUnsubmittedAgySteerChange())
        assertFalse(com.remodex.mobile.core.error.CodexServiceError.RpcFailure(rejected(false)).isUnsubmittedAgySteerChange())
        assertTrue(app.previews.value.getValue(agy).single().waiting)
        repeat(2) { app.sync() }
        assertEquals(1, native.size)
        assertEquals(1, calls.count { it == "turn/steer" })
        assertEquals(2, calls.count { it == "remodex/queue/add" })
    }

    @Test fun offlineSurvivesProcessDeathAndOnlyFlushesOnItsOwnDevice() = runTest {
        service().enqueue(device, "thread", draft)
        assertTrue(dir.listFiles()!!.none { it.readText().contains("editor text") })
        val restored = service()
        device = "host-b"
        online = true
        restored.sync()
        assertFalse("remodex/queue/add" in calls)
        device = "host-a"
        restored.sync()
        val preview = restored.previews.value["thread"]!!.single()
        assertFalse(preview.waiting)
        assertEquals(2, preview.attachmentCount)
        assertEquals("editor text", preview.text)
        assertEquals(draft, restored.take(device,"thread",preview.id))
        assertTrue(native.isEmpty())
    }

    @Test fun lostReplyRetriesStableIdAndCompletedRowsDoNotReappear() = runTest {
        online = true
        val app = service()
        app.enqueue(device,"thread",draft)
        failAdd = true
        app.sync()
        assertTrue(app.previews.value["thread"]!!.single().waiting)
        assertContains(app.errors.value["thread"].orEmpty(),"lost reply")
        failAdd = false
        val next = service()
        next.sync()
        assertEquals(1, native.size)
        native.clear()
        next.sync()
        assertTrue(next.depths.value.isEmpty())
        assertEquals(2,calls.count { it == "remodex/queue/add" })
    }

    @Test fun offlineWithdrawalNeverCreatesARemoteTurn() = runTest {
        val app = service()
        app.enqueue(device,"thread",draft)
        assertEquals(draft,app.take(device,"thread",draft.id))
        assertTrue(calls.isEmpty())
    }

    @Test fun unreadableDeviceQueueDoesNotDisplayPreviousDevicesMessages() = runTest {
        val app = service()
        device = "host-b"
        app.enqueue(device, "thread", draft)
        val corrupt = dir.listFiles()!!.single()
        device = "host-a"
        app.enqueue(device, "thread", draft)
        corrupt.writeBytes(byteArrayOf(0))
        device = "host-b"
        assertFails { app.sync() }
        assertTrue(app.previews.value.isEmpty())
        assertTrue(app.depths.value.isEmpty())
    }

    @Test fun failedSteerLeavesRecoverableContentWithoutAutomaticResubmission() = runTest {
        val app = service()
        online = true
        app.enqueue(device,"thread",draft)
        app.sync()
        failSteer = true
        assertFailsWith<java.net.SocketTimeoutException> { app.steer(device,"thread","host-id","active") }
        val next = service()
        next.sync()
        val recovery = next.previews.value["thread"]!!.single()
        assertTrue(recovery.recovery)
        assertTrue(native.isEmpty())
        assertEquals(draft.files, next.take(device,"thread",recovery.id)?.files)
        assertEquals(1,calls.count { it == "remodex/queue/add" })
    }

    @Test fun unsubmittedSteerRejectionRestoresItemToActiveQueueWithoutRecoveryLock() = runTest {
        val app = service()
        online = true
        app.enqueue(device, "thread", draft)
        app.sync()
        steerRpcError = RPCError(
            code = -32601,
            message = "Antigravity does not support turn/steer",
            data = JSONValue.Obj(mapOf("notSubmitted" to JSONValue.Bool(true))),
        )
        assertFailsWith<com.remodex.mobile.core.error.CodexServiceError.RpcFailure> {
            app.steer(device, "thread", "host-id", "active")
        }
        val liveWaiting = app.previews.value["thread"]!!.single()
        assertFalse(liveWaiting.recovery)
        assertTrue(liveWaiting.waiting)

        online = false
        val restored = service()
        restored.sync()
        val waitingPreview = restored.previews.value["thread"]!!.single()
        assertFalse(waitingPreview.recovery)
        assertTrue(waitingPreview.waiting)

        online = true
        restored.sync()
        val resyncedPreview = restored.previews.value["thread"]!!.single()
        assertFalse(resyncedPreview.recovery)
        assertFalse(resyncedPreview.waiting)
        assertEquals(1, native.size)

        // Also verifies non--32601 explicit notSubmitted=true (e.g. TURN_NOT_ACTIVE) restores cleanly without locking into recovery.
        steerRpcError = RPCError(
            code = -32000,
            message = "The active Antigravity turn has already finished",
            data = JSONValue.Obj(mapOf("errorCode" to JSONValue.Str("TURN_NOT_ACTIVE"), "notSubmitted" to JSONValue.Bool(true))),
        )
        assertFailsWith<com.remodex.mobile.core.error.CodexServiceError.RpcFailure> {
            restored.steer(device, "thread", resyncedPreview.id, "active")
        }
        assertFalse(restored.previews.value["thread"]!!.single().recovery)
        assertTrue(restored.previews.value["thread"]!!.single().waiting)

        online = false
        val secondRestored = service()
        secondRestored.sync()
        assertFalse(secondRestored.previews.value["thread"]!!.single().recovery)
        assertTrue(secondRestored.previews.value["thread"]!!.single().waiting)

        online = true
        secondRestored.sync()
        assertFalse(secondRestored.previews.value["thread"]!!.single().waiting)
        assertEquals(1, native.size)
    }
}
