package com.remodex.mobile.ui.agent

import android.content.ClipData
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexMessage
import com.remodex.mobile.core.model.CodexMessageKind
import com.remodex.mobile.core.model.CodexMessageRole
import com.remodex.mobile.ui.shared.PressContextMenu
import com.remodex.mobile.ui.shared.PressContextMenuState
import androidx.compose.material.icons.outlined.FormatQuote
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.theme.RemodexSheetScaffold
import androidx.compose.material3.TextButton
import androidx.compose.runtime.staticCompositionLocalOf
import com.remodex.mobile.ui.turn.displayUserMessageBody
import com.remodex.mobile.ui.turn.visibleAssistantText
import kotlinx.coroutines.launch

// The shell owns the mode, so recycling a timeline row does not end selection.
// Native handles remain scoped to each rendered body, never the entire LazyColumn.
internal class ConversationTextSelection(val threadId: String) {
    var active by mutableStateOf(false)
        private set

    fun start(message: CodexMessage) {
        if (eligible(message) && message.actionText().isNotBlank()) active = true
    }

    fun finish() { active = false }

    fun selects(message: CodexMessage): Boolean = active && eligible(message)

    private fun eligible(message: CodexMessage): Boolean =
        message.threadId == threadId && message.kind == CodexMessageKind.chat &&
            message.role != CodexMessageRole.system && !message.isStreaming
}

internal val LocalConversationTextSelection = compositionLocalOf<ConversationTextSelection?> { null }

internal val LocalQuoteMessageReply = staticCompositionLocalOf<((String) -> Unit)?> { null }

internal fun formatQuotedReply(raw: String, maxChars: Int = 280): String {
    val cleaned = raw.trim().replace("\r\n", "\n")
    if (cleaned.isEmpty()) return ""
    val clipped = if (cleaned.length > maxChars) cleaned.take(maxChars).trimEnd() + "…" else cleaned
    return clipped.lines().joinToString("\n") { line -> "> $line" } + "\n\n"
}

internal data class MessageForkPoint(val turnId: String, val preview: String)

// Render chunks share one message. Never copy just the chunk under the finger.
internal fun TimelineListItem.actionMessage(): CodexMessage? {
    val source = when (this) {
        is TimelineListItem.Single -> message
        is TimelineListItem.MessageChunk -> message
        else -> return null
    }
    return source.takeIf {
        it.kind == CodexMessageKind.chat && it.role != CodexMessageRole.system && !it.isStreaming
    }
}

internal fun CodexMessage.actionText(): String =
    if (role == CodexMessageRole.user) displayUserMessageBody(text, attachments) else visibleAssistantText()

// The native boundary includes the whole turn. Do not offer it on intermediate assistant updates.
internal fun finalRepliesByTurn(messages: List<CodexMessage>): Map<String, String> = buildMap {
    for (message in messages) {
        if (message.role == CodexMessageRole.assistant && message.kind == CodexMessageKind.chat) {
            message.turnId?.let { put(it, message.id) }
        }
    }
}

internal fun CodexMessage.forkPoint(): MessageForkPoint? {
    // Older transcripts omit phase. An explicit progress update is never a final reply,
    // even if interruption or paging left it as the last visible message of a turn.
    if (!assistantPhase.isNullOrBlank() && assistantPhase != "final_answer" && assistantPhase != "final") return null
    if (role != CodexMessageRole.assistant || kind != CodexMessageKind.chat || isStreaming ||
        threadId.startsWith("opencode:") || threadId.startsWith("antigravity:") ||
        turnId.isNullOrBlank() || turnId.startsWith("ipc-turn-")
    ) return null
    return MessageForkPoint(turnId, actionText().trim().take(240))
}

@Composable
internal fun rememberMessageCopy(): (String) -> Unit {
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val label = stringResource(R.string.turn_message_action_copy_cd)
    return remember(clipboard, context, scope, label) {
        { text ->
            scope.launch {
                clipboard.setClipEntry(ClipData.newPlainText(label, text).toClipEntry())
                // Android 13 and later already show the system clipboard preview.
                if (Build.VERSION.SDK_INT < 33) {
                    Toast.makeText(context, R.string.turn_message_copied, Toast.LENGTH_SHORT).show()
                }
            }
            Unit
        }
    }
}

@Composable
internal fun MessageCopyButton(text: String, onCopy: (String) -> Unit) {
    IconButton(onClick = { onCopy(text) }, enabled = text.isNotBlank()) {
        Icon(Icons.Outlined.ContentCopy, stringResource(R.string.turn_message_action_copy_cd), Modifier.size(17.dp))
    }
}

@Composable
internal fun MessageActionMenu(
    message: CodexMessage,
    canFork: Boolean,
    forkEnabled: Boolean,
    onFork: (MessageForkPoint) -> Unit,
    onCopy: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    if (message.text.isBlank()) {
        content()
        return
    }
    val menu = remember(message.threadId, message.id) { PressContextMenuState() }
    val haptic = LocalHapticFeedback.current
    val actionsLabel = stringResource(R.string.turn_message_actions)
    val selection = LocalConversationTextSelection.current?.takeIf { it.threadId == message.threadId }
    var showOriginal by remember(menu) { mutableStateOf(false) }
    val menuModifier = if (selection?.selects(message) == true) Modifier else
        Modifier.pointerInput(menu, haptic) {
            detectTapGestures(onLongPress = { point ->
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                menu.press = point.round()
                menu.open()
                menu.press = null
            })
        }.semantics { onLongClick(actionsLabel) { menu.open(); true } }
    Box(menuModifier) {
        content()
        PressContextMenu(menu) {
            val text = remember(message) { message.actionText() }
            val onQuote = LocalQuoteMessageReply.current
            DropdownMenuItem(
                text = { Text(stringResource(android.R.string.copy)) },
                leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                enabled = text.isNotBlank(),
                onClick = { menu.close(); onCopy(text) },
            )
            if (onQuote != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.turn_message_quote)) },
                    leadingIcon = { Icon(Icons.Outlined.FormatQuote, null) },
                    enabled = text.isNotBlank(),
                    onClick = {
                        menu.close()
                        val quoted = formatQuotedReply(text)
                        if (quoted.isNotEmpty()) onQuote(quoted)
                    },
                )
            }
            if (selection != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.turn_message_select)) },
                    leadingIcon = { Icon(Icons.Outlined.SelectAll, null) },
                    enabled = text.isNotBlank(),
                    onClick = { menu.close(); selection.start(message) },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.turn_message_original)) },
                leadingIcon = { Icon(Icons.Outlined.Description, null) },
                enabled = text.isNotBlank(),
                onClick = { menu.close(); showOriginal = true },
            )
            val point = if (canFork) message.forkPoint() else null
            if (point != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.turn_message_action_fork_cd)) },
                    leadingIcon = { Icon(painterResource(LucideR.drawable.lucide_ic_git_fork), null, Modifier.rotate(90f)) },
                    enabled = forkEnabled,
                    onClick = { menu.close(); onFork(point) },
                )
            }
        }
    }
    val quoteHandler = LocalQuoteMessageReply.current
    if (showOriginal) MessageOriginalTextSheet(
        text = message.actionText(),
        onQuote = quoteHandler?.let { handler ->
            {
                val quoted = formatQuotedReply(message.actionText())
                if (quoted.isNotEmpty()) handler(quoted)
                showOriginal = false
            }
        },
        onDismiss = { showOriginal = false },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MessageOriginalTextSheet(
    text: String,
    onQuote: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val scrollState = rememberScrollState()
    com.remodex.mobile.ui.theme.RemodexModalBottomSheet(
        onDismissRequest = onDismiss,
        detent = RemodexSheetDetent.Expandable,
        sheetGesturesEnabled = true,
    ) {
        RemodexSheetScaffold(
            title = stringResource(R.string.turn_message_original),
            subtitle = stringResource(R.string.turn_message_select_hint),
            showHeaderDivider = scrollState.canScrollBackward,
            maxHeightFraction = RemodexSheetDetent.Expandable.maxHeightFraction,
            headerActions = onQuote?.let { quote ->
                {
                    TextButton(onClick = quote) {
                        Text(stringResource(R.string.turn_message_quote))
                    }
                }
            },
        ) {
            SelectionContainer(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Text(text, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
