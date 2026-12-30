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
        // Orchestrator models stay directly in the main model list with single non-effort variants.
        assertEquals(1, families[1].variants.size)
        assertNull(families[1].variants.single().effortKey)
        assertEquals(1, families[2].variants.size)
        assertNull(families[2].variants.single().effortKey)
    }

    @Test fun effortVisualTiersScaleFromCalmToOverdrive() {
        assertEquals(EffortVisualTier.Calm, resolveEffortVisualTier("minimal", index = 0, totalCount = 5))
        assertEquals(EffortVisualTier.Calm, resolveEffortVisualTier("low", index = 1, totalCount = 5))
        assertEquals(EffortVisualTier.Balanced, resolveEffortVisualTier("medium", index = 2, totalCount = 5))
        assertEquals(EffortVisualTier.Focused, resolveEffortVisualTier("high", index = 3, totalCount = 5))
        assertEquals(EffortVisualTier.Blazing, resolveEffortVisualTier("xhigh", index = 4, totalCount = 5))
        assertEquals(EffortVisualTier.Blazing, resolveEffortVisualTier("extra_high", index = 4, totalCount = 5))
        assertEquals(EffortVisualTier.Overdrive, resolveEffortVisualTier("max", index = 5, totalCount = 6))
        assertEquals(EffortVisualTier.Overdrive, resolveEffortVisualTier("ultra", index = 5, totalCount = 6))

        // Unknown custom tier names fall back cleanly to normalized slider position.
        assertEquals(EffortVisualTier.Calm, resolveEffortVisualTier("tier_a", index = 0, totalCount = 5))
        assertEquals(EffortVisualTier.Balanced, resolveEffortVisualTier("tier_b", index = 2, totalCount = 5))
        assertEquals(EffortVisualTier.Focused, resolveEffortVisualTier("tier_c", index = 3, totalCount = 5))
        assertEquals(EffortVisualTier.Overdrive, resolveEffortVisualTier("tier_e", index = 4, totalCount = 5))

        assertFalse(EffortVisualTier.Calm.continuousMotion)
        assertFalse(EffortVisualTier.Balanced.continuousMotion)
        assertTrue(EffortVisualTier.Focused.continuousMotion)
        assertTrue(EffortVisualTier.Blazing.continuousMotion)
        assertTrue(EffortVisualTier.Overdrive.continuousMotion)
        assertEquals(0, EffortVisualTier.Focused.particleCount)
        assertTrue(EffortVisualTier.Blazing.particleCount > 0)
        assertTrue(EffortVisualTier.Overdrive.particleCount > EffortVisualTier.Blazing.particleCount)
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

    @Test fun chatQuotaBadgeShowsWeeklyNormallyAndExpandsDualOnlyWhenFiveHourLow() {
        val snapshot = AntigravityAccountSnapshot(
            enabled = true,
            groups = listOf(
                AntigravityQuotaGroup(
                    name = "Gemini Models",
                    buckets = listOf(
                        AntigravityQuotaBucket(name = "Weekly", remaining = 0.94, resetAt = null, window = "weekly"),
                        AntigravityQuotaBucket(name = "5h", remaining = 0.83, resetAt = null, window = "5h"),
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
        // Healthy 5h (83%) + Weekly (94%) -> single circle showing Weekly 94%, NOT 83%!
        val geminiHealthy = resolveChatQuotaBadgeDisplay(
            isAntigravity = true,
            activeAgyModelId = "antigravity/gemini-4-neon-high",
            agySnapshot = snapshot,
            codexWeekly = null,
            codexFiveHour = null,
        )
        assertEquals(94, geminiHealthy.percent)
        assertNull(geminiHealthy.secondaryWeeklyPercent)
        assertFalse(geminiHealthy.isDualCapsule)
        assertEquals(ModelBrand.Gemini, geminiHealthy.brand)
        assertFalse(geminiHealthy.isExhausted)
        assertFalse(geminiHealthy.isLow)

        // Weekly exhausted (0%) with disabled 5h -> single circle showing 0%, NOT dual "0 · 0".
        val claudeExhausted = resolveChatQuotaBadgeDisplay(
            isAntigravity = true,
            activeAgyModelId = "antigravity/claude-opus-5-5-high",
            agySnapshot = snapshot,
            codexWeekly = null,
            codexFiveHour = null,
        )
        assertEquals(0, claudeExhausted.percent)
        assertNull(claudeExhausted.secondaryWeeklyPercent)
        assertFalse(claudeExhausted.isDualCapsule)
        assertEquals(ModelBrand.Claude, claudeExhausted.brand)
        assertTrue(claudeExhausted.isExhausted)

        // 5h low (8% <= 20%) while Weekly still has 85% -> morphs into dual capsule "8 · 85"!
        val codexFiveHourLow = resolveChatQuotaBadgeDisplay(
            isAntigravity = false,
            activeAgyModelId = null,
            agySnapshot = snapshot,
            codexWeekly = com.remodex.mobile.core.model.CodexRateLimitWindow(usedPercent = 15, windowDurationMins = 10080),
            codexFiveHour = com.remodex.mobile.core.model.CodexRateLimitWindow(usedPercent = 92, windowDurationMins = 300),
        )
        assertEquals(8, codexFiveHourLow.percent)
        assertEquals(85, codexFiveHourLow.secondaryWeeklyPercent)
        assertTrue(codexFiveHourLow.isDualCapsule)
        assertEquals(ModelBrand.OpenAi, codexFiveHourLow.brand)
        assertTrue(codexFiveHourLow.isLow)
        assertFalse(codexFiveHourLow.isExhausted)

        // 5h exhausted (0%) while Weekly still has 94% -> dual capsule "0 · 94" with exhausted alert!
        val codexFiveHourZero = resolveChatQuotaBadgeDisplay(
            isAntigravity = false,
            activeAgyModelId = null,
            agySnapshot = null,
            codexWeekly = com.remodex.mobile.core.model.CodexRateLimitWindow(usedPercent = 6, windowDurationMins = 10080),
            codexFiveHour = com.remodex.mobile.core.model.CodexRateLimitWindow(usedPercent = 100, windowDurationMins = 300),
        )
        assertEquals(0, codexFiveHourZero.percent)
        assertEquals(94, codexFiveHourZero.secondaryWeeklyPercent)
        assertTrue(codexFiveHourZero.isDualCapsule)
        assertTrue(codexFiveHourZero.isExhausted)
        assertFalse(codexFiveHourZero.isLow)
    }

    @Test fun quickEffortContextSupportsCodexAndMultiVariantAgyWhileSkippingOrchestrator() {
        val agyModels = listOf(
            TurnComposerRuntimeOption("antigravity/gemini-4-neon-low", "Gemini 4 Neon (Low)"),
            TurnComposerRuntimeOption("antigravity/gemini-4-neon-high", "Gemini 4 Neon (High)"),
            TurnComposerRuntimeOption("antigravity/gemini-4-neon-xhigh", "Gemini 4 Neon (Extra)"),
            TurnComposerRuntimeOption("antigravity/gemini-pro-orchestrator-neon", "Orchestrator (Neon)"),
        )
        val agyMultiRuntime = TurnComposerRuntimeControlsState(
            isAntigravity = true,
            model = TurnComposerRuntimeSelectorState(selected = agyModels[1], options = agyModels),
        )
        val agyCtx = resolveQuickEffortContext(agyMultiRuntime)
        assertTrue(agyCtx.canShowPopup)
        assertTrue(agyCtx.hasEffortSlider)
        assertFalse(agyCtx.hasFastToggle)
        assertEquals("Gemini 4 Neon", agyCtx.modelTitle)
        assertEquals("high", agyCtx.selectedEffortId)
        assertEquals(1, agyCtx.selectedEffortIndex)
        assertEquals("antigravity/gemini-4-neon-xhigh", agyCtx.agyVariantByEffortId["xhigh"]?.id)

        // Single-variant Orchestrator has neither effort slider nor Fast toggle -> falls back to main picker.
        val agyOrchestratorRuntime = TurnComposerRuntimeControlsState(
            isAntigravity = true,
            model = TurnComposerRuntimeSelectorState(selected = agyModels[3], options = agyModels),
        )
        val orchCtx = resolveQuickEffortContext(agyOrchestratorRuntime)
        assertFalse(orchCtx.canShowPopup)
        assertFalse(orchCtx.hasEffortSlider)

        // Codex exposes both effort slider and mini Fast toggle.
        val codexEfforts = listOf(
            TurnComposerRuntimeOption(TURN_COMPOSER_RUNTIME_AUTO_ID, "自动"),
            TurnComposerRuntimeOption("low", "低"),
            TurnComposerRuntimeOption("high", "高"),
        )
        val codexTiers = listOf(
            TurnComposerRuntimeOption(TURN_COMPOSER_RUNTIME_AUTO_ID, "标准"),
            TurnComposerRuntimeOption("fast", "快速"),
        )
        val codexRuntime = TurnComposerRuntimeControlsState(
            isAntigravity = false,
            model = TurnComposerRuntimeSelectorState(
                selected = TurnComposerRuntimeOption("gpt-5.4", "GPT-5.4"),
                options = listOf(TurnComposerRuntimeOption("gpt-5.4", "GPT-5.4")),
            ),
            reasoningEffort = TurnComposerRuntimeSelectorState(selected = codexEfforts[2], options = codexEfforts),
            serviceTier = TurnComposerRuntimeSelectorState(selected = codexTiers[1], options = codexTiers),
            serviceTierKnown = true,
        )
        val codexCtx = resolveQuickEffortContext(codexRuntime)
        assertTrue(codexCtx.canShowPopup)
        assertTrue(codexCtx.hasEffortSlider)
        assertTrue(codexCtx.hasFastToggle)
        assertEquals(listOf("low", "high"), codexCtx.effortOptions.map { it.id })
        assertEquals("fast", codexCtx.selectedTierId)
        assertTrue(MODEL_SHEET_HALF_SCREEN_MAX_FRACTION in 0.48f..0.55f)
    }
}
