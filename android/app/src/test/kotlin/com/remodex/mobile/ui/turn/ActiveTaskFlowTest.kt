package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.model.CodexPlanStep
import com.remodex.mobile.core.model.CodexPlanStepStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ActiveTaskFlowTest {

    @Test
    fun turnTokensKeepEveryDigitAcrossCarriesAndLargeCounts() {
        assertEquals("999", formatTurnTokenDigits(999L, Locale.CHINA))
        assertEquals("1,000", formatTurnTokenDigits(1_000L, Locale.CHINA))
        assertEquals("4,356,270", formatTurnTokenDigits(4_356_270L, Locale.US))
        assertEquals("4,356,271", formatTurnTokenDigits(4_356_271L, Locale.US))
        assertEquals("3.100.000.001", formatTurnTokenDigits(3_100_000_001L, Locale.GERMANY))
        assertEquals("9,223,372,036,854,775,807", formatTurnTokenDigits(Long.MAX_VALUE, Locale.US))
    }

    @Test
    fun summarizesAntigravityStepsProgressAndCompletion() {
        val inProgressSteps = listOf(
            CodexPlanStep(step = "Inspect codebase", status = CodexPlanStepStatus.completed),
            CodexPlanStep(step = "Implement task bar", status = CodexPlanStepStatus.inProgress),
            CodexPlanStep(step = "Run tests", status = CodexPlanStepStatus.pending),
        )
        val runningSummary = summarizeAntigravitySteps(inProgressSteps)
        assertEquals(1, runningSummary.completedCount)
        assertEquals(1, runningSummary.inProgressCount)
        assertEquals(3, runningSummary.totalCount)
        assertEquals("1/3", runningSummary.progressLabel)
        assertEquals("Implement task bar", runningSummary.activeStepTitle)
        assertTrue(runningSummary.hasInProgress)
        assertFalse(runningSummary.isAllCompleted)

        val doneSteps = listOf(
            CodexPlanStep(step = "Step 1", status = CodexPlanStepStatus.completed),
            CodexPlanStep(step = "Step 2", status = CodexPlanStepStatus.completed),
        )
        val doneSummary = summarizeAntigravitySteps(doneSteps)
        assertTrue(doneSummary.isAllCompleted)
        assertFalse(doneSummary.hasInProgress)
        assertEquals("2/2", doneSummary.progressLabel)
        assertEquals(1f, doneSummary.progressFraction, 0.0001f)
        assertNull(doneSummary.activeStepTitle)
    }

    @Test
    fun controlsActiveTaskProgressBarVisibilityAsSingleLiveStatusAnchor() {
        assertFalse(
            shouldShowActiveTaskProgressBar(
                isThreadRunning = false,
                footerInView = false,
                hasActiveSteps = true,
                waitingForAnswer = true,
            ),
        )
        assertTrue(
            shouldShowActiveTaskProgressBar(
                isThreadRunning = true,
                footerInView = true,
                hasActiveSteps = false,
                waitingForAnswer = false,
            ),
        )
        assertTrue(
            shouldShowActiveTaskProgressBar(
                isThreadRunning = true,
                footerInView = false,
                hasActiveSteps = false,
                waitingForAnswer = false,
            ),
        )
        assertTrue(
            shouldShowActiveTaskProgressBar(
                isThreadRunning = true,
                footerInView = true,
                hasActiveSteps = true,
                waitingForAnswer = false,
            ),
        )
    }

    @Test
    fun extractsCleanLiveHeadlineFromReasoningSummary() {
        assertEquals(
            "Check Codex plan tray alignment",
            summarizeReasoningLiveHeadline("\n**Check Codex plan tray alignment**\nDetailed reasoning body"),
        )
        assertEquals(
            "Inspecting files",
            summarizeReasoningLiveHeadline("### Inspecting files"),
        )
        assertEquals("", summarizeReasoningLiveHeadline("   \n  "))
    }

    @Test
    fun timelinePresentationExtractsActiveStepsForBothCodexAndAntigravity() {
        val builder = com.remodex.mobile.ui.agent.TimelinePresentationBuilder()
        val codexPlanMsg = com.remodex.mobile.core.model.CodexMessage(
            id = "m-plan-1",
            threadId = "codex-thread-1",
            role = com.remodex.mobile.core.model.CodexMessageRole.system,
            kind = com.remodex.mobile.core.model.CodexMessageKind.plan,
            turnId = "turn-1",
            text = "",
            createdAt = java.time.Instant.now(),
            planState = com.remodex.mobile.core.model.CodexPlanState(
                steps = listOf(
                    CodexPlanStep(step = "Audit UI", status = CodexPlanStepStatus.completed),
                    CodexPlanStep(step = "Refactor tray", status = CodexPlanStepStatus.inProgress),
                ),
            ),
        )
        val presentation = builder.build(
            messages = listOf(codexPlanMsg),
            running = true,
            activeTurnId = "turn-1",
        )
        assertEquals(2, presentation.activeAntigravitySteps.size)
        assertEquals("Refactor tray", summarizeAntigravitySteps(presentation.activeAntigravitySteps).activeStepTitle)
    }

    @Test
    fun formatsActiveTaskElapsedDurationsCleanly() {
        assertEquals("0s", formatActiveTaskElapsed(-100L))
        assertEquals("14s", formatActiveTaskElapsed(14_900L))
        assertEquals("2m 5s", formatActiveTaskElapsed(125_000L))
        assertEquals("1h 2m", formatActiveTaskElapsed(3_720_000L))
    }

    @Test
    fun keepsRunningTaskStartTimestampStableAcrossTransientNullsAndExit() {
        assertEquals(
            1_000L,
            resolveStableTaskStartMs(
                isThreadRunning = true,
                incomingStartMs = 1_000L,
                cachedStartMs = null,
            ),
        )
        assertEquals(
            1_000L,
            resolveStableTaskStartMs(
                isThreadRunning = true,
                incomingStartMs = null,
                cachedStartMs = 1_000L,
            ),
        )
        assertEquals(
            2_500L,
            resolveStableTaskStartMs(
                isThreadRunning = true,
                incomingStartMs = 2_500L,
                cachedStartMs = 1_000L,
            ),
        )
        assertEquals(
            2_500L,
            resolveStableTaskStartMs(
                isThreadRunning = false,
                incomingStartMs = null,
                cachedStartMs = 2_500L,
            ),
        )
    }
}
