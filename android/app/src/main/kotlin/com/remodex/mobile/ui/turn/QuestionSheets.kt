package com.remodex.mobile.ui.turn

import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.remodex.mobile.core.model.CodexStructuredUserInputRequest
import com.remodex.mobile.core.model.PendingStructuredInputRequest
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.data.ConversationQuestionCodec
import com.remodex.mobile.ui.LocalCodexRepository
import com.remodex.mobile.ui.shell.StructuredInputDialog
import com.remodex.mobile.ui.shell.shouldMaskStructuredInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal val LocalQuestionSheets = staticCompositionLocalOf<QuestionSheets> { error("Missing question host") }

internal class QuestionDraft {
    val typed = mutableStateMapOf<String, String>()
    val selected = mutableStateMapOf<String, String>()
    val skipped = mutableStateMapOf<String, Boolean>()
    var sending by mutableStateOf<String?>(null)
    var failure by mutableStateOf<Exception?>(null)

    fun forgetSecrets(form: PendingStructuredInputRequest) {
        for (q in form.questions.filter(::shouldMaskStructuredInput)) {
            typed.remove(q.id)
            selected.remove(q.id)
        }
    }
}

// A single modal owner outlives recycling of the timeline row and closing the drawer.
// Drafts never go into a saved-state bundle, preferences or the conversation history.
internal class QuestionSheets(private val repository: CodexRepository, private val scope: CoroutineScope) {
    data class Key(val device: String?, val identity: String, val form: PendingStructuredInputRequest)
    class Sheet(val key: Key, val historical: Boolean, val draft: QuestionDraft)
    private val drafts = LinkedHashMap<Key, QuestionDraft>(16, 0.75f, true)
    var active by mutableStateOf<Sheet?>(null)
        private set

    fun open(threadId: String, selected: CodexStructuredUserInputRequest? = null, historical: Boolean = false) {
        val request = selected ?: repository.pendingStructuredInputRequests.value.values
            .firstOrNull { it.threadId == threadId }?.let(ConversationQuestionCodec::fromPending)
            ?: repository.conversationQuestionsByThread.value[threadId]?.firstOrNull { it.isAnswerableAsync }
            ?: return
        val key = Key(repository.currentTrustedMacDeviceId.value, request.identity, remainingForm(threadId, request))
        active?.let(::close)
        active = Sheet(key, historical, drafts.getOrPut(key) { QuestionDraft() })
        while (drafts.size > 16) {
            val oldest = drafts.entries.firstOrNull { it.key != key && it.value.sending == null } ?: break
            drafts.remove(oldest.key)
        }
    }

    fun close(sheet: Sheet) {
        if (active !== sheet) return
        active = null
        sheet.draft.forgetSecrets(sheet.key.form)
    }

    fun send(sheet: Sheet, request: CodexStructuredUserInputRequest, answers: Map<String, List<String>>?) {
        val draft = sheet.draft
        if (active !== sheet || draft.sending != null) return
        val threadId = requireNotNull(sheet.key.form.threadId)
        if (repository.currentTrustedMacDeviceId.value != sheet.key.device) return close(sheet)
        val operation = if (answers == null) "skip" else "submit"
        draft.sending = operation
        draft.failure = null
        // Dismissing the sheet never cancels a reply or resends it on the next open.
        scope.launch {
            try {
                if (answers == null) repository.skipConversationQuestions(threadId, request)
                else repository.answerConversationQuestions(threadId, request, answers, allowHistorical = sheet.historical)
                if (drafts[sheet.key] === draft) drafts.remove(sheet.key)
                active?.takeIf { it.draft === draft }?.let(::close)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                draft.failure = error
                android.util.Log.e("RemodexQuestions",
                    "operation=$operation request=${sheet.key.form.id} thread=$threadId stage=question_form_send attempt=manual", error)
            } finally {
                draft.sending = null
            }
        }
    }
}

private fun remainingForm(threadId: String, request: CodexStructuredUserInputRequest) =
    ConversationQuestionCodec.asPending(threadId, request.copy(questions = request.questions.filter { it.id !in request.answers }))

@Composable
internal fun QuestionSheetHost(sheets: QuestionSheets, device: String?) {
    val sheet = sheets.active ?: return
    val form = sheet.key.form
    val threadId = requireNotNull(form.threadId)
    val live = currentConversationQuestions(threadId)
    val indexed by LocalCodexRepository.current.conversationQuestionsByThread.collectAsStateWithLifecycle()
    val candidates = if (sheet.historical) indexed[threadId].orEmpty().filter { it.canReplyFromHistory } else live
    val request = candidates.firstOrNull { it.identity == sheet.key.identity && remainingForm(threadId, it) == form }
    if (request == null || device != sheet.key.device) {
        SideEffect { sheets.close(sheet) }
        return
    }
    key(sheet) {
        StructuredInputDialog(
            request = form,
            draft = sheet.draft,
            onSubmit = { sheets.send(sheet, request, it) },
            onSkip = if (sheet.historical) null else ({ sheets.send(sheet, request, null) }),
            onDismiss = { sheets.close(sheet) },
        )
    }
}
