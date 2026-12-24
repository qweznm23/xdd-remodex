package com.remodex.mobile.ui.settings

import com.remodex.mobile.core.model.JSONValue
import kotlin.test.*

class AntigravityQuotaTest {
    private fun response(fraction: JSONValue, reset: JSONValue = JSONValue.Null) = mapOf("groups" to
        JSONValue.Arr(listOf(JSONValue.Obj(mapOf("name" to JSONValue.Str("Gemini"), "buckets" to
            JSONValue.Arr(listOf(JSONValue.Obj(mapOf("name" to JSONValue.Str("Weekly"),
                "remainingFraction" to fraction, "resetAt" to reset)))))))))
    @Test fun remainingIsNotUsedAndUnknownResetIsNotEpoch() {
        val quota = parseAntigravityQuota(response(JSONValue.NumDouble(.25))).single().buckets.single()
        assertEquals(.25, quota.remaining)
        assertNull(quota.resetAt)
        assertEquals(0.0, parseAntigravityQuota(response(JSONValue.NumLong(0))).single().buckets.single().remaining)
    }
    @Test fun malformedQuotaNeverBecomesZero() {
        assertFails { parseAntigravityQuota(response(JSONValue.Str("0"))) }
        assertFails { parseAntigravityQuota(response(JSONValue.NumDouble(1.5))) }
        assertFails { parseAntigravityQuota(emptyMap()) }
        val failure = assertFails { parseAntigravityQuota(response(JSONValue.NumLong(1), JSONValue.Str("bad-time"))) }
        assertIs<java.time.format.DateTimeParseException>(failure.cause)
    }

    @Test fun accountSnapshotSelectsMatchingModelGroupAndLowestWeeklyFallback() {
        val payload = mapOf(
            "enabled" to JSONValue.Bool(true),
            "observedAt" to JSONValue.Str("2026-12-07T09:00:00Z"),
            "groups" to JSONValue.Arr(
                listOf(
                    JSONValue.Obj(
                        mapOf(
                            "name" to JSONValue.Str("Gemini Models"),
                            "buckets" to JSONValue.Arr(
                                listOf(
                                    JSONValue.Obj(mapOf("id" to JSONValue.Str("gemini-weekly"), "name" to JSONValue.Str("Weekly Limit Remaining"), "window" to JSONValue.Str("weekly"), "remainingFraction" to JSONValue.NumDouble(0.84))),
                                    JSONValue.Obj(mapOf("id" to JSONValue.Str("gemini-5h"), "name" to JSONValue.Str("Five Hour Limit Remaining"), "window" to JSONValue.Str("5h"), "remainingFraction" to JSONValue.NumDouble(0.62))),
                                ),
                            ),
                        ),
                    ),
                    JSONValue.Obj(
                        mapOf(
                            "name" to JSONValue.Str("Claude and GPT models"),
                            "buckets" to JSONValue.Arr(
                                listOf(
                                    JSONValue.Obj(mapOf("id" to JSONValue.Str("3p-weekly"), "name" to JSONValue.Str("Weekly Limit Remaining"), "window" to JSONValue.Str("weekly"), "remainingFraction" to JSONValue.NumDouble(0.95))),
                                    JSONValue.Obj(mapOf("id" to JSONValue.Str("3p-5h"), "name" to JSONValue.Str("Five Hour Limit Remaining"), "window" to JSONValue.Str("5h"), "remainingFraction" to JSONValue.NumDouble(0.91))),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val snapshot = com.remodex.mobile.core.model.decodeAntigravityAccountSnapshot(payload)
        assertTrue(snapshot.enabled)
        assertEquals(84, snapshot.weeklyBucketForModel("antigravity/gemini-4-neon")?.remainingPercent)
        assertEquals(62, snapshot.fiveHourBucketForModel("antigravity/gemini-4-neon")?.remainingPercent)
        assertEquals(95, snapshot.weeklyBucketForModel("antigravity/claude-sonnet-5.5")?.remainingPercent)
        assertEquals(91, snapshot.fiveHourBucketForModel("antigravity/claude-sonnet-5.5")?.remainingPercent)
        // Overview (no model) surfaces the lowest remaining weekly group (84% < 95%).
        assertEquals(84, snapshot.weeklyBucketForModel(null)?.remainingPercent)

        val disabled = com.remodex.mobile.core.model.decodeAntigravityAccountSnapshot(mapOf("enabled" to JSONValue.Bool(false)))
        assertFalse(disabled.enabled)
        assertTrue(disabled.groups.isEmpty())
    }

    @Test fun disabledFiveHourBucketIsDecodedAndHeliumMapsToGeminiPool() {
        val payload = mapOf(
            "enabled" to JSONValue.Bool(true),
            "observedAt" to JSONValue.Str("2026-12-24T03:00:00Z"),
            "groups" to JSONValue.Arr(
                listOf(
                    JSONValue.Obj(
                        mapOf(
                            "name" to JSONValue.Str("Gemini Models"),
                            "description" to JSONValue.Str("Models within this group: Gemini Neon, Gemini Helium"),
                            "buckets" to JSONValue.Arr(
                                listOf(
                                    JSONValue.Obj(mapOf("id" to JSONValue.Str("gemini-weekly"), "name" to JSONValue.Str("Weekly"), "window" to JSONValue.Str("weekly"), "remainingFraction" to JSONValue.NumDouble(0.74))),
                                    JSONValue.Obj(mapOf("id" to JSONValue.Str("gemini-5h"), "name" to JSONValue.Str("5h"), "window" to JSONValue.Str("5h"), "remainingFraction" to JSONValue.NumDouble(0.93))),
                                ),
                            ),
                        ),
                    ),
                    JSONValue.Obj(
                        mapOf(
                            "name" to JSONValue.Str("Claude and GPT models"),
                            "description" to JSONValue.Str("Models within this group: Claude Opus 5.5, Claude Sonnet 5.5"),
                            "buckets" to JSONValue.Arr(
                                listOf(
                                    JSONValue.Obj(mapOf("id" to JSONValue.Str("3p-weekly"), "name" to JSONValue.Str("Weekly"), "window" to JSONValue.Str("weekly"), "remainingFraction" to JSONValue.NumLong(0))),
                                    JSONValue.Obj(mapOf("id" to JSONValue.Str("3p-5h"), "name" to JSONValue.Str("5h"), "window" to JSONValue.Str("5h"), "remainingFraction" to JSONValue.NumLong(1), "disabled" to JSONValue.Bool(true), "description" to JSONValue.Str("Weekly exhausted"))),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val snapshot = com.remodex.mobile.core.model.decodeAntigravityAccountSnapshot(payload)
        val gemini = snapshot.groupForModelExact("antigravity/gemini-helium-high")
        assertNotNull(gemini)
        assertEquals("Gemini", gemini.shortLabel)
        assertEquals("Gem", gemini.badgeCode)
        assertFalse(gemini.isExhausted)

        val claude = snapshot.groupForModelExact("antigravity/claude-opus-5-5-high")
        assertNotNull(claude)
        assertEquals("Claude / GPT", claude.shortLabel)
        assertEquals("Cla", claude.badgeCode)
        assertTrue(claude.fiveHourBucket!!.disabled)
        assertEquals("Weekly exhausted", claude.fiveHourBucket!!.description)
        assertEquals("3p-weekly", claude.bindingBucket?.id)
        assertTrue(claude.isExhausted)

        assertNull(snapshot.groupForModelExact(null))
    }
}
