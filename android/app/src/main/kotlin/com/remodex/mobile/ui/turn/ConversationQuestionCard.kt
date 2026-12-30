package com.remodex.mobile.ui.turn

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.QuestionAnswer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.remodex.mobile.R
import com.remodex.mobile.core.model.*
import com.remodex.mobile.data.ConversationQuestionCodec
import com.remodex.mobile.ui.LocalCodexRepository

@Composable
internal fun currentConversationQuestions(threadId: String): List<CodexStructuredUserInputRequest> {
    val repository = LocalCodexRepository.current
    val pending by repository.pendingStructuredInputRequests.collectAsStateWithLifecycle()
    val indexed by repository.conversationQuestionsByThread.collectAsStateWithLifecycle()
    return remember(threadId, pending, indexed[threadId]) {
        (pending.values.filter { it.threadId == threadId }.map(ConversationQuestionCodec::fromPending) +
            indexed[threadId].orEmpty().filter { it.isAnswerableAsync }).distinctBy { it.identity }
    }
}

/** Keep the running turn and its timeline key while the executor is suspended. */
@Composable
internal fun WaitingQuestionAction(threadId: String) {
    val pending by LocalCodexRepository.current.pendingStructuredInputRequests.collectAsStateWithLifecycle()
    val request = pending.values.firstOrNull { it.threadId == threadId }
    val sheets = LocalQuestionSheets.current
    if (request == null) {
        // A status can arrive before the form, or outlast the local reply.
        // Never substitute an unrelated asynchronous or historical question.
        Text(stringResource(R.string.activity_waiting_answer), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp))
        return
    }
    TextButton(onClick = { sheets.open(threadId, ConversationQuestionCodec.fromPending(request)) }) {
        Icon(Icons.Outlined.QuestionAnswer, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.activity_waiting_answer))
        Icon(Icons.Outlined.ChevronRight, null, Modifier.size(18.dp))
    }
}

/** Old unanswered questions open only on an explicit tap; completed records remain read-only. */
@Composable
internal fun ConversationQuestionCard(threadId: String, request: CodexStructuredUserInputRequest, modifier: Modifier = Modifier) {
    val requests = currentConversationQuestions(threadId)
    val active = requests.any { it.identity == request.identity && it.questions == request.questions }
    var expanded by rememberSaveable(threadId, request.identity) { mutableStateOf(false) }
    val sheets = LocalQuestionSheets.current
    val label = when {
        active -> R.string.questions_answer
        ConversationQuestionCodec.isSkipped(request) -> R.string.questions_skipped
        request.submitted -> R.string.questions_answered
        else -> R.string.questions_history
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        if (active) {
            val next = request.questions.firstOrNull { it.id !in request.answers }
            next?.let {
                Text(it.question.ifBlank { it.header }, modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        TextButton(
            onClick = { if (active || request.canReplyFromHistory) sheets.open(threadId, request, historical = !active) else expanded = !expanded },
            colors = ButtonDefaults.textButtonColors(
                contentColor = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
        ) {
            Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
            Icon(if (expanded && !active) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight, null,
                modifier = Modifier.size(16.dp))
        }
        if (expanded && !active) request.questions.forEach { question ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(question.question.ifBlank { question.header }, style = MaterialTheme.typography.bodyMedium)
                question.options.forEach { Text(it.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                request.answers[question.id]?.let { answers ->
                    Text(if (question.isSecret) "••••" else answers.joinToString("\n"),
                        modifier = Modifier.align(Alignment.End), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
internal fun ConversationQuestionAction(threadId: String?, fallback: @Composable () -> Unit) {
    if (threadId == null) { fallback(); return }
    val requests = currentConversationQuestions(threadId)
    val sheets = LocalQuestionSheets.current
    if (requests.isEmpty()) {
        fallback()
    } else {
        val count = requests.sumOf { request -> request.questions.count { it.id !in request.answers } }
        val label = stringResource(R.string.questions_action)
        val description = if (count > 1) "$label · " + stringResource(R.string.questions_count, count) else label
        IconButton(onClick = { sheets.open(threadId, requests.first()) }) {
            BadgedBox(badge = { if (count > 1) Badge { Text(count.toString()) } else Badge() }) {
                Icon(Icons.Outlined.QuestionAnswer, description)
            }
        }
    }
}

@Composable
internal fun QuestionReplyIndicator(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val isDark = scheme.surface.luminance() < 0.5f
    val tint = if (isDark) Color(0xFFFFB74D) else Color(0xFFD97706)
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = if (isDark) 0.20f else 0.14f))
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.questions_action),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.QuestionAnswer,
            contentDescription = stringResource(R.string.questions_action),
            tint = tint,
            modifier = Modifier.size(12.5.dp),
        )
    }
}
