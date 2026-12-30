package com.remodex.mobile.services

import com.remodex.mobile.core.error.CodexServiceError
import com.remodex.mobile.core.model.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class FreshThreadRuntimeTest {
    @Test fun followServerOmitsPermissionFieldsAndDisplaysTheEffectivePolicy() = runTest {
        for (full in listOf(false, true)) {
            val service = service()
            service.testRpcRequestHandler = { method, params ->
                assertEquals("thread/start", method)
                val fields = params!!.objectValue!!
                assertEquals("fixture", fields["model"]?.stringValue)
                assertTrue(fields.keys.intersect(permissionKeys).isEmpty())
                RPCMessage.success(null, JSONValue.Obj(mapOf(
                    "thread" to JSONValue.Obj(mapOf("id" to JSONValue.Str("new"))),
                    "approvalPolicy" to JSONValue.Str(if (full) "never" else "on-request"),
                    "sandbox" to JSONValue.Obj(mapOf("type" to JSONValue.Str(if (full) "dangerFullAccess" else "workspaceWrite"))),
                )))
            }
            service.createThreadInternal("fixture", null, null)
            assertEquals(if (full) CodexAccessMode.fullAccess else CodexAccessMode.onRequest,
                service.executionStates.value["new"]?.preset)
            assertNull(service._selectedAccessMode.value)
        }
    }

    @Test fun explicitNewChatOverridesSendBothPolicies() = runTest {
        for (mode in CodexAccessMode.entries) {
            val service = service()
            service._selectedAccessMode.value = mode
            service.testRpcRequestHandler = { method, params ->
                assertEquals("thread/start", method)
                val fields = params!!.objectValue!!
                val full = mode == CodexAccessMode.fullAccess
                assertEquals(if (full) "never" else "on-request", fields["approvalPolicy"]?.stringValue)
                assertEquals(if (full) "danger-full-access" else "workspace-write", fields["sandbox"]?.stringValue)
                RPCMessage.success(null, JSONValue.Obj(mapOf(
                    "thread" to JSONValue.Obj(mapOf("id" to JSONValue.Str("new"))),
                )))
            }
            service.createThreadInternal("fixture", null, null)
        }
    }

    @Test fun rejectionNeverRetriesAnExplicitChoiceWithLessRestrictiveDefaults() = runTest {
        val service = service()
        service._selectedAccessMode.value = CodexAccessMode.onRequest
        var calls = 0
        val rejection = CodexServiceError.RpcFailure(RPCError(-32602, "unknown field sandbox"))
        service.testRpcRequestHandler = { _, _ -> calls++; throw rejection }
        assertSame(rejection, assertFails { service.createThreadInternal("fixture", null, null) })
        assertEquals(1, calls)
    }

    @Test fun explicitProviderAccessUsesStructuredPolicy() = runTest {
        val service = service()
        service._selectedAccessMode.value = CodexAccessMode.fullAccess
        service.testRpcRequestHandler = { _, params ->
            val fields = params!!.objectValue!!
            assertEquals("never", fields["approvalPolicy"]?.stringValue)
            assertEquals("dangerFullAccess", fields["sandboxPolicy"]?.objectValue?.get("type")?.stringValue)
            assertFalse("sandbox" in fields)
            RPCMessage.success(null, JSONValue.Obj(mapOf(
                "thread" to JSONValue.Obj(mapOf("id" to JSONValue.Str("antigravity:new"))),
            )))
        }
        service.createThreadInternal("antigravity/fixture", null, null)
    }

    @Test fun inheritedPermissionsDoNotOverrideProviderDefaults() = runTest {
        val service = service()
        service.testRpcRequestHandler = { method, params ->
            assertEquals("thread/start", method)
            val fields = params!!.objectValue!!
            assertEquals("antigravity", fields["runtimeProvider"]?.stringValue)
            assertTrue(fields.keys.intersect(permissionKeys).isEmpty())
            RPCMessage.success(null, JSONValue.Obj(mapOf(
                "thread" to JSONValue.Obj(mapOf("id" to JSONValue.Str("antigravity:new"))),
            )))
        }
        service.createThreadInternal("antigravity/fixture", null, null)
    }

    private val permissionKeys = setOf("approvalPolicy", "approvalsReviewer", "permissions", "sandbox", "sandboxPolicy")

    @Test fun acknowledgedFreshThreadCanSetEffortWithoutReadingNonexistentRollout() = runTest {
        val service = service()
        val calls = mutableListOf<String>()
        service.testRpcRequestHandler = { method, params ->
            calls += method
            if (method == "thread/start") {
                RPCMessage.success(null, JSONValue.Obj(mapOf(
                    "thread" to JSONValue.Obj(mapOf("id" to JSONValue.Str("new"))),
                    "model" to JSONValue.Str("fixture"), "reasoningEffort" to JSONValue.Str("medium"),
                    "serviceTier" to JSONValue.Null,
                )))
            } else {
            assertEquals("thread/settings/update", method)
            assertEquals("new", params?.objectValue?.get("threadId")?.stringValue)
            assertEquals("high", params?.objectValue?.get("effort")?.stringValue)
            RPCMessage.success(null, JSONValue.Obj(mapOf("runtimeSettings" to JSONValue.Obj(mapOf(
                "epoch" to JSONValue.Str("bridge"), "revision" to JSONValue.NumLong(1), "updatedAt" to JSONValue.NumLong(1),
                "model" to JSONValue.Str("fixture"), "reasoningEffort" to JSONValue.Str("high"), "serviceTier" to JSONValue.Str("priority"),
            )))))
            }
        }
        val created = service.createThreadInternal("fixture", null, null)
        assertEquals("new", created.id)
        assertTrue(service.resumedThreadIds.contains(created.id))
        service.setSelectedReasoningEffortForRepository("high")
        assertEquals(listOf("thread/start", "thread/settings/update"), calls)
        assertEquals("high", service.selectedReasoningEffortForThread("new"))
        assertTrue(service.threadRuntimeSelection.fastTier("new"))
        assertEquals("new", service._activeThreadTier.value?.threadId)
        assertEquals(CodexServiceTier.fast, service._activeThreadTier.value?.tier)
        assertEquals("new", service.ensureThreadResumedInternal("new", force = true)?.id)
        assertTrue(service.catchUpThreadAfterSelectionOrReconnect("new"))
        assertEquals(2, calls.size)
    }

    @Test fun oldOrReconnectedThreadsStillReportRealMissingHistory() = runTest {
        for (reconnected in listOf(false, true)) {
            val service = service()
            service._selectedAccessMode.value = CodexAccessMode.fullAccess
            if (reconnected) service.threadRuntimeSelection.noteCreated("new", service.connectionGeneration - 1)
            val failure = CodexServiceError.RpcFailure(RPCError(-32600, "no rollout found for thread id new"))
            var reads = 0
            service.testRpcRequestHandler = { method, params ->
                assertTrue(params!!.objectValue!!.keys.intersect(permissionKeys).isEmpty())
                reads++
                assertEquals("thread/resume", method)
                throw failure
            }
            assertSame(failure, assertFails { service.ensureThreadResumedInternal("new", force = true) })
            assertEquals(1, reads)
        }
    }

    @Test fun freshStatusEndsOnMaterializationAndNeverSurvivesDeviceReset() {
        val state = ThreadRuntimeSelection(ThreadModelSelection(null, null))
        state.noteCreated("a", 3)
        assertTrue(state.awaitingFirstTurn("a", 3))
        assertFalse(state.awaitingFirstTurn("b", 3))
        assertFalse(state.awaitingFirstTurn("a", 4))
        state.noteMaterialized("a")
        assertFalse(state.awaitingFirstTurn("a", 3))
        state.noteCreated("a", 3)
        state.reset(ThreadModelSelection(null, null))
        assertFalse(state.awaitingFirstTurn("a", 3))
    }

    private fun externalWriter(id: String = "new") = CodexServiceError.RpcFailure(
        RPCError(-32000, "writer unavailable", JSONValue.Obj(mapOf(
            "errorCode" to JSONValue.Str("ACTIVE_WRITER_UNAVAILABLE"),
            "submissionRoute" to JSONValue.Str("codexNativeQueue"),
            "threadId" to JSONValue.Str(id),
        )))
    )

    @Test fun externalWriterDoesNotBlockHistoryOrPretendToResume() = runTest {
        val service = service()
        service.resumedThreadIds.add("new")
        val calls = mutableListOf<String>()
        service.testRpcRequestHandler = { method, _ -> calls += method; throw externalWriter() }
        service.resumeForHistory("new")
        assertFalse("new" in service.resumedThreadIds)
        var staged = 0
        service.startTurnInternal("new", "hello", enqueueExternal = { staged++ })
        assertEquals(1, staged)
        assertEquals(listOf("thread/resume", "thread/resume"), calls)
    }

    @Test fun neverQueueForWrongThreadPlanUnknownErrorOrStaleConnection() = runTest {
        for (case in listOf("other", "plan", "untyped", "changed", "cancel")) {
            val service = service()
            val failure = when (case) {
                "other" -> externalWriter("other")
                "untyped" -> CodexServiceError.RpcFailure(RPCError(-32000, "active writer"))
                "cancel" -> kotlinx.coroutines.CancellationException()
                else -> externalWriter()
            }
            service.testRpcRequestHandler = { _, _ ->
                if (case == "changed") service.sessionReady = false
                throw failure
            }
            assertSame(failure, assertFails {
                service.startTurnInternal("new", "hello",
                    collaborationMode = CodexCollaborationModeKind.plan.takeIf { case == "plan" },
                    enqueueExternal = { fail("Unexpected queue fallback") })
            })
        }
    }

    private fun service(): CodexService {
        val type = Class.forName("sun.misc.Unsafe")
        val unsafe = type.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val service = type.getMethod("allocateInstance", Class::class.java).invoke(unsafe, CodexService::class.java) as CodexService
        service.sessionReady = true
        service.supportsSettingsSync = true
        service.setReplayTestField("threadRuntimeSelection", ThreadRuntimeSelection(ThreadModelSelection("fixture", "medium")))
        service.setReplayTestField("runtimeWriteMutex", Mutex())
        service.setReplayTestField("_activeThreadId", MutableStateFlow<String?>("new"))
        service.setReplayTestField("_threads", MutableStateFlow(listOf(CodexThread("new", model = "fixture"))))
        service.setReplayTestField("_availableModels", MutableStateFlow(emptyList<CodexModelOption>()))
        service.setReplayTestField("_selectedModelId", MutableStateFlow<String?>("fixture"))
        service.setReplayTestField("_selectedReasoningEffort", MutableStateFlow<String?>("medium"))
        service.setReplayTestField("_selectedServiceTier", MutableStateFlow<CodexServiceTier?>(null))
        service.setReplayTestField("_activeThreadTier", MutableStateFlow<com.remodex.mobile.core.model.ThreadServiceTier?>(null))
        service.setReplayTestField("_selectedAccessMode", MutableStateFlow<CodexAccessMode?>(null))
        service.setReplayTestField("executionStates", MutableStateFlow(emptyMap<String, ThreadExecutionState>()))
        service.setReplayTestField("resumedThreadIds", mutableSetOf<String>())
        return service
    }
}
