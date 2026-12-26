package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.model.*
import kotlin.test.*

class AntigravityRuntimeControlsTest {
    private val models = listOf(
        CodexModelOption("codex", "codex", "Codex", "", true, emptyList(), null),
        CodexModelOption("antigravity/gemini", "antigravity/gemini", "Gemini", "", false, emptyList(), null),
    )
    private fun controls(thread: String?, selected: String) = buildRuntimeControlsState(models, false, selected, null,
        CodexAccessMode.entries.first(), null, "Loading", "Model", "None", "Auto", "Normal",
        ReasoningEffortTitleStrings("Low", "Medium", "High", "Extra"), threadId = thread)
    @Test fun newDraftCanChooseProviderButExistingThreadIsPinned() {
        assertEquals(2, controls(null, "codex").model.options.size)
        assertEquals(listOf("codex"), controls("native", "codex").model.options.map { it.id })
        val agy = controls("antigravity:native", "antigravity/gemini")
        assertEquals(listOf("antigravity/gemini"), agy.model.options.map { it.id })
        assertTrue(agy.isAntigravity)
        assertFalse(agy.serviceTier.enabled)
        assertTrue(agy.accessMode.enabled)
        assertFalse(agy.reasoningEffort.enabled)

        // An AGY thread whose model is missing/stale-Codex must never inherit a Codex model.
        val agyWithCodexFallback = controls("antigravity:desktop:null-model", "codex")
        assertTrue(agyWithCodexFallback.isAntigravity)
        assertEquals("antigravity/gemini", agyWithCodexFallback.model.selected.id)
        assertEquals(listOf("antigravity/gemini"), agyWithCodexFallback.model.options.map { it.id })

        // ThreadRuntimeSelection.resolve strictly isolates AGY and Codex defaults.
        val selection = com.remodex.mobile.services.ThreadRuntimeSelection(
            com.remodex.mobile.services.ThreadModelSelection("codex", "high"),
        )
        val agyThread = CodexThread(id = "antigravity:desktop:null-model", model = null)
        val codexThread = CodexThread(id = "codex-thread-1", model = null)
        val resolvedAgy = selection.resolve(agyThread.id, listOf(agyThread, codexThread), models)
        assertEquals("antigravity/gemini", resolvedAgy.modelId)
        assertNull(resolvedAgy.reasoningEffort)
        // Selecting an AGY model inside an AGY thread must not overwrite Codex global defaults.
        selection.select(agyThread.id, com.remodex.mobile.services.ThreadModelSelection("antigravity/gemini", null))
        val resolvedCodex = selection.resolve(codexThread.id, listOf(agyThread, codexThread), models)
        assertEquals("codex", resolvedCodex.modelId)
    }
    @Test fun antigravityModelsGroupThinkingLevelsLikeOfficialPicker() {
        val raw = listOf(
            TurnComposerRuntimeOption("antigravity/gemini-4-neon-high", "Gemini 4 Neon (High)"),
            TurnComposerRuntimeOption("antigravity/gemini-4-neon-xhigh", "Gemini 4 Neon (XHigh)"),
            TurnComposerRuntimeOption("antigravity/gemini-4-neon-low", "Gemini 4 Neon (Low)"),
            TurnComposerRuntimeOption("antigravity/gemini-4-neon-medium", "Gemini 4 Neon (Medium)"),
            TurnComposerRuntimeOption("antigravity/gemini-pro-orchestrator-neon", "Orchestrator (Neon)"),
            TurnComposerRuntimeOption("antigravity/gemini-pro-orchestrator", "Orchestrator (Carbon)"),
            TurnComposerRuntimeOption("antigravity/claude-sonnet-5-5-low", "Claude Sonnet 5.5 (Low)"),
            TurnComposerRuntimeOption("antigravity/claude-sonnet-5-5-high", "Claude Sonnet 5.5 (High)"),
        )
        val families = groupAntigravityModelOptions(raw)
        assertEquals(
            listOf("Gemini 4 Neon", "Orchestrator (Neon)", "Orchestrator (Carbon)", "Claude Sonnet 5.5"),
            families.map { it.displayName },
        )
        assertEquals(listOf("low", "medium", "high", "xhigh"), families[0].variants.map { it.effortKey })
        assertEquals(listOf("Low", "Medium", "High", "Extra"), families[0].variants.map { it.effortLabel })
        assertEquals("antigravity/claude-sonnet-5-5-high", families[3].pickOptionForEffort("high").id)
        assertEquals("antigravity/claude-sonnet-5-5-high", families[3].pickOptionForEffort("xhigh").id)
        assertEquals("antigravity/claude-sonnet-5-5-low", families[3].pickOptionForEffort("low").id)
        assertFalse(families[0].isOrchestrator)
        assertTrue(families[1].isOrchestrator)
        assertTrue(families[2].isOrchestrator)
    }

    @Test fun antigravityModelsGroupExtendedEffortVariantsAndMetadata() {
        val raw = listOf(
            TurnComposerRuntimeOption(
                id = "antigravity/gemini-4-max",
                label = "Gemini 4 Pro (Max)",
                detail = "Deepest reasoning",
                badge = "Preview",
            ),
            TurnComposerRuntimeOption(
                id = "antigravity/gemini-4-extra",
                label = "Gemini 4 Pro (Extra High)",
                isDefault = true,
            ),
            TurnComposerRuntimeOption(
                id = "antigravity/gemini-4-minimal",
                label = "Gemini 4 Pro (Minimal)",
            ),
            TurnComposerRuntimeOption(
                id = "antigravity/gemini-4-low",
                label = "Gemini 4 Pro (Low)",
            ),
        )
        val families = groupAntigravityModelOptions(raw)
        assertEquals(1, families.size)
        val family = families.single()
        assertEquals("Gemini 4 Pro", family.displayName)
        assertEquals("Preview", family.badge)
        assertEquals("Deepest reasoning", family.detail)
        assertTrue(family.isDefault)
        assertEquals(listOf("minimal", "low", "xhigh", "max"), family.variants.map { it.effortKey })
        assertEquals(listOf("Minimal", "Low", "Extra", "Max"), family.variants.map { it.effortLabel })
    }

    @Test fun antigravityModelQuotaStatusMatchesGroupAndExhaustionState() {
        val resetAt = java.time.Instant.parse("2026-12-24T10:00:00Z")
        val snapshot = AntigravityAccountSnapshot(
            enabled = true,
            groups = listOf(
                AntigravityQuotaGroup(
                    name = "Gemini Models",
                    buckets = listOf(
                        AntigravityQuotaBucket(name = "5h", remaining = 0.0, resetAt = resetAt, window = "5h"),
                        AntigravityQuotaBucket(name = "Weekly", remaining = 0.6, resetAt = resetAt, window = "weekly"),
                    ),
                ),
                AntigravityQuotaGroup(
                    name = "Claude & GPT",
                    buckets = listOf(
                        AntigravityQuotaBucket(name = "Weekly", remaining = 0.12, resetAt = resetAt, window = "weekly"),
                    ),
                ),
            ),
        )
        val geminiStatus = resolveAntigravityModelQuotaStatus(snapshot, "antigravity/gemini-4-neon-high")
        assertNotNull(geminiStatus)
        assertTrue(geminiStatus.isExhausted)
        assertTrue(geminiStatus.isLow)
        assertEquals(0, geminiStatus.remainingPercent)
        assertEquals(resetAt, geminiStatus.resetAt)
        assertEquals("Gemini", geminiStatus.groupShortLabel)
        assertTrue(geminiStatus.bindingIsFiveHour)

        val claudeStatus = resolveAntigravityModelQuotaStatus(snapshot, "antigravity/claude-sonnet-5-5-high")
        assertNotNull(claudeStatus)
        assertFalse(claudeStatus.isExhausted)
        assertTrue(claudeStatus.isLow)
        assertEquals(12, claudeStatus.remainingPercent)
        assertEquals("Claude / GPT", claudeStatus.groupShortLabel)
        assertTrue(claudeStatus.bindingIsWeekly)

        assertNull(resolveAntigravityModelQuotaStatus(snapshot.copy(enabled = false), "antigravity/gemini-4-neon-high"))
    }

    @Test fun modelSheetTierAndEffortDescriptionsCoverAllLevels() {
        assertEquals(
            com.remodex.mobile.ui.theme.RemodexSheetHeightTier.Small,
            estimateModelSheetTier(visibleItemCount = 3, hasBothProviders = false, hasBottomAdjustments = false),
        )
        assertEquals(
            com.remodex.mobile.ui.theme.RemodexSheetHeightTier.Medium,
            estimateModelSheetTier(visibleItemCount = 5, hasBothProviders = true, hasBottomAdjustments = true),
        )
        assertEquals(
            com.remodex.mobile.ui.theme.RemodexSheetHeightTier.Large,
            estimateModelSheetTier(visibleItemCount = 9, hasBothProviders = true, hasBottomAdjustments = true),
        )

        val codexEfforts = listOf(
            TurnComposerRuntimeOption(TURN_COMPOSER_RUNTIME_AUTO_ID, "Auto"),
            TurnComposerRuntimeOption("low", "Low"),
            TurnComposerRuntimeOption("high", "High"),
        )
        assertEquals(
            "High",
            resolveCodexActiveEffortLabel(
                TurnComposerRuntimeSelectorState(selected = codexEfforts[2], options = codexEfforts),
                pendingEffort = null,
            ),
        )
        assertEquals(
            "Low",
            resolveCodexActiveEffortLabel(
                TurnComposerRuntimeSelectorState(selected = codexEfforts[2], options = codexEfforts),
                pendingEffort = "low",
            ),
        )
        assertNull(
            resolveCodexActiveEffortLabel(
                TurnComposerRuntimeSelectorState(selected = codexEfforts[0], options = codexEfforts),
                pendingEffort = null,
            ),
        )
        assertEquals(ModelBrand.Gemini, resolveModelBrand("antigravity/gemini-4-neon-high", "Gemini Neon"))
        assertEquals(ModelBrand.Claude, resolveModelBrand("antigravity/claude-sonnet-5-5-high", "Claude Sonnet 5.5"))
        assertEquals(ModelBrand.OpenAi, resolveModelBrand("gpt-5.4", "GPT-5.4"))
        assertNull(filterModelBadge("New"))
        assertNull(filterModelBadge("Default"))
        assertEquals("Preview", filterModelBadge("Preview"))
        assertEquals("Beta", filterModelBadge("Beta"))
    }

    @Test fun unsupportedQueueDoesNotClearDraftOrDisableTyping() {
        val state = TurnComposerModel(draftText = "next message", threadRunning = true, allowRunningQueue = false)
        assertFalse(state.derive().canSend)
        assertTrue(state.derive().canEditText)
        assertTrue(state.copy(threadRunning = false).derive().canSend)
    }

    @Test fun chatQuotaBadgeFollowsSelectedAgyPoolAndCodexTightestWindow() {
        val snapshot = AntigravityAccountSnapshot(
            enabled = true,
            groups = listOf(
                AntigravityQuotaGroup(
                    name = "Gemini Models",
                    buckets = listOf(
                        AntigravityQuotaBucket(name = "Weekly", remaining = 0.74, resetAt = null, window = "weekly"),
                        AntigravityQuotaBucket(name = "5h", remaining = 0.93, resetAt = null, window = "5h"),
                    ),
                ),
                AntigravityQuotaGroup(
                    name = "Claude and GPT models",
                    buckets = listOf(
                        AntigravityQuotaBucket(name = "Weekly", remaining = 0.0, resetAt = null, window = "weekly"),
                        AntigravityQuotaBucket(name = "5h", remaining = 1.0, resetAt = null, window = "5h", disabled = true),
                    ),
                ),
            ),
        )
        val geminiBadge = resolveChatQuotaBadgeDisplay(
            isAntigravity = true,
            activeAgyModelId = "antigravity/gemini-4-neon-high",
            agySnapshot = snapshot,
            codexWeekly = null,
            codexFiveHour = null,
        )
        assertEquals(74, geminiBadge.percent)
        assertEquals(ModelBrand.Gemini, geminiBadge.brand)
        assertFalse(geminiBadge.isExhausted)
        assertFalse(geminiBadge.isLow)

        val claudeBadge = resolveChatQuotaBadgeDisplay(
            isAntigravity = true,
            activeAgyModelId = "antigravity/claude-opus-5-5-high",
            agySnapshot = snapshot,
            codexWeekly = null,
            codexFiveHour = null,
        )
        assertEquals(0, claudeBadge.percent)
        assertEquals(ModelBrand.Claude, claudeBadge.brand)
        assertTrue(claudeBadge.isExhausted)

        val codexBadge = resolveChatQuotaBadgeDisplay(
            isAntigravity = false,
            activeAgyModelId = null,
            agySnapshot = snapshot,
            codexWeekly = com.remodex.mobile.core.model.CodexRateLimitWindow(usedPercent = 15, windowDurationMins = 10080),
            codexFiveHour = com.remodex.mobile.core.model.CodexRateLimitWindow(usedPercent = 92, windowDurationMins = 300),
        )
        assertEquals(8, codexBadge.percent)
        assertEquals(ModelBrand.OpenAi, codexBadge.brand)
        assertTrue(codexBadge.isLow)
        assertFalse(codexBadge.isExhausted)
    }
}
