package com.remodex.mobile.ui.shell

import com.remodex.mobile.core.model.PendingStructuredInputQuestion
import com.remodex.mobile.data.ConversationQuestionCodec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StructuredInputDialogLogicTest {
    @Test
    fun buildStructuredInputAnswersPayload_prefersTypedAnswersAndTrimsWhitespace() {
        val questions =
            listOf(
                PendingStructuredInputQuestion(
                    id = "mode",
                    header = "Mode",
                    question = "Pick a mode",
                    options = emptyList(),
                ),
                PendingStructuredInputQuestion(
                    id = "name",
                    header = "Name",
                    question = "Choose a label",
                    options = emptyList(),
                ),
            )

        val payload =
            buildStructuredInputAnswersPayload(
                questions = questions,
                typedAnswersByQuestionId = mapOf("mode" to "  fast  "),
                selectedOptionByQuestionId = mapOf("name" to "  stable "),
            )

        assertEquals(
            mapOf(
                "mode" to listOf("fast"),
                "name" to listOf("stable"),
            ),
            payload,
        )
    }

    @Test
    fun partialAnswersExplicitlySkipMissingQuestions() {
        val questions =
            listOf(
                PendingStructuredInputQuestion(
                    id = "mode",
                    header = "Mode",
                    question = "Pick a mode",
                    options = emptyList(),
                ),
                PendingStructuredInputQuestion(
                    id = "name",
                    header = "Name",
                    question = "Choose a label",
                    options = emptyList(),
                ),
            )

        val payload =
            buildStructuredInputAnswersPayload(
                questions = questions,
                typedAnswersByQuestionId = mapOf("mode" to "fast"),
                selectedOptionByQuestionId = emptyMap(),
            )

        assertEquals(mapOf("mode" to listOf("fast"), "name" to listOf(ConversationQuestionCodec.SKIPPED_ANSWER)), payload)
    }

    @Test
    fun explicitSkipOverridesDraftUntilRestoredAndNeverSendsAnEmptyForm() {
        val questions = listOf("q0", "q1", "q2").map { PendingStructuredInputQuestion(it, "", "Choose") }
        val typed = mapOf("q0" to "private draft", "q1" to "  ")
        val selected = mapOf("q2" to "Yes")
        val skipped = setOf("q0")
        val skip = listOf(ConversationQuestionCodec.SKIPPED_ANSWER)
        assertEquals(mapOf("q0" to skip, "q1" to skip, "q2" to listOf("Yes")),
            buildStructuredInputAnswersPayload(questions, typed, selected, skipped))
        assertEquals(1, countAnsweredStructuredQuestions(questions, typed, selected, skipped))
        assertEquals(listOf("private draft"), buildStructuredInputAnswersPayload(questions, typed, selected)?.get("q0"))
        assertNull(buildStructuredInputAnswersPayload(questions, typed, selected, setOf("q0", "q2")))
        assertNull(buildStructuredInputAnswersPayload(questions, emptyMap(), emptyMap()))
        assertNull(buildStructuredInputAnswersPayload(emptyList(), typed, selected))
    }

    @Test
    fun shouldMaskStructuredInput_detectsSecretKeywords() {
        val secretQuestion =
            PendingStructuredInputQuestion(
                id = "token",
                header = "Credentials",
                question = "Enter the API token",
                options = emptyList(),
            )
        val regularQuestion =
            PendingStructuredInputQuestion(
                id = "topic",
                header = "Topic",
                question = "Pick a topic",
                options = emptyList(),
            )

        assertTrue(shouldMaskStructuredInput(secretQuestion))
        assertFalse(shouldMaskStructuredInput(regularQuestion))
    }
}
