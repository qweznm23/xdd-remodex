package com.remodex.mobile.ui.shell

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.core.model.PendingStructuredInputQuestion
import com.remodex.mobile.core.model.PendingStructuredInputRequest
import com.remodex.mobile.data.ConversationQuestionCodec
import com.remodex.mobile.ui.theme.RemodexModalBottomSheet
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.theme.RemodexSheetScaffold
import com.remodex.mobile.ui.turn.QuestionDraft

/** One form: all questions, choices and free text are directly available in this bottom sheet. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StructuredInputDialog(
    request: PendingStructuredInputRequest,
    draft: QuestionDraft,
    onSubmit: (Map<String, List<String>>) -> Unit,
    onDismiss: () -> Unit,
    onSkip: (() -> Unit)? = null,
) {
    val scrollState = rememberScrollState()
    val busy = draft.sending != null
    val failure = draft.failure
    var showDetails by remember(failure) { mutableStateOf(false) }
    val typed = draft.typed
    val selected = draft.selected
    val skipped = draft.skipped
    val payload = buildStructuredInputAnswersPayload(request.questions, typed, selected, skipped.keys)
    val answeredCount = countAnsweredStructuredQuestions(request.questions, typed, selected, skipped.keys)
    val total = request.questions.size
    val subtitle = if (total > 1) stringResource(R.string.questions_answered_progress, answeredCount, total) else null

    RemodexModalBottomSheet(
        onDismissRequest = onDismiss,
        detent = RemodexSheetDetent.FullHeight,
    ) {
        RemodexSheetScaffold(
            title = stringResource(R.string.questions_title),
            subtitle = subtitle,
            closeContentDescription = stringResource(R.string.questions_close),
            onCloseClick = onDismiss,
            showHeaderDivider = scrollState.canScrollBackward,
            maxHeightFraction = RemodexSheetDetent.FullHeight.maxHeightFraction,
            footer = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (failure != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.questions_send_failed),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            TextButton(onClick = { showDetails = !showDetails }) {
                                Text(stringResource(R.string.questions_error_details))
                            }
                        }
                        if (showDetails) {
                            Text(
                                failure.message ?: failure.javaClass.name,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.heightIn(max = 80.dp).verticalScroll(rememberScrollState()),
                            )
                        }
                    }
                    if (answeredCount in 1 until total) {
                        Text(
                            stringResource(R.string.questions_omit_notice, total - answeredCount),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (onSkip != null) {
                            OutlinedButton(
                                enabled = !busy,
                                onClick = onSkip,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                if (draft.sending == "skip") QuestionSendingIndicator()
                                else Text(stringResource(R.string.questions_skip))
                            }
                        }
                        Button(
                            enabled = !busy && payload != null,
                            onClick = { payload?.let(onSubmit) },
                            modifier = Modifier.weight(if (onSkip != null) 1.35f else 1f),
                        ) {
                            if (draft.sending == "submit") QuestionSendingIndicator()
                            else Text(stringResource(R.string.structured_input_send))
                        }
                    }
                }
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (request.questions.size > 1) {
                    LinearProgressIndicator(
                        progress = { answeredCount.toFloat() / total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                request.questions.forEachIndexed { index, question ->
                    key(question.id) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) questionBody@{
                            val omitted = skipped.containsKey(question.id)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = (if (total > 1) "${index + 1}. " else "") +
                                        question.question.ifBlank { question.header },
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f),
                                    color = if (omitted) MaterialTheme.colorScheme.onSurfaceVariant else LocalContentColor.current,
                                )
                                if (total > 1) {
                                    TextButton(
                                        onClick = {
                                            if (omitted) skipped.remove(question.id)
                                            else skipped[question.id] = true
                                        },
                                        enabled = !busy,
                                    ) {
                                        Text(stringResource(if (omitted) R.string.questions_restore else R.string.questions_omit))
                                    }
                                }
                            }
                            if (omitted) return@questionBody
                            if (question.options.isNotEmpty()) {
                                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    question.options.forEachIndexed { optionIndex, option ->
                                        val chosen = selected[question.id] == option.label && typed[question.id].isNullOrBlank()
                                        SegmentedListItem(
                                            selected = chosen,
                                            onClick = {
                                                selected[question.id] = option.label
                                                typed[question.id] = ""
                                            },
                                            enabled = !busy,
                                            shapes = ListItemDefaults.segmentedShapes(optionIndex, question.options.size),
                                            supportingContent = option.description?.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                                            leadingContent = { RadioButton(selected = chosen, onClick = null, enabled = !busy) },
                                        ) { Text(option.label) }
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = typed[question.id].orEmpty(),
                                onValueChange = {
                                    typed[question.id] = it
                                    selected.remove(question.id)
                                },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                                placeholder = {
                                    Text(
                                        stringResource(R.string.questions_input_hint),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                },
                                minLines = 1,
                                maxLines = 5,
                                visualTransformation = if (shouldMaskStructuredInput(question)) {
                                    PasswordVisualTransformation()
                                } else {
                                    VisualTransformation.None
                                },
                                keyboardOptions = KeyboardOptions(
                                    capitalization = if (shouldMaskStructuredInput(question)) {
                                        KeyboardCapitalization.None
                                    } else {
                                        KeyboardCapitalization.Sentences
                                    },
                                    autoCorrectEnabled = !shouldMaskStructuredInput(question),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuestionSendingIndicator() {
    CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
}

internal fun countAnsweredStructuredQuestions(
    questions: List<PendingStructuredInputQuestion>,
    typedAnswersByQuestionId: Map<String, String>,
    selectedOptionByQuestionId: Map<String, String>,
    skipped: Set<String> = emptySet(),
): Int = questions.count { it.id !in skipped && hasStructuredInputAnswer(it, typedAnswersByQuestionId, selectedOptionByQuestionId) }

internal fun buildStructuredInputAnswersPayload(
    questions: List<PendingStructuredInputQuestion>,
    typedAnswersByQuestionId: Map<String, String>,
    selectedOptionByQuestionId: Map<String, String>,
    skipped: Set<String> = emptySet(),
): Map<String, List<String>>? {
    var hasAnswer = false
    val payload = questions.associate { question ->
        val answer = if (question.id in skipped) null
            else structuredAnswer(question.id, typedAnswersByQuestionId, selectedOptionByQuestionId)
        if (answer != null) hasAnswer = true
        question.id to listOf(answer ?: ConversationQuestionCodec.SKIPPED_ANSWER)
    }
    return payload.takeIf { hasAnswer }
}

private fun structuredAnswer(id: String, typed: Map<String, String>, selected: Map<String, String>): String? =
    typed[id]?.trim()?.takeIf { it.isNotEmpty() } ?: selected[id]?.trim()?.takeIf { it.isNotEmpty() }

internal fun hasStructuredInputAnswer(
    question: PendingStructuredInputQuestion,
    typedAnswersByQuestionId: Map<String, String>,
    selectedOptionByQuestionId: Map<String, String>,
): Boolean = structuredAnswer(question.id, typedAnswersByQuestionId, selectedOptionByQuestionId) != null

internal fun shouldMaskStructuredInput(question: PendingStructuredInputQuestion): Boolean {
    if (question.isSecret) return true
    val text = listOf(question.header, question.question, question.id).joinToString(" ").lowercase()
    return listOf(
        "password",
        "passcode",
        "api key",
        "token",
        "secret",
        "credential",
        "credentials",
    ).any { it in text }
}
