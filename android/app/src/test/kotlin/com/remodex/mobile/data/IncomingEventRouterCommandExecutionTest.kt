package com.remodex.mobile.data

import com.remodex.mobile.core.model.CodexMessageKind
import com.remodex.mobile.core.model.CommandActivity
import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.core.model.PendingApprovalDecision
import com.remodex.mobile.core.model.PendingApprovalRequest
import com.remodex.mobile.core.model.PendingStructuredInputRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class IncomingEventRouterCommandExecutionTest {
    @Test
    fun execCommandBegin_withCallIdCreatesDetails() {
        val detailsStore = CommandExecutionDetailsStore()

        newRouter(commandDetailsStore = detailsStore).dispatchNotification(
            method = "exec_command_begin",
            params =
                JSONValue.Obj(
                    mapOf(
                        "call_id" to JSONValue.Str("call-1"),
                        "command" to
                            JSONValue.Arr(
                                listOf(
                                    JSONValue.Str("bash"),
                                    JSONValue.Str("-lc"),
                                    JSONValue.Str("npm test"),
                                ),
                            ),
                        "cwd" to JSONValue.Str("/repo"),
                    ),
                ),
        )

        val details = detailsStore.detailsByItemId.value.getValue("call-1")
        assertEquals("bash -lc npm test", details.fullCommand)
        assertEquals("/repo", details.cwd)
    }

    @Test
    fun execCommandOutputDelta_updatesOutputTail() {
        val detailsStore = CommandExecutionDetailsStore()
        val router = newRouter(commandDetailsStore = detailsStore)
        router.dispatchNotification(
            method = "exec_command_begin",
            params =
                JSONValue.Obj(
                    mapOf(
                        "call_id" to JSONValue.Str("call-1"),
                        "command" to JSONValue.Str("npm test"),
                    ),
                ),
        )

        router.dispatchNotification(
            method = "exec_command_output_delta",
            params =
                JSONValue.Obj(
                    mapOf(
                        "call_id" to JSONValue.Str("call-1"),
                        "delta" to JSONValue.Str("line 1\n"),
                    ),
                ),
        )

        assertEquals("line 1\n", detailsStore.detailsByItemId.value.getValue("call-1").outputTail)
    }

    @Test
    fun execCommandEnd_updatesExitCodeAndDuration() {
        val detailsStore = CommandExecutionDetailsStore()
        val router = newRouter(commandDetailsStore = detailsStore)
        router.dispatchNotification(
            method = "exec_command_begin",
            params =
                JSONValue.Obj(
                    mapOf(
                        "call_id" to JSONValue.Str("call-1"),
                        "command" to JSONValue.Str("npm test"),
                    ),
                ),
        )

        router.dispatchNotification(
            method = "exec_command_end",
            params =
                JSONValue.Obj(
                    mapOf(
                        "call_id" to JSONValue.Str("call-1"),
                        "result" to
                            JSONValue.Obj(
                                mapOf(
                                    "exitCode" to JSONValue.NumLong(1),
                                    "durationMs" to JSONValue.NumLong(1500),
                                ),
                            ),
                    ),
                ),
        )

        val details = detailsStore.detailsByItemId.value.getValue("call-1")
        assertEquals(1, details.exitCode)
        assertEquals(1500, details.durationMs)
    }

    @Test
    fun modernOutputDelta_updatesTimelineAndDetails() =
        runTest {
            val timeline = MessageTimelineStore()
            val detailsStore = CommandExecutionDetailsStore()

            newRouter(
                messageTimeline = timeline,
                commandDetailsStore = detailsStore,
            ).dispatchNotification(
                method = "item/commandExecution/outputDelta",
                params =
                    JSONValue.Obj(
                        mapOf(
                            "threadId" to JSONValue.Str("thread-1"),
                            "turnId" to JSONValue.Str("turn-1"),
                            "itemId" to JSONValue.Str("item-1"),
                            "command" to JSONValue.Str("git status"),
                            "delta" to JSONValue.Str("On branch main"),
                        ),
                    ),
            )

            val row = timeline.messagesByThread.value["thread-1"]?.single()
            assertEquals(CodexMessageKind.commandExecution, row?.kind)
            assertEquals("item-1", row?.itemId)
            assertEquals("running> git status", row?.text)
            val details = detailsStore.detailsByItemId.value.getValue("item-1")
            assertEquals("git status", details.fullCommand)
            assertEquals("On branch main", details.outputTail)
        }

    @Test
    fun outputDeltaWithoutItemId_updatesTimelineOnly() =
        runTest {
            val timeline = MessageTimelineStore()
            val detailsStore = CommandExecutionDetailsStore()

            newRouter(
                messageTimeline = timeline,
                commandDetailsStore = detailsStore,
            ).dispatchNotification(
                method = "item/commandExecution/outputDelta",
                params =
                    JSONValue.Obj(
                        mapOf(
                            "threadId" to JSONValue.Str("thread-1"),
                            "turnId" to JSONValue.Str("turn-1"),
                            "delta" to JSONValue.Str("fallback text"),
                        ),
                    ),
            )

            val row = timeline.messagesByThread.value["thread-1"]?.single()
            assertEquals(CodexMessageKind.commandExecution, row?.kind)
            assertEquals(null, row?.itemId)
            assertEquals("fallback text", row?.text)
            assertTrue(detailsStore.detailsByItemId.value.isEmpty())
        }

    @Test
    fun legacyOutputDelta_doesNotReplaceExistingPreviewText() =
        runTest {
            val timeline = MessageTimelineStore()
            val detailsStore = CommandExecutionDetailsStore()
            val router = newRouter(messageTimeline = timeline, commandDetailsStore = detailsStore)

            router.dispatchNotification(
                method = "exec_command_begin",
                params =
                    JSONValue.Obj(
                        mapOf(
                            "threadId" to JSONValue.Str("thread-1"),
                            "turnId" to JSONValue.Str("turn-1"),
                            "call_id" to JSONValue.Str("call-1"),
                            "command" to JSONValue.Str("npm test"),
                        ),
                    ),
            )

            val before = timeline.messagesByThread.value["thread-1"]?.single()?.text

            router.dispatchNotification(
                method = "exec_command_output_delta",
                params =
                    JSONValue.Obj(
                        mapOf(
                            "threadId" to JSONValue.Str("thread-1"),
                            "turnId" to JSONValue.Str("turn-1"),
                            "call_id" to JSONValue.Str("call-1"),
                            "delta" to JSONValue.Str("line 1\n"),
                        ),
                    ),
            )

            val after = timeline.messagesByThread.value["thread-1"]?.single()?.text
            assertEquals(before, after)
            assertEquals("line 1\n", detailsStore.detailsByItemId.value.getValue("call-1").outputTail)
        }

    @Test
    fun legacyEnd_completesExistingPreviewRow() =
        runTest {
            val timeline = MessageTimelineStore()
            val detailsStore = CommandExecutionDetailsStore()
            val router = newRouter(messageTimeline = timeline, commandDetailsStore = detailsStore)

            router.dispatchNotification(
                method = "exec_command_begin",
                params =
                    JSONValue.Obj(
                        mapOf(
                            "threadId" to JSONValue.Str("thread-1"),
                            "turnId" to JSONValue.Str("turn-1"),
                            "call_id" to JSONValue.Str("call-1"),
                            "command" to JSONValue.Str("npm test"),
                        ),
                    ),
            )

            router.dispatchNotification(
                method = "exec_command_end",
                params =
                    JSONValue.Obj(
                        mapOf(
                            "threadId" to JSONValue.Str("thread-1"),
                            "turnId" to JSONValue.Str("turn-1"),
                            "call_id" to JSONValue.Str("call-1"),
                            "result" to JSONValue.Obj(mapOf("exitCode" to JSONValue.NumLong(0))),
                        ),
                    ),
            )

            val row = timeline.messagesByThread.value["thread-1"]?.single()
            assertEquals(CodexMessageKind.commandExecution, row?.kind)
            assertEquals("call-1", row?.itemId)
            assertEquals("completed> npm test", row?.text)
        }

    @Test
    fun agyCommandAppearsOnStartAndStaysLiveUntilTerminalSnapshot() = runTest {
        val timeline = MessageTimelineStore()
        val thread = "antigravity:desktop:checks"
        val turn = "$thread:step:1"
        val router = newRouter(messageTimeline = timeline, activeTurn = turn)
        fun event(method: String, status: String) {
            router.dispatchNotification(method, JSONValue.Obj(mapOf(
                "threadId" to JSONValue.Str(thread), "turnId" to JSONValue.Str(turn),
                "item" to JSONValue.Obj(mapOf(
                    "type" to JSONValue.Str("commandExecution"), "status" to JSONValue.Str(status),
                    "id" to JSONValue.Str("$turn:step:2:cmd"), "command" to JSONValue.Str("./gradlew test"),
                )),
            )))
        }
        fun row() = timeline.messagesByThread.value.getValue(thread).single()
        event("item/started", "inProgress")
        assertTrue(row().isStreaming)
        assertEquals("running> ./gradlew test", row().text)
        event("item/completed", "inProgress")
        assertTrue(row().isStreaming)
        event("item/completed", "completed")
        event("item/started", "inProgress")
        assertEquals("completed> ./gradlew test", row().text)
        assertEquals(false, row().isStreaming)
    }

    @Test
    fun desktopCommandStartsBeforeOutputAndReconcilesAggregateByItem() = runTest {
        val timeline = MessageTimelineStore()
        val details = CommandExecutionDetailsStore()
        val router = newRouter(timeline, details, "turn")
        val scope = mapOf("threadId" to JSONValue.Str("thread"), "turnId" to JSONValue.Str("turn"))
        fun item(id: String, status: String, output: String = "") {
            val event = if (status == "inProgress") "item/started" else "item/completed"
            val actions = if (status == "inProgress") listOf(JSONValue.Obj(mapOf("type" to JSONValue.Str("read")))) else emptyList()
            router.dispatchNotification(event, JSONValue.Obj(scope + ("item" to JSONValue.Obj(mapOf(
                "type" to JSONValue.Str("commandExecution"), "status" to JSONValue.Str(status),
                "id" to JSONValue.Str(id), "command" to JSONValue.Str("cat a"),
                "commandActions" to JSONValue.Arr(actions), "aggregatedOutput" to JSONValue.Str(output),
            )))))
        }
        fun rows() = timeline.messagesByThread.value.getValue("thread")
        repeat(5) { item("id-$it", "inProgress") }
        assertEquals(5, rows().count { it.isStreaming })
        val ids = rows().map { it.id }
        router.dispatchNotification("item/commandExecution/outputDelta", JSONValue.Obj(scope + mapOf(
            "itemId" to JSONValue.Str("id-0"), "delta" to JSONValue.Str("sample\n"),
        )))
        assertEquals("cat a", details.detailsByItemId.value.getValue("id-0").fullCommand)
        repeat(4) { item("id-$it", "completed", "sample\nend\n") }
        assertEquals(1, rows().count { it.isStreaming })
        item("id-4", "declined")
        item("id-0", "inProgress", "stale")
        assertEquals(ids, rows().map { it.id })
        assertTrue(rows().none { it.isStreaming })
        assertTrue(rows().all { it.commandActivity == CommandActivity.Read })
        assertEquals("stopped> cat a", rows().last().text)
        assertEquals("sample\nend\n", details.detailsByItemId.value.getValue("id-0").outputTail)
    }

    private fun newRouter(
        messageTimeline: MessageTimelineStore = MessageTimelineStore(),
        commandDetailsStore: CommandExecutionDetailsStore = CommandExecutionDetailsStore(),
        activeTurn: String? = null,
    ): IncomingEventRouter =
        IncomingEventRouter(
            scope = CoroutineScope(UnconfinedTestDispatcher()),
            threads = MutableStateFlow<List<CodexThread>>(emptyList()),
            activeThreadId = MutableStateFlow(null),
            messageTimeline = messageTimeline,
            commandDetailsStore = commandDetailsStore,
            onRequestThreadSync = {},
            onHydrateThread = {},
            onTurnLifecycle = { _, _ -> },
            onTurnFinished = {},
            isTurnStreamingActive = { _, turn -> activeTurn != null && activeTurn == turn },
            shouldAutoApproveRequests = { false },
            onApprovalRequest = { _: PendingApprovalRequest, _: (PendingApprovalDecision) -> Unit -> },
            onStructuredInputRequest = { _: PendingStructuredInputRequest, _: (Map<String, List<String>>) -> Unit -> },
        )
}
