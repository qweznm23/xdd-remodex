package com.remodex.mobile.ui.draft

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.AppContainer
import com.remodex.mobile.R
import com.remodex.mobile.core.config.FeatureFlags
import com.remodex.mobile.core.model.CodexAccessMode
import com.remodex.mobile.core.model.CodexCollaborationModeKind
import com.remodex.mobile.core.model.CodexReviewTarget
import com.remodex.mobile.core.model.CodexServiceTier
import com.remodex.mobile.core.model.decodePersistedComposerAttachments
import com.remodex.mobile.core.model.encodePersistedComposerAttachments
import com.remodex.mobile.core.model.projectDisplayLabelFor
import com.remodex.mobile.core.transport.ConnectionState
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.services.GitActionsService
import com.remodex.mobile.services.ProjectFolderService
import com.remodex.mobile.services.SubscriptionService
import com.remodex.mobile.ui.agent.truncatePathMiddle
import com.remodex.mobile.ui.sidebar.NewThreadWorkspaceSummary
import com.remodex.mobile.ui.sidebar.SidebarProjectPickerSheet
import com.remodex.mobile.ui.sidebar.recentWorkspaceSummaries
import com.remodex.mobile.ui.theme.RemodexDropdownMenu
import com.remodex.mobile.ui.theme.RemodexPageHeader
import com.remodex.mobile.ui.theme.composerToolColor
import com.remodex.mobile.ui.theme.conversationColors
import com.remodex.mobile.ui.turn.ComposerMentionChipPayload
import com.remodex.mobile.ui.turn.IncomingDraftShare
import com.remodex.mobile.ui.turn.MissingThreadDraft
import com.remodex.mobile.ui.turn.MissingThreadDraftStore
import com.remodex.mobile.ui.turn.ModelBrand
import com.remodex.mobile.ui.turn.ReasoningEffortTitleStrings
import com.remodex.mobile.ui.turn.TURN_COMPOSER_RUNTIME_AUTO_ID
import com.remodex.mobile.ui.turn.TurnComposerAttachment
import com.remodex.mobile.ui.turn.TurnComposerAttachmentState
import com.remodex.mobile.ui.turn.TurnComposerBar
import com.remodex.mobile.ui.turn.TurnComposerEvent
import com.remodex.mobile.ui.turn.TurnComposerModel
import com.remodex.mobile.ui.turn.TurnComposerReducer
import com.remodex.mobile.ui.turn.TurnVoicePhase
import com.remodex.mobile.ui.turn.appendFileAttachmentsToDraft
import com.remodex.mobile.ui.turn.buildRuntimeControlsState
import com.remodex.mobile.ui.turn.formatTurnSendError
import com.remodex.mobile.ui.turn.isMissingSendTarget
import com.remodex.mobile.ui.turn.mentionChipsToFileMentions
import com.remodex.mobile.ui.turn.mentionChipsToSkillMentions
import com.remodex.mobile.ui.turn.mergeMentionChipsIntoDraft
import com.remodex.mobile.ui.turn.rememberComposerAttachmentActions
import com.remodex.mobile.ui.turn.resolveModelBrand
import com.remodex.mobile.ui.turn.restoreMentionChips
import com.remodex.mobile.ui.turn.toPersistedComposerAttachments
import com.remodex.mobile.ui.turn.toTurnComposerAttachments
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewChatDraftScreen(
    route: NewChatDraftRoute,
    repository: CodexRepository,
    subscriptionService: SubscriptionService,
    onNavigateBack: () -> Unit,
    onThreadStarted: (String, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val device by repository.currentTrustedMacDeviceId.collectAsStateWithLifecycle()
    androidx.compose.runtime.key(route.id, device) {
        NewChatDraftContent(route, device, repository, subscriptionService, onNavigateBack, onThreadStarted, modifier)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NewChatDraftContent(
    route: NewChatDraftRoute,
    deviceId: String?,
    repository: CodexRepository,
    subscriptionService: SubscriptionService,
    onNavigateBack: () -> Unit,
    onThreadStarted: (String, Boolean) -> Unit,
    modifier: Modifier,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lastUsedStore = remember(context) { NewChatLastUsedStore(context) }
    val lastUsedSnapshot = remember(deviceId) { lastUsedStore.read(deviceId) }

    val ready by repository.isSessionReady.collectAsStateWithLifecycle()
    val conn by repository.connectionState.collectAsStateWithLifecycle()
    val activeThreadId by repository.activeThreadId.collectAsStateWithLifecycle()
    val threads by repository.threads.collectAsStateWithLifecycle()
    val availableModels by repository.availableModels.collectAsStateWithLifecycle()
    val isLoadingModels by repository.isLoadingModels.collectAsStateWithLifecycle()
    val modelCatalogError by repository.modelsErrorMessage.collectAsStateWithLifecycle()
    val agyAccount by repository.antigravityAccount.collectAsStateWithLifecycle()
    val codexRateLimitBuckets by repository.rateLimitBuckets.collectAsStateWithLifecycle()
    val repoSelectedModelId by repository.selectedModelId.collectAsStateWithLifecycle()
    val repoSelectedEffort by repository.selectedReasoningEffort.collectAsStateWithLifecycle()
    val selectedAccessMode by repository.selectedAccessMode.collectAsStateWithLifecycle()
    val repoSelectedTier by repository.selectedServiceTier.collectAsStateWithLifecycle()

    val recovering = route.source == NewChatDraftSource.recoveredChat
    val initialDefaults = remember(route.id) {
        NewChatDraftLogic.resolveInitialDefaults(
            preferredProjectPath = route.preferredProjectPath,
            activeThreadId = repository.activeThreadId.value,
            threads = repository.threads.value,
            repoSelectedModelId = repository.selectedModelId.value,
            repoSelectedEffort = repository.selectedReasoningEffort.value,
            repoSelectedTier = repository.selectedServiceTier.value,
            lastUsed = lastUsedSnapshot,
        )
    }

    var selectedProjectPath by remember(route.id) { mutableStateOf(initialDefaults.projectPath) }
    var workspaceOrigin by remember(route.id) { mutableStateOf(initialDefaults.workspaceOrigin) }
    var userTouchedWorkspace by remember(route.id) { mutableStateOf(route.preferredProjectPath != null) }

    var selectedModelId by remember(route.id) { mutableStateOf(initialDefaults.modelId) }
    var userTouchedModel by remember(route.id) { mutableStateOf(false) }

    var selectedReasoningEffort by remember(route.id) { mutableStateOf(initialDefaults.reasoningEffort) }
    var userTouchedEffort by remember(route.id) { mutableStateOf(false) }

    var selectedServiceTier by remember(route.id) { mutableStateOf(initialDefaults.serviceTier) }
    var choseServiceTier by remember(route.id) { mutableStateOf(false) }

    // Backfill defaults asynchronously if threads/runtime arrive shortly after cold-launch tile entry.
    LaunchedEffect(threads, activeThreadId, repoSelectedModelId, repoSelectedEffort, repoSelectedTier) {
        if (recovering) return@LaunchedEffect
        val refreshed = NewChatDraftLogic.resolveInitialDefaults(
            preferredProjectPath = route.preferredProjectPath,
            activeThreadId = activeThreadId,
            threads = threads,
            repoSelectedModelId = repoSelectedModelId,
            repoSelectedEffort = repoSelectedEffort,
            repoSelectedTier = repoSelectedTier,
            lastUsed = lastUsedSnapshot,
        )
        if (!userTouchedWorkspace && selectedProjectPath == null && refreshed.projectPath != null) {
            selectedProjectPath = refreshed.projectPath
            workspaceOrigin = refreshed.workspaceOrigin
        }
        if (!userTouchedModel && selectedModelId == null && refreshed.modelId != null) {
            selectedModelId = refreshed.modelId
        }
        if (!userTouchedEffort && selectedReasoningEffort == null && refreshed.reasoningEffort != null) {
            selectedReasoningEffort = refreshed.reasoningEffort
        }
        if (!choseServiceTier && selectedServiceTier == null && refreshed.serviceTier != null) {
            selectedServiceTier = refreshed.serviceTier
        }
    }

    val projectFolderService = remember(repository) { ProjectFolderService(repository) }
    var draft by rememberSaveable(route.id) { mutableStateOf("") }
    var savedAttachmentJson by rememberSaveable(route.id) { mutableStateOf("") }
    val attachmentState = remember(route.id) {
        mutableStateOf(
            decodePersistedComposerAttachments(savedAttachmentJson).toTurnComposerAttachments(),
        )
    }
    val attachments by attachmentState
    val persistedReadyAttachments = remember(attachments) { attachments.toPersistedComposerAttachments() }
    LaunchedEffect(route.id, persistedReadyAttachments) {
        savedAttachmentJson = encodePersistedComposerAttachments(persistedReadyAttachments)
    }
    val images = remember(attachments) { attachments.mapNotNull { (it.state as? TurnComposerAttachmentState.ReadyImage)?.attachment } }
    val files = remember(attachments) { attachments.mapNotNull { (it.state as? TurnComposerAttachmentState.ReadyFile)?.attachment } }
    val binarySummary = stringResource(R.string.turn_attachment_file_binary_summary)
    var createdThreadId by remember { mutableStateOf<String?>(null) }
    var isPlanModeEnabled by remember(route.id) { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var sendAttempts by remember { mutableIntStateOf(0) }
    var sendError by remember { mutableStateOf<String?>(null) }
    val attachmentActions = rememberComposerAttachmentActions(repository, attachmentState, onError = { sendError = it })
    var gitStatusMessage by remember { mutableStateOf<String?>(null) }
    var isLoadingGitStatus by remember { mutableStateOf(false) }
    var rootlessPath by remember { mutableStateOf<String?>(null) }
    var showProjectPicker by remember { mutableStateOf(false) }

    val recoveryThreadId = route.recoveryThreadId
    val recoveryStore = remember(context, recovering) { if (recovering) MissingThreadDraftStore(context) else null }
    var recovered by remember { mutableStateOf<MissingThreadDraft?>(null) }
    var loadingRecovery by remember { mutableStateOf(recovering) }
    var reviewTarget by remember { mutableStateOf<CodexReviewTarget?>(null) }
    var mentionChips by remember { mutableStateOf(emptyList<ComposerMentionChipPayload>()) }
    val recoveryUnavailable = stringResource(R.string.new_chat_recovery_unavailable)
    val recoveryDeviceChanged = stringResource(R.string.new_chat_recovery_device_changed)
    val recoveryLoading = stringResource(R.string.new_chat_recovery_loading)
    val originalWorkspaceError = stringResource(R.string.new_chat_recovery_directory_error)
    val reviewNeedsWorkspace = stringResource(R.string.new_chat_review_needs_workspace)
    var recoveryError by remember { mutableStateOf<String?>(null) }
    val recoveryReady = !recovering || recovered != null

    if (ready && recoveryReady) {
        IncomingDraftShare(
            repository,
            deviceId,
            route.id,
            stringResource(R.string.new_chat_draft_title),
            attachmentActions,
            enabled = !sending && reviewTarget == null,
            appendText = { draft = if (draft.isEmpty()) it else draft + "\n" + it },
        )
    }

    val voicePromptText = stringResource(R.string.voice_tile_prompt)
    val voiceUnavailableText = stringResource(R.string.voice_tile_unavailable)
    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull { !it.isNullOrBlank() }
                ?.trim()
            if (!spoken.isNullOrEmpty()) {
                draft = if (draft.isBlank()) spoken else "$draft\n$spoken"
            }
        }
    }
    val pendingVoiceVersion by AppContainer.pendingVoiceInputVersion.collectAsStateWithLifecycle()
    LaunchedEffect(pendingVoiceVersion) {
        if (AppContainer.consumePendingVoiceInput()) {
            val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PROMPT, voicePromptText)
            }
            try {
                voiceLauncher.launch(speechIntent)
            } catch (_: Exception) {
                sendError = voiceUnavailableText
            }
        }
    }

    val hasSelectedProject = !selectedProjectPath.isNullOrBlank()
    val isConnected = conn is ConnectionState.Connected
    val canUseGitActions = NewChatDraftLogic.gitActionsEnabled(selectedProjectPath, isConnected)
    val canChangeWorkspace = recoveryReady && !sending && createdThreadId == null
    BackHandler { if (!sending) onNavigateBack() }

    LaunchedEffect(recoveryThreadId, deviceId) {
        if (!recovering) return@LaunchedEffect
        try {
            if (deviceId == null || deviceId != route.recoveryDeviceId) {
                recoveryError = recoveryDeviceChanged
                return@LaunchedEffect
            }
            val saved = if (recoveryThreadId != null && recoveryStore != null) {
                withContext(Dispatchers.IO) { recoveryStore.read(deviceId, recoveryThreadId) }
            } else null
            if (saved == null) {
                recoveryError = recoveryUnavailable
                return@LaunchedEffect
            }
            if (draft.isEmpty()) draft = saved.editableText
            if (attachmentState.value.isEmpty()) attachmentState.value = saved.composerAttachments()
            mentionChips = restoreMentionChips(saved.skills, saved.mentions)
            selectedProjectPath = saved.cwd
            userTouchedWorkspace = true
            saved.model?.let {
                selectedModelId = it
                userTouchedModel = true
            }
            isPlanModeEnabled = saved.plan
            reviewTarget = saved.review
            recovered = saved
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.e("RemodexSend", "Could not load retained draft stage=read-draft thread=$recoveryThreadId", error)
            recoveryError = recoveryUnavailable
        } finally {
            loadingRecovery = false
        }
    }

    val runtimeLoadingLabel = stringResource(R.string.turn_runtime_loading)

    LaunchedEffect(ready, conn) {
        if (ready && conn is ConnectionState.Connected) {
            try {
                repository.refreshModels()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w("RemodexSend", "Could not load models stage=refresh-models route=${route.id}", error)
            }
            if (agyAccount == null) {
                runCatching { repository.refreshAntigravityAccount(force = false) }
            }
        }
    }

    LaunchedEffect(selectedProjectPath) {
        gitStatusMessage = null
    }

    val runtimeLabels = listOf(
        stringResource(R.string.turn_runtime_model_fallback),
        stringResource(R.string.turn_runtime_no_models),
        stringResource(R.string.turn_runtime_auto),
        stringResource(R.string.turn_runtime_normal),
        stringResource(R.string.turn_runtime_reasoning_title_low),
        stringResource(R.string.turn_runtime_reasoning_title_medium),
        stringResource(R.string.turn_runtime_reasoning_title_high),
        stringResource(R.string.turn_runtime_reasoning_title_xhigh),
    )
    val runtimeControls =
        remember(
            runtimeLabels,
            runtimeLoadingLabel,
            availableModels,
            isLoadingModels,
            modelCatalogError,
            selectedModelId,
            selectedReasoningEffort,
            selectedAccessMode,
            selectedServiceTier,
        ) {
            buildRuntimeControlsState(
                models = availableModels,
                isLoadingModels = isLoadingModels,
                modelCatalogError = modelCatalogError,
                selectedModelId = selectedModelId,
                selectedReasoningEffort = selectedReasoningEffort,
                selectedAccessMode = selectedAccessMode,
                selectedServiceTier = selectedServiceTier,
                loadingLabel = runtimeLoadingLabel,
                modelFallbackLabel = runtimeLabels[0],
                noModelsLabel = runtimeLabels[1],
                autoLabel = runtimeLabels[2],
                normalTierLabel = runtimeLabels[3],
                reasoningEffortTitles =
                    ReasoningEffortTitleStrings(
                        low = runtimeLabels[4],
                        medium = runtimeLabels[5],
                        high = runtimeLabels[6],
                        xhigh = runtimeLabels[7],
                    ),
            )
        }

    val composerModel =
        remember(ready, recoveryReady, sending, draft, attachments, mentionChips, reviewTarget) {
            listOf(
                TurnComposerEvent.SetEnabled(ready && recoveryReady),
                TurnComposerEvent.SetSending(sending),
                TurnComposerEvent.SetDraftText(
                    reviewTarget?.name ?: mergeMentionChipsIntoDraft(draft, mentionChips),
                ),
                TurnComposerEvent.SetReadyAttachmentCount(images.size + files.size),
                TurnComposerEvent.SetHasBlockingAttachments(
                    images.size + files.size != attachments.size || (reviewTarget != null && attachments.isNotEmpty()),
                ),
                TurnComposerEvent.SetVoicePhase(TurnVoicePhase.Idle),
                TurnComposerEvent.SetThreadRunning(false),
                TurnComposerEvent.SetTranscribing(false),
            ).fold(TurnComposerModel()) { state, event ->
                TurnComposerReducer.reduce(state, event)
            }
        }

    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    fun sendDraft() {
        if (!composerModel.derive().canSend || sending) return
        if (subscriptionService.isConfigured && !subscriptionService.hasFreeSendAccess) {
            sendError = "Subscription required to send more messages."
            return
        }
        val text = draft.trim()
        val review = reviewTarget
        if (review != null && !hasSelectedProject) {
            sendError = reviewNeedsWorkspace
            return
        }
        val saved = recovered
        val originalChips = saved?.let { restoreMentionChips(it.skills, it.mentions) }
        val wireText = if (saved != null && draft == saved.editableText && mentionChips == originalChips && files == saved.files) {
            saved.text
        } else {
            appendFileAttachmentsToDraft(mergeMentionChipsIntoDraft(text, mentionChips), files, binarySummary)
        }
        if (review == null && wireText.isEmpty() && images.isEmpty()) return
        val skills = if (saved != null && mentionChips == originalChips) saved.skills else mentionChipsToSkillMentions(mentionChips)
        val mentions = if (saved != null && mentionChips == originalChips) saved.mentions else mentionChipsToFileMentions(mentionChips)
        val collaborationMode = CodexCollaborationModeKind.plan.takeIf { isPlanModeEnabled }
        val workspace = selectedProjectPath
        val model = runtimeControls.model.selected.id.takeUnless { it == TURN_COMPOSER_RUNTIME_AUTO_ID }
        val serviceTier = selectedServiceTier?.name ?: "default".takeIf { choseServiceTier }
        val reasoningEffort = selectedReasoningEffort
        val attempt = ++sendAttempts
        sending = true
        sendError = null
        scope.launch {
            var stage = "check-host"
            val threadId = try {
                check(repository.currentTrustedMacDeviceId.value == deviceId) { recoveryDeviceChanged }
                val target = createdThreadId ?: run {
                    val cwd = when {
                        workspace != null && workspace == saved?.cwd -> {
                            stage = "check-original-workspace"
                            projectFolderService.resolveExistingWorkspace(workspace) { failure ->
                                Log.i("RemodexWorkspace", "Existing workspace is outside the directory browser", failure)
                            }
                        }
                        workspace != null -> workspace
                        else -> {
                            stage = "create-rootless-workspace"
                            rootlessPath ?: projectFolderService.createRootlessChatRoot(text).also { rootlessPath = it }
                        }
                    }
                    check(repository.currentTrustedMacDeviceId.value == deviceId) { recoveryDeviceChanged }
                    stage = "create-thread"
                    repository.createThreadForFirstTurn(model, cwd, serviceTier).id.also { createdThreadId = it }
                }
                stage = "activate-thread"
                check(repository.currentTrustedMacDeviceId.value == deviceId) { recoveryDeviceChanged }
                repository.setActiveThreadId(target)
                stage = "set-reasoning"
                if (model?.startsWith("antigravity/") != true) repository.setSelectedReasoningEffort(reasoningEffort)
                stage = "first-turn"
                check(repository.currentTrustedMacDeviceId.value == deviceId) { recoveryDeviceChanged }
                if (review == null) {
                    repository.startTurn(target, wireText, images, skills, mentions, collaborationMode)
                } else {
                    repository.startReview(target, review, saved?.branch)
                }
                target
            } catch (cancel: CancellationException) {
                sending = false
                throw cancel
            } catch (error: Exception) {
                Log.e("RemodexSend", "New chat failed stage=$stage route=${route.id} thread=$createdThreadId attempt=$attempt", error)
                if (stage == "first-turn" && error.isMissingSendTarget()) createdThreadId = null
                val detail = formatTurnSendError(error)
                sendError = if (stage == "check-original-workspace") "$originalWorkspaceError\n$detail" else detail
                sending = false
                return@launch
            }

            // Persist last-used New Chat defaults for this host so future drafts inherit smoothly.
            runCatching {
                lastUsedStore.write(
                    deviceId = deviceId,
                    projectPath = workspace,
                    modelId = model,
                    reasoningEffort = reasoningEffort,
                    serviceTier = selectedServiceTier,
                )
            }

            if (saved != null && deviceId != null && recoveryThreadId != null && recoveryStore != null) {
                try {
                    withContext(Dispatchers.IO) { recoveryStore.clearIfUnchanged(deviceId, recoveryThreadId, saved) }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    Log.e("RemodexSend", "Could not remove retained draft stage=clear-draft thread=$recoveryThreadId newThread=$threadId attempt=$attempt", error)
                }
            }
            if (subscriptionService.isConfigured) subscriptionService.recordFreeSendAttempt()
            if (repository.currentTrustedMacDeviceId.value == deviceId) {
                onThreadStarted(threadId, keyboardVisible)
            }
            try {
                AppContainer.betaEngagementRepository.recordMissionEvent(
                    eventType = "project_thread_started",
                    screen = "sidebar",
                    refreshAfter = false,
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w("RemodexSend", "Could not record send stage=record-send thread=$threadId attempt=$attempt", error)
            }
        }
    }

    val reading = MaterialTheme.colorScheme.conversationColors().reading
    val colors = MaterialTheme.colorScheme
    val isSelectedAntigravity = runtimeControls.isAntigravity || runtimeControls.model.selected.id.startsWith("antigravity/")
    val activeBrand = remember(runtimeControls.model.selected.id, runtimeControls.model.selected.label) {
        resolveModelBrand(runtimeControls.model.selected.id, runtimeControls.model.selected.label)
    }
    // Include all recent workspaces (including the currently selected one!) so pills don't jump around when tapped.
    val allRecentWorkspaces = remember(threads, lastUsedSnapshot) {
        val fromThreads = recentWorkspaceSummaries(threads, currentPath = "")
        val lastPath = lastUsedSnapshot?.projectPath
        if (lastPath != null && fromThreads.none { it.path == lastPath }) {
            listOf(NewThreadWorkspaceSummary(name = projectDisplayLabelFor(lastPath), path = lastPath)) + fromThreads
        } else {
            fromThreads
        }.take(5)
    }
    val isHeroExpanded = draft.isBlank() && attachments.isEmpty() && reviewTarget == null
    val showGitAction = FeatureFlags.gitIntegrationEnabled && hasSelectedProject

    fun selectWorkspace(path: String?, origin: NewChatWorkspaceOrigin = NewChatWorkspaceOrigin.ExplicitRoute) {
        selectedProjectPath = path
        workspaceOrigin = origin
        userTouchedWorkspace = true
        rootlessPath = null
        sendError = null
    }

    Scaffold(
        modifier = modifier,
        containerColor = reading,
        topBar = {
            RemodexPageHeader(
                title = stringResource(R.string.new_chat_draft_title),
                onBack = { if (!sending) onNavigateBack() },
                actions = {
                    if (showGitAction) {
                        IconButton(
                            onClick = {
                                if (!canUseGitActions || isLoadingGitStatus) return@IconButton
                                val projectPath = selectedProjectPath
                                isLoadingGitStatus = true
                                gitStatusMessage = null
                                scope.launch {
                                    runCatching {
                                        GitActionsService(repository, projectPath).status()
                                    }.onSuccess { status ->
                                        gitStatusMessage = NewChatDraftLogic.gitStatusSummary(status)
                                    }.onFailure { error ->
                                        gitStatusMessage =
                                            error.message?.takeIf { it.isNotBlank() }
                                                ?: error.javaClass.simpleName
                                    }
                                    isLoadingGitStatus = false
                                }
                            },
                            enabled = !sending && recoveryReady && canUseGitActions && !isLoadingGitStatus,
                        ) {
                            if (isLoadingGitStatus) {
                                CircularProgressIndicator(modifier = Modifier.size(17.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(
                                    painter = painterResource(LucideR.drawable.lucide_ic_git_branch),
                                    contentDescription = stringResource(R.string.new_chat_draft_git_status),
                                    modifier = Modifier.size(19.dp),
                                )
                            }
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
                    .imePadding(),
        ) {
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                contentAlignment = if (isHeroExpanded && !keyboardVisible) Alignment.Center else Alignment.BottomStart,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.Start,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    AnimatedVisibility(
                        visible = isHeroExpanded,
                        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(120)) + shrinkVertically(tween(150)),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            NewChatHeroBrandEmblem(brand = activeBrand)
                            Text(
                                text = stringResource(R.string.new_chat_draft_prompt),
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onSurface,
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = isHeroExpanded,
                        enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                        exit = fadeOut(tween(120)) + shrinkVertically(tween(150)),
                    ) {
                        NewChatWorkspaceHeroCard(
                            selectedProjectPath = selectedProjectPath,
                            workspaceOrigin = if (userTouchedWorkspace) NewChatWorkspaceOrigin.ExplicitRoute else workspaceOrigin,
                            recentWorkspaces = allRecentWorkspaces,
                            enabled = canChangeWorkspace,
                            onOpenBrowser = { showProjectPicker = true },
                            onSelectWorkspace = { path -> selectWorkspace(path) },
                        )
                    }

                    if (loadingRecovery) {
                        Text(
                            text = recoveryLoading,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                    recoveryError?.let { error ->
                        NewChatStatusBanner(
                            text = error,
                            isError = true,
                            onDismiss = { recoveryError = null },
                        )
                    }
                    sendError?.let { err ->
                        NewChatStatusBanner(
                            text = err,
                            isError = true,
                            onDismiss = { sendError = null },
                        )
                    }
                    gitStatusMessage?.let { message ->
                        NewChatStatusBanner(
                            text = message,
                            isError = false,
                            onDismiss = { gitStatusMessage = null },
                        )
                    }
                }
            }

            reviewTarget?.let { target ->
                val title = when {
                    target.name != "baseBranch" -> stringResource(R.string.turn_review_current_title)
                    recovered?.branch != null -> stringResource(R.string.turn_review_base_title, recovered?.branch.orEmpty())
                    else -> stringResource(R.string.turn_review_base_title_unset)
                }
                ListItem(
                    headlineContent = { Text(title) },
                    trailingContent = {
                        TextButton(enabled = !sending, onClick = {
                            reviewTarget = null
                            if (draft == recovered?.editableText) draft = ""
                        }) { Text(stringResource(R.string.turn_review_clear)) }
                    },
                )
            }

            // Compact context strip above composer: shows workspace pill once typing starts + Codex-only access pill.
            val showCompactWorkspacePill = !isHeroExpanded
            val showAccessPill = !isSelectedAntigravity && deviceId != null && createdThreadId == null
            AnimatedVisibility(
                visible = showCompactWorkspacePill || showAccessPill,
                enter = fadeIn(tween(150)) + expandVertically(tween(160)),
                exit = fadeOut(tween(110)) + shrinkVertically(tween(140)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (showCompactWorkspacePill) {
                        val workspaceLabel = selectedProjectPath?.let(::projectDisplayLabelFor)
                            ?: stringResource(R.string.new_chat_no_project)
                        NewChatContextPill(
                            label = workspaceLabel,
                            enabled = canChangeWorkspace,
                            highlighted = hasSelectedProject,
                            leadingIcon = {
                                Icon(
                                    imageVector = if (hasSelectedProject) Icons.Outlined.Folder else Icons.Outlined.FolderOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                            },
                            onClick = { showProjectPicker = true },
                            modifier = Modifier.weight(1f, fill = false).widthIn(max = 220.dp),
                        )
                    }
                    if (showAccessPill) {
                        NewChatAccessPicker(
                            mode = selectedAccessMode,
                            enabled = ready && canChangeWorkspace,
                            onSelect = { mode -> deviceId?.let { repository.setSelectedAccessMode(it, mode) } },
                        )
                    }
                }
            }

            TurnComposerBar(
                draft = draft,
                attachments = attachments,
                model = composerModel,
                isPlanModeEnabled = isPlanModeEnabled,
                runtimeControls = runtimeControls,
                antigravityAccount = agyAccount,
                codexRateLimitBuckets = codexRateLimitBuckets,
                mentionChips = mentionChips,
                onRemoveMentionChip = { chip -> mentionChips = mentionChips - chip },
                onDraftChange = {
                    draft = it
                    reviewTarget = null
                },
                onPickImages = attachmentActions.pickImages,
                onPickFiles = attachmentActions.pickFiles,
                onTakePhoto = attachmentActions.takePhoto,
                onSetPlanModeEnabled = { isPlanModeEnabled = it },
                onOpenModelPicker = {
                    if (ready) scope.launch {
                        if (availableModels.isEmpty() && !isLoadingModels) {
                            try { repository.refreshModels() }
                            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                            catch (failure: Exception) { sendError = failure.localizedMessage }
                        }
                        if (availableModels.any { it.id.startsWith("antigravity/") } && agyAccount == null) {
                            runCatching { repository.refreshAntigravityAccount(force = false) }
                        }
                    }
                },
                onRefreshModels = if (ready) ({
                    repository.refreshModels()
                    if (availableModels.any { it.id.startsWith("antigravity/") }) {
                        runCatching { repository.refreshAntigravityAccount(force = true) }
                    }
                }) else null,
                onSelectModel = { option ->
                    selectedModelId = option.id
                    userTouchedModel = true
                    selectedReasoningEffort = NewChatDraftLogic.resolveReasoningEffortOnModelSwitch(
                        targetModelId = option.id,
                        currentEffort = selectedReasoningEffort,
                        availableModels = availableModels,
                    )
                    if (option.id.startsWith("antigravity/")) isPlanModeEnabled = false
                },
                onSelectReasoningEffort = { option ->
                    selectedReasoningEffort = option.id.takeUnless { it == TURN_COMPOSER_RUNTIME_AUTO_ID }
                    userTouchedEffort = true
                },
                onSelectServiceTier = { option ->
                    selectedServiceTier = CodexServiceTier.entries.firstOrNull { it.name == option.id }
                    choseServiceTier = true
                },
                onRemoveAttachment = attachmentActions.remove,
                onRetryAttachment = attachmentActions.retry,
                onSend = ::sendDraft,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
        }
    }

    SidebarProjectPickerSheet(
        repository = repository,
        visible = showProjectPicker,
        initialPath = selectedProjectPath,
        onDismiss = { showProjectPicker = false },
        onWorkspaceSelected = { path ->
            if (selectedProjectPath != path || !userTouchedWorkspace) {
                selectWorkspace(path)
            }
            showProjectPicker = false
        },
        initialFoldersCollapsed = route.source == NewChatDraftSource.folderChat,
        threads = threads,
    )
}

@Composable
private fun NewChatHeroBrandEmblem(brand: ModelBrand) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = colors.composerToolColor(),
        border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier.size(42.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            AnimatedContent(
                targetState = brand,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                label = "NewChatHeroBrand",
            ) { b ->
                when (b) {
                    ModelBrand.Gemini -> Icon(
                        painter = painterResource(R.drawable.ic_model_gemini),
                        contentDescription = null,
                        tint = Color.Unspecified,
                        modifier = Modifier.size(22.dp),
                    )
                    ModelBrand.Claude -> Icon(
                        painter = painterResource(R.drawable.ic_model_claude),
                        contentDescription = null,
                        tint = Color.Unspecified,
                        modifier = Modifier.size(22.dp),
                    )
                    ModelBrand.OpenAi -> Icon(
                        painter = painterResource(R.drawable.ic_model_openai),
                        contentDescription = null,
                        tint = colors.onSurface.copy(alpha = 0.88f),
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun NewChatWorkspaceHeroCard(
    selectedProjectPath: String?,
    workspaceOrigin: NewChatWorkspaceOrigin,
    recentWorkspaces: List<NewThreadWorkspaceSummary>,
    enabled: Boolean,
    onOpenBrowser: () -> Unit,
    onSelectWorkspace: (String?) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val hasProject = !selectedProjectPath.isNullOrBlank()
    val projectName = selectedProjectPath?.let(::projectDisplayLabelFor)
        ?: stringResource(R.string.new_chat_no_project)
    val originBadgeText = when {
        !hasProject -> null
        workspaceOrigin == NewChatWorkspaceOrigin.ActiveThread -> stringResource(R.string.new_chat_origin_active_session)
        workspaceOrigin == NewChatWorkspaceOrigin.LastUsed ||
            workspaceOrigin == NewChatWorkspaceOrigin.RecentThread -> stringResource(R.string.new_chat_origin_recent)
        else -> null
    }
    val subtitleText = if (hasProject) {
        truncatePathMiddle(selectedProjectPath!!, maxLen = 46)
    } else {
        stringResource(R.string.new_chat_draft_quick_chat_hint)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = colors.composerToolColor(),
        contentColor = colors.onSurface,
        border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.65f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = enabled, role = Role.Button, onClick = onOpenBrowser)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(11.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.conversationColors().dialog),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (hasProject) Icons.Outlined.Folder else Icons.Outlined.FolderOff,
                        contentDescription = null,
                        tint = if (hasProject) colors.onSurface else colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = projectName,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (originBadgeText != null) {
                            Surface(
                                shape = CircleShape,
                                color = colors.conversationColors().dialog,
                            ) {
                                Text(
                                    text = originBadgeText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.new_chat_draft_change_project),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurfaceVariant,
                    )
                    Icon(
                        imageVector = Icons.Outlined.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            if (enabled && recentWorkspaces.isNotEmpty()) {
                HorizontalDivider(
                    thickness = Dp.Hairline,
                    color = colors.outlineVariant.copy(alpha = 0.55f),
                    modifier = Modifier.padding(horizontal = 14.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    recentWorkspaces.forEach { ws ->
                        val isSelected = ws.path == selectedProjectPath
                        QuickWorkspaceSelectablePill(
                            label = ws.name,
                            selected = isSelected,
                            onClick = { onSelectWorkspace(ws.path) },
                        )
                    }
                    QuickWorkspaceSelectablePill(
                        label = stringResource(R.string.new_chat_no_project),
                        selected = !hasProject,
                        onClick = { onSelectWorkspace(null) },
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickWorkspaceSelectablePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val bg by animateColorAsState(
        targetValue = if (selected) colors.primary else colors.conversationColors().dialog,
        animationSpec = tween(150),
        label = "QuickWsPillBg",
    )
    val fg by animateColorAsState(
        targetValue = if (selected) colors.onPrimary else colors.onSurfaceVariant,
        animationSpec = tween(150),
        label = "QuickWsPillFg",
    )
    Surface(
        shape = CircleShape,
        color = bg,
        contentColor = fg,
        border = if (selected) null else BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.55f)),
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .clickable(role = Role.RadioButton, onClick = onClick)
                .padding(horizontal = 11.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    tint = fg,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = fg,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun NewChatContextPill(
    label: String,
    enabled: Boolean,
    highlighted: Boolean = false,
    leadingIcon: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val contentColor = when {
        !enabled -> colors.onSurface.copy(alpha = 0.38f)
        highlighted -> colors.onSurface
        else -> colors.onSurfaceVariant
    }
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = colors.composerToolColor(),
        contentColor = contentColor,
        border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.65f)),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 34.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(start = 11.dp, end = 9.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            leadingIcon()
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (highlighted) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (enabled) {
                Icon(
                    imageVector = Icons.Outlined.KeyboardArrowDown,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun NewChatStatusBanner(
    text: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (isError) colors.errorContainer else colors.composerToolColor(),
        contentColor = if (isError) colors.onErrorContainer else colors.onSurface,
        border = if (!isError) BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.55f)) else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.turn_preview_close),
                    modifier = Modifier.size(15.dp),
                )
            }
        }
    }
}

@Composable
internal fun NewChatAccessPicker(
    mode: CodexAccessMode?,
    enabled: Boolean,
    onSelect: (CodexAccessMode?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        NewChatContextPill(
            label = newChatAccessLabel(mode),
            enabled = enabled,
            highlighted = mode != null,
            leadingIcon = {
                Icon(
                    painter = painterResource(LucideR.drawable.lucide_ic_shield),
                    contentDescription = stringResource(R.string.turn_runtime_access_label),
                    modifier = Modifier.size(14.dp),
                )
            },
            onClick = { expanded = true },
        )
        RemodexDropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            for (option in listOf(null) + CodexAccessMode.entries) {
                DropdownMenuItem(
                    modifier = Modifier.semantics { selected = option == mode },
                    leadingIcon = { RadioButton(selected = option == mode, onClick = null) },
                    text = { Text(newChatAccessLabel(option)) },
                    onClick = {
                        expanded = false
                        onSelect(option)
                    },
                )
            }
        }
    }
}

@Composable
private fun newChatAccessLabel(mode: CodexAccessMode?) = stringResource(
    when (mode) {
        null -> R.string.new_chat_access_inherit
        CodexAccessMode.onRequest -> R.string.access_on_request
        CodexAccessMode.fullAccess -> R.string.access_full
    },
)
