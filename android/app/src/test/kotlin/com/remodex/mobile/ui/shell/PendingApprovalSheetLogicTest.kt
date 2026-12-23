package com.remodex.mobile.ui.shell

import com.remodex.mobile.core.model.PendingApprovalRequest
import com.remodex.mobile.core.model.PendingStructuredInputQuestion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PendingApprovalSheetLogicTest {
    @Test
    fun classifiesCommandFileToolAndGenericRequests() {
        assertEquals(
            ApprovalVisualCategory.Command,
            classifyApprovalVisualCategory("item/commandExecution/requestApproval", "git status"),
        )
        assertEquals(
            ApprovalVisualCategory.FileChange,
            classifyApprovalVisualCategory("item/fileChange/requestApproval", null),
        )
        assertEquals(
            ApprovalVisualCategory.Tool,
            classifyApprovalVisualCategory("item/mcpTool/requestApproval", null),
        )
        assertEquals(
            ApprovalVisualCategory.Generic,
            classifyApprovalVisualCategory("custom/check", null),
        )
    }

    @Test
    fun sanitizesDenyInstructionsAndFormatsMinimizedSummary() {
        assertNull(sanitizeDenyInstructions("   \n\t "))
        assertEquals("Use rg instead", sanitizeDenyInstructions("  Use rg instead  "))

        val request = PendingApprovalRequest(
            id = "req-1",
            method = "item/commandExecution/requestApproval",
            threadId = "antigravity:desktop:1",
            turnId = null,
            itemId = null,
            command = "rm -rf build",
            reason = "Run command: rm -rf build",
        )
        assertEquals("Build fix · rm -rf build", approvalBannerSummary(request, "Build fix"))
    }

    @Test
    fun countsAnsweredQuestionsAcrossTypedAndSelectedMaps() {
        val questions = listOf(
            PendingStructuredInputQuestion(id = "q1", header = "H1", question = "Q1"),
            PendingStructuredInputQuestion(id = "q2", header = "H2", question = "Q2"),
            PendingStructuredInputQuestion(id = "q3", header = "H3", question = "Q3"),
        )
        assertEquals(
            2,
            countAnsweredStructuredQuestions(
                questions = questions,
                typedAnswersByQuestionId = mapOf("q1" to "custom", "q3" to "  "),
                selectedOptionByQuestionId = mapOf("q2" to "Option A"),
            ),
        )
    }
}
