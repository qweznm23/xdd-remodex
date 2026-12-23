package com.remodex.mobile.ui.shell

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.core.model.PendingStructuredInputQuestion
import com.remodex.mobile.core.model.PendingStructuredInputRequest
import com.remodex.mobile.ui.theme.RemodexModalBottomSheet
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.theme.RemodexSheetScaffold
import kotlinx.coroutines.launch

/** One form: all questions, choices and free text are directly available in this bottom sheet. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun StructuredInputDialog(
    request: PendingStructuredInputRequest,
    onSubmit: suspend (Map<String, List<String>>) -> Unit,
    onDismiss: () -> Unit,
    onSkip: (suspend () -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    var busy by remember(request.id) { mutableStateOf(false) }
    var submitted by remember(request.id) { mutableStateOf(false) }
    var failure by remember(request.id) { mutableStateOf<Exception?>(null) }
    var showDetails by remember(request.id) { mutableStateOf(false) }
    val saver = mapSaver<androidx.compose.runtime.snapshots.SnapshotStateMap<String, String>>(
        save = { it.toMap() },
        restore = { mutableStateMapOf<String, String>().apply { it.forEach { (k, v) -> put(k, v as String) } } },
    )
    val typed = if (request.questions.any(::shouldMaskStructuredInput)) {
        remember(request.id) { mutableStateMapOf<String, String>() }
    } else {
        rememberSaveable(request.id, saver = saver) { mutableStateMapOf<String, String>() }
    }
    val selected = rememberSaveable(request.id, saver = saver) { mutableStateMapOf<String, String>() }
    val payload = buildStructuredInputAnswersPayload(request.questions, typed, selected)
    val answeredCount = countAnsweredStructuredQuestions(request.questions, typed, selected)
    val subtitle = if (request.questions.size > 1) {
        stringResource(R.string.questions_answered_progress, answeredCount, request.questions.size)
    } else {
        null
    }

    fun perform(operation: String, action: suspend () -> Unit) {
        if (busy || submitted) return
        busy = true
        failure = null
        scope.launch {
            try {
                action()
                submitted = true
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error
                android.util.Log.e(
                    "RemodexQuestions",
                    "operation=$operation request=${request.id} thread=${request.threadId} stage=question_form_send attempt=manual",
                    error,
                )
            } finally {
                busy = false
            }
        }
    }

    RemodexModalBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        detent = RemodexSheetDetent.Expandable,
        sheetGesturesEnabled = !busy,
        showDragHandle = !busy,
    ) {
        RemodexSheetScaffold(
            title = stringResource(R.string.questions_title),
            subtitle = subtitle,
            showCloseButton = !busy,
            closeContentDescription = stringResource(R.string.questions_close),
            onCloseClick = onDismiss,
            showHeaderDivider = scrollState.canScrollBackward,
            maxHeightFraction = RemodexSheetDetent.Expandable.maxHeightFraction,
            footer = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onSkip != null) {
                        OutlinedButton(
                            enabled = !busy && !submitted,
                            onClick = { perform("skip", onSkip) },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(stringResource(R.string.questions_skip))
                        }
                    }
                    Button(
                        enabled = !busy && !submitted && payload != null,
                        onClick = { payload?.let { perform("submit") { onSubmit(it) } } },
                        modifier = Modifier.weight(if (onSkip != null) 1.35f else 1f),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                Modifier.size(18.dp),
                                color = LocalContentColor.current,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text(stringResource(R.string.structured_input_send))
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
                        progress = { answeredCount.toFloat() / request.questions.size.coerceAtLeast(1).toFloat() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                request.questions.forEachIndexed { index, question ->
                    key(question.id) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                text = (if (request.questions.size > 1) "${index + 1}. " else "") +
                                    question.question.ifBlank { question.header },
                                style = MaterialTheme.typography.titleSmall,
                            )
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
                failure?.let { error ->
                    Column {
                        Text(
                            stringResource(R.string.questions_send_failed),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = { showDetails = !showDetails }) {
                            Text(stringResource(R.string.questions_error_details))
                        }
                        if (showDetails) {
                            Text(
                                error.message ?: error.javaClass.name,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier
                                    .heightIn(max = 100.dp)
                                    .verticalScroll(rememberScrollState()),
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun countAnsweredStructuredQuestions(
    questions: List<PendingStructuredInputQuestion>,
    typedAnswersByQuestionId: Map<String, String>,
    selectedOptionByQuestionId: Map<String, String>,
): Int = questions.count { hasStructuredInputAnswer(it, typedAnswersByQuestionId, selectedOptionByQuestionId) }

internal fun buildStructuredInputAnswersPayload(
    questions: List<PendingStructuredInputQuestion>,
    typedAnswersByQuestionId: Map<String, String>,
    selectedOptionByQuestionId: Map<String, String>,
): Map<String, List<String>>? {
    if (questions.isEmpty()) {
        return emptyMap()
    }

    val payload = linkedMapOf<String, List<String>>()
    questions.forEach { question ->
        val answer =
            typedAnswersByQuestionId[question.id]
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { listOf(it) }
                ?: selectedOptionByQuestionId[question.id]
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { listOf(it) }

        if (answer == null) {
            return null
        }
        payload[question.id] = answer
    }
    return payload
}

internal fun hasStructuredInputAnswer(
    question: PendingStructuredInputQuestion,
    typedAnswersByQuestionId: Map<String, String>,
    selectedOptionByQuestionId: Map<String, String>,
): Boolean =
    typedAnswersByQuestionId[question.id]
        ?.trim()
        ?.isNotEmpty() == true ||
        selectedOptionByQuestionId[question.id]
            ?.trim()
            ?.isNotEmpty() == true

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
