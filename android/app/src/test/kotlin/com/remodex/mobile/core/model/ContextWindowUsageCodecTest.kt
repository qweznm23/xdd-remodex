package com.remodex.mobile.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ContextWindowUsageCodecTest {
    @Test
    fun decodeCamelCaseTokensUsedAndLimit() {
        val u =
            ContextWindowUsageCodec.decodeObject(
                mapOf(
                    "tokensUsed" to JSONValue.NumLong(173_033),
                    "tokenLimit" to JSONValue.NumLong(258_400),
                ),
            )
        assertEquals(173_033, u?.tokensUsed)
        assertEquals(258_400, u?.tokenLimit)
        assertNull(u?.sessionTokens)
    }

    @Test
    fun decodeSnakeCaseAliases() {
        val u =
            ContextWindowUsageCodec.decodeObject(
                mapOf(
                    "tokens_used" to JSONValue.NumLong(100),
                    "max_tokens" to JSONValue.NumLong(200),
                ),
            )
        assertEquals(100, u?.tokensUsed)
        assertEquals(200, u?.tokenLimit)
    }

    @Test
    fun decodeDerivesLimitFromRemaining() {
        val u =
            ContextWindowUsageCodec.decodeObject(
                mapOf(
                    "total_tokens" to JSONValue.NumLong(50),
                    "tokens_remaining" to JSONValue.NumLong(150),
                ),
            )
        assertEquals(50, u?.tokensUsed)
        assertEquals(200, u?.tokenLimit)
    }

    @Test
    fun decodeNullUsageValue() {
        assertNull(ContextWindowUsageCodec.decode(JSONValue.Null))
        assertNull(ContextWindowUsageCodec.decode(null))
    }

    @Test
    fun decodeNonObjectUsageReturnsNull() {
        assertNull(ContextWindowUsageCodec.decode(JSONValue.Str("x")))
    }

    @Test
    fun decodeJsonValueObjWrapper() {
        val u =
            ContextWindowUsageCodec.decode(
                JSONValue.Obj(
                    mapOf(
                        "input_tokens" to JSONValue.NumLong(10),
                        "context_window" to JSONValue.NumLong(100),
                    ),
                ),
            )
        assertEquals(10, u?.tokensUsed)
        assertEquals(100, u?.tokenLimit)
    }

    @Test
    fun decodeFromIncomingUsageParams_prefersExplicitUsageObject() {
        val params =
            mapOf(
                "threadId" to JSONValue.Str("t-ignore"),
                "usage" to
                    JSONValue.Obj(
                        mapOf(
                            "tokensUsed" to JSONValue.NumLong(5),
                            "tokenLimit" to JSONValue.NumLong(50),
                        ),
                    ),
            )
        val u = ContextWindowUsageCodec.decodeFromIncomingUsageParams(params)
        assertEquals(5, u?.tokensUsed)
        assertEquals(50, u?.tokenLimit)
    }

    @Test
    fun decodeFromLegacyTokenCountPayload_prefersLastUsageOverTotal() {
        val payload =
            mapOf(
                "info" to
                    JSONValue.Obj(
                        mapOf(
                            "total_token_usage" to
                                JSONValue.Obj(
                                    mapOf("total_tokens" to JSONValue.NumLong(123_884_753)),
                                ),
                            "last_token_usage" to
                                JSONValue.Obj(
                                    mapOf("total_tokens" to JSONValue.NumLong(200_930)),
                                ),
                            "model_context_window" to JSONValue.NumLong(258_400),
                        ),
                    ),
            )
        val u = ContextWindowUsageCodec.decodeFromLegacyTokenCountPayload(payload)
        assertEquals(200_930, u?.tokensUsed)
        assertEquals(258_400, u?.tokenLimit)
        assertEquals(123_884_753L, u?.sessionTokens)
    }

    @Test
    fun nativeUsageCountsOutputOnceAndAllowsMissingWindow() {
        val usage = mapOf(
            "total" to JSONValue.Obj(mapOf("totalTokens" to JSONValue.NumLong(3_000_000_000))),
            "last" to JSONValue.Obj(mapOf(
                "inputTokens" to JSONValue.NumLong(80),
                "outputTokens" to JSONValue.NumLong(20),
                "reasoningOutputTokens" to JSONValue.NumLong(5),
            )),
        )
        fun decode(fields: RPCObject) = ContextWindowUsageCodec.decodeFromIncomingUsageParams(
            mapOf("tokenUsage" to JSONValue.Obj(fields)),
        )
        assertEquals(ContextWindowUsage(0, 0, 3_000_000_000), decode(usage))
        assertEquals(ContextWindowUsage(100, 500, 3_000_000_000),
            decode(usage + ("modelContextWindow" to JSONValue.NumLong(500))))
    }

    @Test
    fun bridgeSessionCounterIsOptionalAndIndependentOfContext() {
        fun snapshot(total: JSONValue) = ContextWindowUsageCodec.decode(JSONValue.Obj(mapOf(
            "tokensUsed" to JSONValue.NumLong(10),
            "tokenLimit" to JSONValue.NumLong(100),
            "sessionTokens" to total,
        )))
        assertEquals(ContextWindowUsage(10, 100, 3_000_000_000), snapshot(JSONValue.NumLong(3_000_000_000)))
        assertEquals(0L, snapshot(JSONValue.NumLong(0))?.sessionTokens)
        assertNull(snapshot(JSONValue.NumLong(-1))?.sessionTokens)
        assertNull(snapshot(JSONValue.Str("bad"))?.sessionTokens)
    }

    @Test
    fun turnSnapshotsSurviveNativeUpdatesAndFinalizeBeforeAnOlderReadReturns() {
        fun decode(complete: Boolean) = requireNotNull(ContextWindowUsageCodec.decodeObject(mapOf(
            "sessionTokens" to JSONValue.NumLong(4_875_786),
            "turnUsage" to JSONValue.Obj(mapOf(
                "b" to JSONValue.Obj(mapOf(
                    "tokens" to JSONValue.NumLong(4_356_270),
                    "completed" to JSONValue.Bool(complete),
                )),
                "broken" to JSONValue.Obj(mapOf("tokens" to JSONValue.NumLong(-1))),
            )),
        )))
        val live = decode(false)
        assertEquals(mapOf("b" to TurnTokenUsage(4_356_270, false)), live.turnUsage)
        val native = ContextWindowUsage(123, 500, 5_000_000)
        val merged = live.mergeUpdate(native).mergeUpdate(decode(true)).mergeUpdate(live)
        assertEquals(native.copy(turnUsage = mapOf("b" to TurnTokenUsage(4_356_270, true))), merged)
    }

    @Test
    fun antigravityTailCanReportTurnUsageWithoutInventingSessionOrContextTotals() {
        val turn = "antigravity:desktop:abc:step:21"
        val snapshot = JSONValue.Obj(mapOf("turnUsage" to JSONValue.Obj(mapOf(
            turn to JSONValue.Obj(mapOf("tokens" to JSONValue.NumLong(408315), "completed" to JSONValue.Bool(false))),
        ))))
        val decoded = ContextWindowUsageCodec.decodeFromIncomingUsageParams(mapOf("usage" to snapshot))
        assertEquals(ContextWindowUsage(0, 0, null, mapOf(turn to TurnTokenUsage(408315, false))), decoded)
        assertEquals(decoded, ContextWindowUsageCodec.decode(snapshot))
    }

    @Test
    fun historyFillsMissingTurnEvenWhenANativeTotalArrivesFirst() {
        val history = ContextWindowUsage(65, 100, 1100, mapOf("now" to TurnTokenUsage(100, false)))
        val native = ContextWindowUsage(20, 100, 1100)
        val filled = native.mergeHistory(history, liveArrived = true)
        assertEquals(native.copy(turnUsage = history.turnUsage), filled)
        val newer = ContextWindowUsage(40, 100, 1200, mapOf("now" to TurnTokenUsage(200, false)))
        assertEquals(newer, newer.mergeHistory(history, liveArrived = true))
        assertEquals(history, native.mergeHistory(history, liveArrived = false))
        assertEquals(history, ContextWindowUsage.Zero.mergeHistory(history, liveArrived = true))
    }

    @Test
    fun partialAndLateSnapshotsPreserveNewerCounters() {
        val original = ContextWindowUsage(20, 100, 1000)
        val larger = ContextWindowUsage(20, 100, 1020)
        assertEquals(larger, original.mergeUpdate(larger))
        assertEquals(larger, original.mergeUpdate(ContextWindowUsage(0, 0, 1020)))
        assertEquals(larger, larger.mergeUpdate(ContextWindowUsage(10, 100, 900)))
        assertEquals(larger, larger.mergeUpdate(ContextWindowUsage.Zero))
        assertEquals(ContextWindowUsage(5, 100, 1020), larger.mergeUpdate(ContextWindowUsage(5, 100)))
    }

    @Test
    fun decodeFromThreadReadThreadObject_readsRootUsageFields() {
        val threadObj =
            mapOf(
                "id" to JSONValue.Str("th"),
                "tokens_used" to JSONValue.NumLong(9),
                "max_tokens" to JSONValue.NumLong(99),
            )
        val u = ContextWindowUsageCodec.decodeFromThreadReadThreadObject(threadObj)
        assertEquals(9, u?.tokensUsed)
        assertEquals(99, u?.tokenLimit)
    }

    @Test
    fun decodeDefaultsMissingUsageToZeroWhenLimitExists() {
        val u =
            ContextWindowUsageCodec.decodeObject(
                mapOf(
                    "context_window" to JSONValue.NumLong(258_400),
                ),
            )
        assertEquals(0, u?.tokensUsed)
        assertEquals(258_400, u?.tokenLimit)
    }

    @Test
    fun decodeDoesNotInventUsageWithoutLimit() {
        assertNull(ContextWindowUsageCodec.decodeObject(emptyMap()))
    }

    @Test
    fun zeroSnapshotMarksSuccessfulEmptyRefreshResolved() {
        assertEquals(0, ContextWindowUsage.Zero.tokensUsed)
        assertEquals(0, ContextWindowUsage.Zero.tokenLimit)
        assertEquals(0, ContextWindowUsage.Zero.percentUsed)
    }
}
