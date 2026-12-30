package com.remodex.mobile.ui.sidebar
import com.remodex.mobile.ui.theme.singleOwnerPageEntry
import com.remodex.mobile.ui.shared.PressContextMenu
import com.remodex.mobile.ui.shared.PressContextMenuState
import com.remodex.mobile.ui.shared.observeMenuPress

import com.remodex.mobile.ui.theme.RemodexAlertDialog
import android.util.Log
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Surface
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.remodex.mobile.ui.theme.composerToolColor
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MarkChatRead
import androidx.compose.material.icons.outlined.MarkChatUnread
import androidx.compose.material.icons.outlined.PushPin
import com.remodex.mobile.ui.shared.DialogConfirmButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.core.config.FeatureFlags
import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.CodexThreadSyncState
import com.remodex.mobile.core.model.GitWorktreeChangeTransferMode
import com.remodex.mobile.core.model.TurnGitPreflightOperation
import com.remodex.mobile.core.model.TurnGitPreflightPolicy
import com.remodex.mobile.core.model.TurnGitSyncAlert
import com.remodex.mobile.core.model.TurnGitSyncAlertAction
import com.remodex.mobile.core.model.TurnGitSyncAlertButtonRole
import com.remodex.mobile.core.transport.ConnectionState
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.data.ThreadHostAction
import com.remodex.mobile.data.GitBranchDisplayMapper
import com.remodex.mobile.data.WorktreeFlowCoordinator
import com.remodex.mobile.data.WorktreeNewChatDefaults
import com.remodex.mobile.data.loadGitBranchesWithStatus
import com.remodex.mobile.ui.draft.NewChatDraftSource
import com.remodex.mobile.ui.shared.ThreadRenameDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val SIDEBAR_THREADS_PER_GROUP = 5
private val SidebarFloatingBarBottomPadding = 12.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SidebarScreen(
    repository: CodexRepository,
    activeChatMetadata: SidebarActiveChatMetadata? = null,
    onOpenArchivedChats: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenPairingScanner: () -> Unit = {},
    onOpenMyDevices: () -> Unit = {},
    onOpenNewChatDraft: (NewChatDraftSource, String?) -> Unit = { _, _ -> },
    onThreadSelected: suspend () -> Unit = {},
    modifier: Modifier = Modifier,
    dotAnimationsEnabled: Boolean = true,
    drawerOpen: Boolean = true,
    initialTab: SidebarListTab = SidebarListTab.Home,
    initialProjectId: String? = null,
    onCloseDrawer: (() -> Unit)? = null,
) {
    val threads by repository.threads.collectAsStateWithLifecycle()
    val pendingApproval by repository.pendingApprovalRequest.collectAsStateWithLifecycle()
    val pendingQuestions by repository.pendingStructuredInputRequests.collectAsStateWithLifecycle()
    val questionThreads by repository.questionThreadIds.collectAsStateWithLifecycle()
    val activeId by repository.activeThreadId.collectAsStateWithLifecycle()
    val conn by repository.connectionState.collectAsStateWithLifecycle()
    val ready by repository.isSessionReady.collectAsStateWithLifecycle()
    val runningTurnByThread by repository.runningTurnIdByThread.collectAsStateWithLifecycle()
    val protectedRunningFallback by repository.protectedRunningFallbackThreadIds.collectAsStateWithLifecycle()
    val pinDeviceId by repository.currentTrustedMacDeviceId.collectAsStateWithLifecycle()
    val activityState by repository.sidebarActivity.collectAsStateWithLifecycle()
    val activity = activityState.takeIf { it.deviceId == pinDeviceId }
    val recentIds = activity?.recentThreadIds.orEmpty()
    var listTab by rememberSaveable(pinDeviceId, initialTab) { mutableStateOf(initialTab) }
    var projectId by rememberSaveable(pinDeviceId, initialProjectId) { mutableStateOf(initialProjectId) }
    val homeList = rememberLazyListState()
    val projectList = rememberLazyListState()
    val detailList = androidx.compose.runtime.key(projectId) { rememberLazyListState() }
    var searching by rememberSaveable(pinDeviceId) { mutableStateOf(false) }
    var query by rememberSaveable(pinDeviceId) { mutableStateOf("") }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun closeSearch() {
        query = ""
        searching = false
        focusManager.clearFocus()
        keyboard?.hide()
    }
    LaunchedEffect(drawerOpen) {
        if (!drawerOpen && searching && query.isEmpty()) {
            closeSearch()
        }
    }
    val inProject = listTab == SidebarListTab.Projects && projectId != null
    // Register on opening so the overlay handles Back before the page underneath.
    if (drawerOpen) {
        BackHandler(enabled = searching || inProject || onCloseDrawer != null) {
            when {
                searching -> closeSearch()
                inProject -> projectId = null
                else -> onCloseDrawer?.invoke()
            }
        }
    }
    val searchResults = rememberLazyListState()
    val listState = when {
        searching -> searchResults
        inProject -> detailList
        listTab == SidebarListTab.Projects -> projectList
        else -> homeList
    }
    val animateRunningRows by remember(listState, dotAnimationsEnabled, runningTurnByThread, protectedRunningFallback) {
        derivedStateOf {
            dotAnimationsEnabled && !listState.isScrollInProgress &&
                (runningTurnByThread.isNotEmpty() || protectedRunningFallback.isNotEmpty()) &&
                listState.layoutInfo.visibleItemsInfo.any { item ->
                    val threadId = (item.key as? String)?.substringAfter("/thread/", "")
                    threadId in runningTurnByThread || threadId in protectedRunningFallback
                }
        }
    }
    val scope = rememberCoroutineScope()
    val questionSheets = com.remodex.mobile.ui.turn.LocalQuestionSheets.current
    val context = LocalContext.current
    val sidebarColors = rememberSidebarColorPalette()
    val pinnedIds = activity?.pinnedThreadIds.orEmpty()
    val pinsLoaded = ready && activity?.initialized == true && activity.pinnedSectionId != null
    var pinBusy by remember(pinDeviceId) { mutableStateOf(false) }
    var pinError by remember(pinDeviceId) { mutableStateOf<String?>(null) }
    var readError by remember(pinDeviceId) { mutableStateOf<String?>(null) }
    fun togglePin(thread: CodexThread) {
        val device = pinDeviceId ?: return
        if (pinBusy || !pinsLoaded) return
        val pinned = thread.id !in pinnedIds
        pinBusy = true
        pinError = null
        scope.launch {
            try { repository.setThreadPinned(thread.id, device, pinned) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                Log.e("RemodexSidebarPins", "operation=sidebar-pins stage=server-write thread=${thread.id} pinned=$pinned", failure)
                pinError = context.getString(threadActionError(failure))
            } finally { pinBusy = false }
        }
    }


    var showWorktreeSheet by remember { mutableStateOf(false) }
    var worktreeSheetBasePath by remember { mutableStateOf<String?>(null) }
    var worktreeChatBusy by remember { mutableStateOf(false) }
    var worktreeChatError by remember { mutableStateOf<String?>(null) }
    var worktreeGitSyncAlert by remember { mutableStateOf<TurnGitSyncAlert?>(null) }
    var pendingWorktreeChat by remember { mutableStateOf<PendingSidebarWorktreeChat?>(null) }
    var renameTarget by remember(pinDeviceId) { mutableStateOf<CodexThread?>(null) }
    var renameBusy by remember(pinDeviceId) { mutableStateOf(false) }
    var renameError by remember(pinDeviceId) { mutableStateOf<String?>(null) }
    var hostAction by remember(pinDeviceId, ready) { mutableStateOf<PendingThreadAction?>(null) }
    var deleteLocalTarget by remember(pinDeviceId) { mutableStateOf<CodexThread?>(null) }
    var deleteLocalBusy by remember { mutableStateOf(false) }
    var deleteLocalError by remember { mutableStateOf<String?>(null) }
    var archiveGroupTarget by remember(pinDeviceId) { mutableStateOf<SidebarThreadGroup?>(null) }
    var archiveGroupBusy by remember(pinDeviceId) { mutableStateOf(false) }
    var archiveGroupError by remember(pinDeviceId) { mutableStateOf<ArchiveReport?>(null) }
    var deleteLocalGroupTarget by remember(pinDeviceId) { mutableStateOf<SidebarThreadGroup?>(null) }
    var deleteLocalGroupBusy by remember { mutableStateOf(false) }
    var deleteLocalGroupError by remember { mutableStateOf<String?>(null) }
    var collapsedGroupIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedGroupIds by remember { mutableStateOf<Set<String>>(emptySet()) }


    var projectlessRoots by remember(repository, pinDeviceId) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(repository, pinDeviceId, ready) {
        if (ready) try {
            val result = repository.sendRequest("project/projectlessRoots", com.remodex.mobile.core.model.JSONValue.Obj(emptyMap()))
            projectlessRoots = requireNotNull(result.result?.objectValue?.get("roots")?.arrayValue) {
                "project/projectlessRoots missing roots"
            }.map { requireNotNull(it.stringValue) { "Invalid projectless root" } }
        } catch (cancel: CancellationException) { throw cancel }
        catch (error: Exception) { Log.w("RemodexSidebar", "project/projectlessRoots", error) }
    }
    val workingIds = remember(runningTurnByThread, protectedRunningFallback) {
        runningTurnByThread.keys + protectedRunningFallback
    }
    val live = remember(threads) { threads.filter { it.syncState == CodexThreadSyncState.live } }
    val questionIds = remember(pendingQuestions) { pendingQuestions.values.mapTo(hashSetOf()) { it.threadId } }
    val needsYouIds = remember(live, pendingApproval, questionIds, questionThreads) {
        computeNeedsYouThreadIds(
            liveThreads = live,
            pendingApprovalThreadId = pendingApproval?.threadId,
            pendingQuestionThreadIds = questionIds,
            questionThreadIds = questionThreads,
        )
    }
    val liveWorkingIds = remember(live, workingIds) {
        live.asSequence().filter { it.id in workingIds }.mapTo(linkedSetOf()) { it.id }
    }
    val liveUnreadIds = remember(live, activity) {
        live.asSequence().filter { activity?.threads?.get(it.id)?.unread == true }.mapTo(linkedSetOf()) { it.id }
    }
    var statusFilter by rememberSaveable(pinDeviceId) { mutableStateOf(SidebarStatusFilter.None) }
    val filterNeedsYou = statusFilter != SidebarStatusFilter.None
    LaunchedEffect(needsYouIds.size, liveWorkingIds.size, liveUnreadIds.size, statusFilter) {
        val emptyForCurrent = when (statusFilter) {
            SidebarStatusFilter.None -> false
            SidebarStatusFilter.NeedsYou -> needsYouIds.isEmpty()
            SidebarStatusFilter.Working -> liveWorkingIds.isEmpty()
            SidebarStatusFilter.Unread -> liveUnreadIds.isEmpty()
        }
        if (emptyForCurrent) {
            statusFilter = SidebarStatusFilter.None
        }
    }
    val projects = if (listTab == SidebarListTab.Projects) remember(live, projectlessRoots) {
        SidebarThreadGrouping.makeGroups(live, projectlessRoots = projectlessRoots)
    } else emptyList()
    val selectedProject = projects.firstOrNull { it.id == projectId }
    LaunchedEffect(projectId, selectedProject, ready, projects) {
        if (inProject && ready && projects.isNotEmpty() && selectedProject == null) projectId = null
    }
    val directory = !searching && !filterNeedsYou && listTab == SidebarListTab.Projects && !inProject
    val baseVisibleGroups = when {
        searching -> remember(live, query) {
            val matches = SidebarThreadGrouping.sortThreadsByRecentActivity(filterThreadsForSidebar(live, query))
            listOf(SidebarThreadGroup("__search__", "", SidebarThreadGroupKind.Chats, java.time.Instant.EPOCH, null, matches))
        }
        inProject -> listOfNotNull(selectedProject)
        directory -> projects
        else -> {
            val groups = remember(live, pinnedIds, recentIds, workingIds) {
                sidebarHomeGroups(live, pinnedIds, recentIds, workingIds)
            }
            remember(groups, expandedGroupIds) {
                SidebarThreadGrouping.applyGroupLimit(groups, SIDEBAR_THREADS_PER_GROUP, expandedGroupIds)
            }
        }
    }
    val visibleGroups = remember(baseVisibleGroups, statusFilter, needsYouIds, liveWorkingIds, liveUnreadIds, searching) {
        if (searching || statusFilter == SidebarStatusFilter.None) {
            baseVisibleGroups
        } else {
            val ids = when (statusFilter) {
                SidebarStatusFilter.NeedsYou -> needsYouIds
                SidebarStatusFilter.Working -> liveWorkingIds
                SidebarStatusFilter.Unread -> liveUnreadIds
                SidebarStatusFilter.None -> emptySet()
            }
            filterSidebarGroupsByIds(baseVisibleGroups, ids)
        }
    }
    val home = !searching && !filterNeedsYou && listTab == SidebarListTab.Home
    val projectDirectorySections = remember(directory, visibleGroups, workingIds) {
        if (directory) {
            partitionSidebarProjectsForDirectory(
                groups = visibleGroups,
                workingThreadIds = workingIds,
            )
        } else {
            SidebarProjectDirectorySections(emptyList(), emptyList(), emptySet())
        }
    }
    val projectDetailSections = remember(inProject, visibleGroups, pinnedIds, workingIds) {
        if (inProject) {
            val detailThreads = visibleGroups.flatMap { it.visibleThreads }
            groupProjectDetailThreads(
                threads = detailThreads,
                pinnedIds = pinnedIds,
                workingIds = workingIds,
            )
        } else {
            emptyList()
        }
    }
    val showProjectDetailHeaders = remember(inProject, projectDetailSections) {
        if (!inProject || projectDetailSections.isEmpty()) {
            false
        } else if (projectDetailSections.size > 1) {
            true
        } else {
            val only = projectDetailSections.single()
            only.kind == SidebarProjectDetailSectionKind.Working ||
                only.kind == SidebarProjectDetailSectionKind.Pinned ||
                only.threads.size > 4
        }
    }
    val collapsibleGroupIds = remember(home, directory, inProject, visibleGroups, projectDirectorySections, projectDetailSections, showProjectDetailHeaders) {
        when {
            home -> visibleGroups.mapTo(mutableSetOf()) { it.id }
            directory && projectDirectorySections.recent.isNotEmpty() ->
                setOf(PROJECT_SECTION_RECENT_ID, PROJECT_SECTION_ALL_ID)
            inProject && showProjectDetailHeaders ->
                projectDetailSections.mapTo(mutableSetOf()) { it.id }
            else -> emptySet()
        }
    }

    fun openNewChatDraft(
        source: NewChatDraftSource,
        preferredProjectPath: String? = null,
    ) {
        if (worktreeChatBusy) return
        onOpenNewChatDraft(source, preferredProjectPath)
    }

    fun startManagedWorktreeChat(
        baseProjectPath: String? = null,
        selectedBaseBranch: String? = null,
        changeTransfer: GitWorktreeChangeTransferMode = GitWorktreeChangeTransferMode.none,
        preselected: PendingSidebarWorktreeChat? = null,
        skipPreflight: Boolean = false,
    ) {
        worktreeChatError = null
        worktreeChatBusy = true
        scope.launch {
            try {
                val base =
                    preselected?.baseProjectPath
                        ?: baseProjectPath?.trim()?.takeIf { it.isNotEmpty() }
                        ?: WorktreeNewChatDefaults.baseProjectPath(activeId, threads)
                        ?: run {
                            worktreeChatError =
                                context.getString(R.string.sidebar_worktree_chat_no_local_project)
                            return@launch
                        }
                val branch =
                    preselected?.baseBranch
                        ?: selectedBaseBranch?.trim()?.takeIf { it.isNotEmpty() }
                        ?: run {
                            val loaded = loadGitBranchesWithStatus(repository, base)
                            val gitResult =
                                loaded.getOrNull() ?: run {
                                    worktreeChatError =
                                        loaded.exceptionOrNull()?.let { GitBranchDisplayMapper.userVisibleMessage(it) }
                                            ?: context.getString(R.string.sidebar_worktree_chat_no_base_branch)
                                    return@launch
                                }
                            WorktreeNewChatDefaults.baseBranch(GitBranchDisplayMapper.summaryFrom(gitResult))
                                ?: run {
                                    worktreeChatError =
                                        context.getString(R.string.sidebar_worktree_chat_no_base_branch)
                                    return@launch
                                }
                        }
                if (!skipPreflight) {
                    val loaded = loadGitBranchesWithStatus(repository, base)
                    val gitResult =
                        loaded.getOrNull() ?: run {
                            worktreeChatError =
                                loaded.exceptionOrNull()?.let { GitBranchDisplayMapper.userVisibleMessage(it) }
                                    ?: context.getString(R.string.sidebar_worktree_chat_no_base_branch)
                            return@launch
                        }
                    val alert =
                        TurnGitPreflightPolicy.alertFor(
                            status = gitResult.status,
                            branches = gitResult,
                            operation =
                                TurnGitPreflightOperation.createManagedWorktree(
                                    baseBranch = branch,
                                    changeTransfer = changeTransfer,
                                ),
                        )
                    if (alert != null) {
                        pendingWorktreeChat = PendingSidebarWorktreeChat(base, branch, changeTransfer)
                        worktreeGitSyncAlert = alert
                        return@launch
                    }
                }
                WorktreeFlowCoordinator(repository).startNewManagedWorktreeChat(base, branch, changeTransfer)
                showWorktreeSheet = false
                worktreeSheetBasePath = null
                onThreadSelected()
            } catch (e: Exception) {
                worktreeChatError = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            } finally {
                worktreeChatBusy = false
            }
        }
    }

    val allCollapsed = collapsibleGroupIds.isNotEmpty() && collapsedGroupIds.containsAll(collapsibleGroupIds)
    fun toggleGroups() {
        collapsedGroupIds = if (allCollapsed) collapsedGroupIds - collapsibleGroupIds else collapsedGroupIds + collapsibleGroupIds
        expandedGroupIds = expandedGroupIds - collapsibleGroupIds
    }
    var refreshing by remember(repository) { mutableStateOf(false) }
    var refreshFailure by remember(repository) { mutableStateOf<String?>(null) }
    fun refreshList() {
        if (refreshing) return
        refreshing = true
        refreshFailure = null
        scope.launch {
            try {
                repository.refreshThreads()
                readError = null
                pinError = null
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                Log.e("RemodexSidebar", "operation=refreshThreads stage=refresh_list", e)
                refreshFailure = e.localizedMessage ?: e.javaClass.simpleName
            } finally { refreshing = false }
        }
    }
    val bridgeConnected = conn is ConnectionState.Connected

    Column(
        modifier =
            modifier
                .fillMaxHeight()
                .fillMaxWidth()
                .background(sidebarColors.background)
                .padding(horizontal = 12.dp),
    ) {
        if (searching) {
            SidebarSearchField(
                query = query,
                onQueryChange = { updated ->
                    query = updated
                    searchResults.requestScrollToItem(0)
                },
                focusOnOpen = true,
                showCancel = true,
                onCancel = ::closeSearch,
                modifier = Modifier.padding(top = 6.dp, bottom = 6.dp),
            )
        } else {
            SidebarBrandHeader(
                colors = sidebarColors,
                drawerOpen = drawerOpen,
                navigation = {
                    if (inProject) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            RemodexCircleIconButton(
                                onClick = { projectId = null },
                                contentDescription = stringResource(R.string.drawer_back_projects),
                                size = 36.dp,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = null,
                                    modifier = Modifier.size(19.dp),
                                    tint = sidebarColors.primaryText,
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = selectedProject?.let {
                                        if (it.kind == SidebarThreadGroupKind.Chats) stringResource(R.string.sidebar_tab_chats) else it.label
                                    }.orEmpty(),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = sidebarColors.primaryText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                selectedProject?.projectPath?.takeIf { it.isNotBlank() }?.let { path ->
                                    Text(
                                        text = path,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = sidebarColors.mutedText.copy(alpha = 0.80f),
                                        maxLines = 1,
                                        overflow = TextOverflow.MiddleEllipsis,
                                    )
                                }
                            }
                        }
                    } else {
                        SidebarListTabRow(
                            selected = listTab,
                            onSelected = { listTab = it },
                            modifier = Modifier.widthIn(max = 160.dp),
                        )
                    }
                },
                onMoreMenu =
                    SidebarMoreMenuCallbacks(
                        onOpenArchivedChats = onOpenArchivedChats,
                        onRefreshThreads = ::refreshList,
                        onOpenConnections = onOpenMyDevices,
                        toggleGroups = if (collapsibleGroupIds.isEmpty()) null else ::toggleGroups,
                        allCollapsed = allCollapsed,
                    ),
                onOpenSettings = onOpenSettings,
                onSearch = {
                    searchResults.requestScrollToItem(0)
                    searching = true
                },
            )
        }

        val hasStatusChips = needsYouIds.isNotEmpty() || liveWorkingIds.isNotEmpty() || liveUnreadIds.isNotEmpty() || statusFilter != SidebarStatusFilter.None
        if (!searching && hasStatusChips) {
            val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
            val amberDot = if (isDark) Color(0xFFFFB74D) else Color(0xFFD97706)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 2.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (needsYouIds.isNotEmpty() || statusFilter == SidebarStatusFilter.NeedsYou) {
                    SidebarStatusPill(
                        selected = statusFilter == SidebarStatusFilter.NeedsYou,
                        label = stringResource(R.string.sidebar_filter_needs_you, needsYouIds.size),
                        dotColor = amberDot,
                        onClick = {
                            statusFilter = if (statusFilter == SidebarStatusFilter.NeedsYou) SidebarStatusFilter.None else SidebarStatusFilter.NeedsYou
                        },
                    )
                }
                if (liveWorkingIds.isNotEmpty() || statusFilter == SidebarStatusFilter.Working) {
                    SidebarStatusPill(
                        selected = statusFilter == SidebarStatusFilter.Working,
                        label = stringResource(R.string.sidebar_filter_working, liveWorkingIds.size),
                        dotColor = sidebarColors.green,
                        onClick = {
                            statusFilter = if (statusFilter == SidebarStatusFilter.Working) SidebarStatusFilter.None else SidebarStatusFilter.Working
                        },
                    )
                }
                if (liveUnreadIds.isNotEmpty() || statusFilter == SidebarStatusFilter.Unread) {
                    SidebarStatusPill(
                        selected = statusFilter == SidebarStatusFilter.Unread,
                        label = stringResource(R.string.sidebar_filter_unread, liveUnreadIds.size),
                        dotColor = sidebarColors.unread,
                        onClick = {
                            statusFilter = if (statusFilter == SidebarStatusFilter.Unread) SidebarStatusFilter.None else SidebarStatusFilter.Unread
                        },
                    )
                }
            }
        }
        if (searching) {
            val count = visibleGroups.single().totalCount
            val summary = when {
                query.isBlank() -> stringResource(R.string.drawer_all_count, count)
                count > 0 -> stringResource(R.string.drawer_matches, count)
                else -> stringResource(R.string.drawer_no_matches)
            }
            Text(
                text = summary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelMedium,
                color = sidebarColors.secondaryText,
            )
        } else if (filterNeedsYou && visibleGroups.isEmpty()) {
            SidebarEmptyHintCard(stringResource(R.string.sidebar_filter_needs_you_empty), sidebarColors)
        } else if (ready && visibleGroups.isEmpty()) {
            SidebarEmptyHintCard(stringResource(R.string.drawer_empty), sidebarColors)
        }
        if (refreshing) {
            androidx.compose.material3.LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp)
                    .clip(CircleShape),
            )
        }
        refreshFailure?.let { error ->
            SidebarInlineErrorBanner(
                message = stringResource(R.string.drawer_refresh_failed, error),
                actionLabel = stringResource(R.string.workspace_text_preview_retry),
                onAction = ::refreshList,
            )
        }
        readError?.let { error ->
            SidebarInlineErrorBanner(
                message = stringResource(R.string.sidebar_mark_read_failed, error),
            )
        }
        pinError?.let { error ->
            SidebarInlineErrorBanner(
                message = stringResource(R.string.sidebar_pin_failed, error),
                actionLabel = stringResource(R.string.workspace_text_preview_retry),
                actionEnabled = !pinBusy,
                onAction = {
                    scope.launch {
                        try {
                            repository.refreshThreads()
                            pinError = null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            pinError = failure.message
                            Log.e("RemodexSidebarPins", "operation=pin-refresh", failure)
                        }
                    }
                },
            )
        }
        worktreeChatError?.let { err ->
            SidebarInlineErrorBanner(message = err)
        }
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth(),
        ) {
            SidebarRunAnimation(enabled = animateRunningRows) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize()
                    .singleOwnerPageEntry(if (inProject) 2 else listTab.ordinal) { from, to -> to < from },
                flingBehavior = rememberSessionFling(),
                contentPadding = PaddingValues(top = 2.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(
                    when {
                        inProject -> 2.dp
                        directory -> 1.dp
                        else -> 0.dp
                    },
                ),
            ) {
                if (directory) {
                    fun emitProjectRow(sectionPrefix: String, group: SidebarThreadGroup) {
                        item(key = "$sectionPrefix-${group.id}", contentType = "project-row") {
                            val isCurrentProject = activeId != null && group.threads.any { it.id == activeId }
                            val hasRunning = group.threads.any { it.id in workingIds }
                            val hasUnread = group.threads.any { it.id in liveUnreadIds }
                            val disambiguationParent =
                                if (group.kind == SidebarThreadGroupKind.Project &&
                                    group.label.lowercase() in projectDirectorySections.duplicateLabels
                                ) {
                                    parentDirectoryLabel(group.projectPath)
                                } else {
                                    null
                                }
                            RepoHeader(
                                group = group,
                                modifier = Modifier.fillMaxWidth(),
                                worktreeChatBusy = worktreeChatBusy,
                                colors = sidebarColors,
                                directory = true,
                                selectedProject = isCurrentProject,
                                hasRunningThread = hasRunning,
                                hasUnreadThread = hasUnread,
                                disambiguationParent = disambiguationParent,
                                collapsed = false,
                                onToggleCollapse = { projectId = group.id },
                                onNewChatInProject =
                                    if (group.kind == SidebarThreadGroupKind.Project && group.projectPath != null) {
                                        {
                                            openNewChatDraft(
                                                NewChatDraftSource.folderChat,
                                                preferredProjectPath = group.projectPath,
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                onNewWorktreeInProject =
                                    if (
                                        FeatureFlags.gitIntegrationEnabled &&
                                        group.kind == SidebarThreadGroupKind.Project &&
                                        group.projectPath != null &&
                                        ready &&
                                        bridgeConnected
                                    ) {
                                        {
                                            worktreeChatError = null
                                            worktreeSheetBasePath = group.projectPath
                                            showWorktreeSheet = true
                                        }
                                    } else {
                                        null
                                    },
                                onArchiveProjectGroup =
                                    if (group.kind == SidebarThreadGroupKind.Project && ready && pinDeviceId != null) {
                                        {
                                            archiveGroupTarget = group
                                            archiveGroupError = null
                                        }
                                    } else {
                                        null
                                    },
                                onDeleteLocalGroup =
                                    if (group.kind == SidebarThreadGroupKind.Project) {
                                        {
                                            deleteLocalGroupTarget = group
                                            deleteLocalGroupError = null
                                        }
                                    } else {
                                        null
                                    },
                                onOpenArchivedChats = null,
                            )
                        }
                    }

                    if (projectDirectorySections.recent.isNotEmpty()) {
                        val recentCollapsed = PROJECT_SECTION_RECENT_ID in collapsedGroupIds
                        item(key = "hdr-$PROJECT_SECTION_RECENT_ID", contentType = "section-header") {
                            SidebarSectionHeaderRow(
                                icon = Icons.Outlined.History,
                                label = stringResource(R.string.session_recent),
                                count = projectDirectorySections.recent.size,
                                collapsed = recentCollapsed,
                                colors = sidebarColors,
                                onToggle = {
                                    collapsedGroupIds = if (recentCollapsed) {
                                        collapsedGroupIds - PROJECT_SECTION_RECENT_ID
                                    } else {
                                        collapsedGroupIds + PROJECT_SECTION_RECENT_ID
                                    }
                                },
                            )
                        }
                        if (!recentCollapsed) {
                            projectDirectorySections.recent.forEach { group ->
                                emitProjectRow("proj-recent", group)
                            }
                        }

                        if (projectDirectorySections.remaining.isNotEmpty()) {
                            val allCollapsedSection = PROJECT_SECTION_ALL_ID in collapsedGroupIds
                            item(key = "hdr-$PROJECT_SECTION_ALL_ID", contentType = "section-header") {
                                SidebarSectionHeaderRow(
                                    icon = Icons.Outlined.Folder,
                                    label = stringResource(R.string.session_all_projects),
                                    count = projectDirectorySections.remaining.size,
                                    collapsed = allCollapsedSection,
                                    colors = sidebarColors,
                                    onToggle = {
                                        collapsedGroupIds = if (allCollapsedSection) {
                                            collapsedGroupIds - PROJECT_SECTION_ALL_ID
                                        } else {
                                            collapsedGroupIds + PROJECT_SECTION_ALL_ID
                                        }
                                    },
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                            if (!allCollapsedSection) {
                                projectDirectorySections.remaining.forEach { group ->
                                    emitProjectRow("proj-all", group)
                                }
                            }
                        }
                    } else {
                        projectDirectorySections.remaining.forEach { group ->
                            emitProjectRow("proj-flat", group)
                        }
                    }
                } else if (inProject) {
                    projectDetailSections.forEachIndexed { sectionIndex, section ->
                        val isCollapsed = showProjectDetailHeaders && section.id in collapsedGroupIds
                        if (showProjectDetailHeaders) {
                            item(key = "hdr-${section.id}", contentType = "section-header") {
                                val (sectionIcon, sectionLabelRes) = when (section.kind) {
                                    SidebarProjectDetailSectionKind.Working -> Icons.Outlined.Bolt to R.string.drawer_working
                                    SidebarProjectDetailSectionKind.Pinned -> Icons.Outlined.PushPin to R.string.session_pinned
                                    SidebarProjectDetailSectionKind.Today -> Icons.Outlined.History to R.string.session_time_today
                                    SidebarProjectDetailSectionKind.Last7Days -> Icons.Outlined.History to R.string.session_time_last_7_days
                                    SidebarProjectDetailSectionKind.Earlier -> Icons.Outlined.History to R.string.session_time_earlier
                                }
                                SidebarSectionHeaderRow(
                                    icon = sectionIcon,
                                    label = stringResource(sectionLabelRes),
                                    count = section.threads.size,
                                    collapsed = isCollapsed,
                                    colors = sidebarColors,
                                    onToggle = {
                                        collapsedGroupIds = if (isCollapsed) {
                                            collapsedGroupIds - section.id
                                        } else {
                                            collapsedGroupIds + section.id
                                        }
                                    },
                                    modifier = Modifier.padding(top = if (sectionIndex > 0) 8.dp else 0.dp),
                                )
                            }
                        }
                        if (isCollapsed) return@forEachIndexed
                        items(
                            items = section.threads,
                            key = { "${section.id}/thread/${it.id}" },
                            contentType = { "thread" },
                        ) { thread ->
                            val isActive = thread.id == activeId
                            val isRunning =
                                runningTurnByThread.containsKey(thread.id) ||
                                    protectedRunningFallback.contains(thread.id)
                            val onSelectThread = {
                                val receipt = activity?.threads?.get(thread.id)
                                val device = pinDeviceId
                                readError = null
                                if (ready && device != null && receipt?.unread == true) scope.launch {
                                    try { repository.markThreadRead(thread.id, device, receipt.revision) }
                                    catch (cancelled: CancellationException) { throw cancelled }
                                    catch (failure: Exception) {
                                        Log.e("RemodexSidebarActivity", "operation=mark-read stage=row-selection thread=${thread.id} revision=${receipt.revision}", failure)
                                        readError = context.getString(threadActionError(failure))
                                    }
                                }
                                scope.launch {
                                    repository.setActiveThreadId(thread.id)
                                    onThreadSelected()
                                }
                                Unit
                            }
                            val onRenameThread = {
                                renameTarget = thread
                                renameError = null
                            }
                            val onDeleteThread = {
                                deleteLocalTarget = thread
                                deleteLocalError = null
                            }
                            val receipt = activity?.threads?.get(thread.id)
                            val isUnread = receipt?.unread == true
                            val canToggleRead = ready && pinDeviceId != null && receipt != null
                            val onToggleReadState = {
                                val device = pinDeviceId
                                val currentReceipt = activity?.threads?.get(thread.id)
                                if (ready && device != null && currentReceipt != null) {
                                    readError = null
                                    val markUnread = !currentReceipt.unread
                                    scope.launch {
                                        try {
                                            if (markUnread) {
                                                repository.markThreadUnread(thread.id, device, currentReceipt.revision)
                                            } else {
                                                repository.markThreadRead(thread.id, device, currentReceipt.revision)
                                            }
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (failure: Exception) {
                                            Log.e(
                                                "RemodexSidebarActivity",
                                                "operation=${if (markUnread) "mark-unread" else "mark-read"} stage=long-press-menu thread=${thread.id} revision=${currentReceipt.revision}",
                                                failure,
                                            )
                                            readError = context.getString(threadActionError(failure))
                                        }
                                    }
                                }
                            }
                            val menu = remember(pinDeviceId, thread.id) { PressContextMenuState() }
                            Box(Modifier.observeMenuPress(menu)) {
                                SidebarThreadRow(
                                    thread = thread,
                                    selected = isActive,
                                    projectLabel = null,
                                    isRunning = isRunning,
                                    isUnread = isUnread,
                                    needsAnswer = thread.id in questionIds || thread.id == pendingApproval?.threadId,
                                    hasQuestions = thread.id in questionThreads,
                                    onAnswerRequest = {
                                        if (thread.id == pendingApproval?.threadId) {
                                            onSelectThread()
                                        } else {
                                            questionSheets.open(thread.id)
                                        }
                                    },
                                    activeMetadata = activeChatMetadata,
                                    colors = sidebarColors,
                                    onSelect = onSelectThread,
                                    onActionsRequest = menu::open,
                                )
                                PressContextMenu(menu) {
                                    if (canToggleRead) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(if (isUnread) R.string.sidebar_mark_read else R.string.sidebar_mark_unread)) },
                                            leadingIcon = { Icon(if (isUnread) Icons.Outlined.MarkChatRead else Icons.Outlined.MarkChatUnread, null) },
                                            onClick = { menu.close(); onToggleReadState() },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (thread.id in pinnedIds) R.string.sidebar_unpin_thread else R.string.sidebar_pin_thread)) },
                                        leadingIcon = { Icon(Icons.Outlined.PushPin, null) },
                                        enabled = pinsLoaded && !pinBusy,
                                        onClick = { menu.close(); togglePin(thread) },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.sidebar_thread_rename)) },
                                        enabled = ready && pinDeviceId != null,
                                        leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                                        onClick = { menu.close(); onRenameThread() },
                                    )
                                    val canChange = ready && pinDeviceId != null && !isRunning
                                    if (thread.supportsHostActions) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.thread_archive)) },
                                            leadingIcon = { Icon(Icons.Outlined.Archive, null) },
                                            enabled = canChange,
                                            onClick = { menu.close(); hostAction = PendingThreadAction(thread, ThreadHostAction.Archive) },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.sidebar_thread_delete_local)) },
                                        leadingIcon = { Icon(Icons.Outlined.RemoveCircleOutline, null) },
                                        onClick = { menu.close(); onDeleteThread() },
                                    )
                                    if (thread.supportsHostActions) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.thread_delete_permanently)) },
                                            leadingIcon = { Icon(Icons.Outlined.DeleteForever, null) },
                                            colors = androidx.compose.material3.MenuDefaults.itemColors(
                                                textColor = MaterialTheme.colorScheme.error,
                                                leadingIconColor = MaterialTheme.colorScheme.error,
                                            ),
                                            enabled = canChange,
                                            onClick = { menu.close(); hostAction = PendingThreadAction(thread, ThreadHostAction.Delete) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else visibleGroups.forEachIndexed { groupIndex, group ->
                if (home) item(key = "hdr-${group.id}", contentType = "section-header") {
                    val isCollapsed = group.id in collapsedGroupIds
                        RepoHeader(
                            group = group,
                            modifier = Modifier.padding(
                                top = if (groupIndex > 0) 8.dp else 0.dp,
                            ),
                            worktreeChatBusy = worktreeChatBusy,
                            colors = sidebarColors,
                            directory = false,
                            collapsed = isCollapsed,
                            onToggleCollapse = {
                            // Reopening a section starts with its compact preview again.
                            expandedGroupIds = expandedGroupIds - group.id
                            collapsedGroupIds =
                                if (isCollapsed) {
                                    collapsedGroupIds - group.id
                                } else {
                                    collapsedGroupIds + group.id
                                }
                        },
                        onNewChatInProject = null,
                        onNewWorktreeInProject = null,
                        onArchiveProjectGroup = null,
                        onDeleteLocalGroup = null,
                        onOpenArchivedChats = null,
                    )
                }
                if (home && group.id in collapsedGroupIds) return@forEachIndexed
                items(
                    items = group.visibleThreads,
                    key = { "${group.id}/thread/${it.id}" },
                    contentType = { "thread" },
                ) { thread ->
                    val isActive = thread.id == activeId
                    val isRunning =
                        runningTurnByThread.containsKey(thread.id) ||
                            protectedRunningFallback.contains(thread.id)
                    val onSelectThread = {
                        // The clicked row is an explicit read action; use its server revision,
                        // not a later revision that may arrive while opening the conversation.
                        val receipt = activity?.threads?.get(thread.id)
                        val device = pinDeviceId
                        readError = null
                        if (ready && device != null && receipt?.unread == true) scope.launch {
                            try { repository.markThreadRead(thread.id, device, receipt.revision) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) {
                                Log.e("RemodexSidebarActivity", "operation=mark-read stage=row-selection thread=${thread.id} revision=${receipt.revision}", failure)
                                readError = context.getString(threadActionError(failure))
                            }
                        }
                        scope.launch {
                            repository.setActiveThreadId(thread.id)
                            onThreadSelected()
                            if (searching) closeSearch()
                        }
                        Unit
                    }
                    val onRenameThread = {
                        renameTarget = thread
                        renameError = null
                    }
                    val onDeleteThread = {
                        deleteLocalTarget = thread
                        deleteLocalError = null
                    }
                    val receipt = activity?.threads?.get(thread.id)
                    val isUnread = receipt?.unread == true
                    val canToggleRead = ready && pinDeviceId != null && receipt != null
                    val onToggleReadState = {
                        val device = pinDeviceId
                        val currentReceipt = activity?.threads?.get(thread.id)
                        if (ready && device != null && currentReceipt != null) {
                            readError = null
                            val markUnread = !currentReceipt.unread
                            scope.launch {
                                try {
                                    if (markUnread) {
                                        repository.markThreadUnread(thread.id, device, currentReceipt.revision)
                                    } else {
                                        repository.markThreadRead(thread.id, device, currentReceipt.revision)
                                    }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (failure: Exception) {
                                    Log.e(
                                        "RemodexSidebarActivity",
                                        "operation=${if (markUnread) "mark-unread" else "mark-read"} stage=long-press-menu thread=${thread.id} revision=${currentReceipt.revision}",
                                        failure,
                                    )
                                    readError = context.getString(threadActionError(failure))
                                }
                            }
                        }
                    }
                    val menu = remember(pinDeviceId, thread.id) { PressContextMenuState() }
                    Box(Modifier.observeMenuPress(menu)) {
                        val shortcut = searching || home || filterNeedsYou
                        SidebarThreadRow(
                            thread = thread,
                            selected = isActive,
                            projectLabel = if (shortcut && !SidebarThreadGrouping.isProjectless(thread, projectlessRoots)) thread.projectDisplayName else null,
                            isRunning = isRunning,
                            isUnread = isUnread,
                            needsAnswer = thread.id in questionIds || thread.id == pendingApproval?.threadId,
                            hasQuestions = thread.id in questionThreads,
                            onAnswerRequest = {
                                if (thread.id == pendingApproval?.threadId) {
                                    onSelectThread()
                                } else {
                                    questionSheets.open(thread.id)
                                }
                            },
                            activeMetadata = activeChatMetadata,
                            colors = sidebarColors,
                            onSelect = onSelectThread,
                            onActionsRequest = menu::open,
                        )
                        PressContextMenu(menu) {
                            if (canToggleRead) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (isUnread) R.string.sidebar_mark_read else R.string.sidebar_mark_unread)) },
                                    leadingIcon = { Icon(if (isUnread) Icons.Outlined.MarkChatRead else Icons.Outlined.MarkChatUnread, null) },
                                    onClick = { menu.close(); onToggleReadState() },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(if (thread.id in pinnedIds) R.string.sidebar_unpin_thread else R.string.sidebar_pin_thread)) },
                                leadingIcon = { Icon(Icons.Outlined.PushPin, null) },
                                enabled = pinsLoaded && !pinBusy,
                                onClick = { menu.close(); togglePin(thread) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.sidebar_thread_rename)) },
                                enabled = ready && pinDeviceId != null,
                                leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                                onClick = { menu.close(); onRenameThread() },
                            )
                            val canChange = ready && pinDeviceId != null && !isRunning
                            if (thread.supportsHostActions) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.thread_archive)) },
                                    leadingIcon = { Icon(Icons.Outlined.Archive, null) },
                                    enabled = canChange,
                                    onClick = { menu.close(); hostAction = PendingThreadAction(thread, ThreadHostAction.Archive) },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.sidebar_thread_delete_local)) },
                                leadingIcon = { Icon(Icons.Outlined.RemoveCircleOutline, null) },
                                onClick = { menu.close(); onDeleteThread() },
                            )
                            if (thread.supportsHostActions) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.thread_delete_permanently)) },
                                    leadingIcon = { Icon(Icons.Outlined.DeleteForever, null) },
                                    colors = androidx.compose.material3.MenuDefaults.itemColors(
                                        textColor = MaterialTheme.colorScheme.error,
                                        leadingIconColor = MaterialTheme.colorScheme.error,
                                    ),
                                    enabled = canChange,
                                    onClick = { menu.close(); hostAction = PendingThreadAction(thread, ThreadHostAction.Delete) },
                                )
                            }
                        }
                    }
                }
                if (home &&
                    (
                        group.hiddenCount > 0 ||
                            (group.id in expandedGroupIds && group.totalCount > SIDEBAR_THREADS_PER_GROUP)
                    )
                ) {
                    item(key = "more-${group.id}", contentType = "show-more") {
                        ShowAllRow(
                            expanded = group.id in expandedGroupIds,
                            hiddenCount = group.hiddenCount,
                            onClick = {
                                expandedGroupIds =
                                    if (group.id in expandedGroupIds) {
                                        expandedGroupIds - group.id
                                    } else {
                                        expandedGroupIds + group.id
                                    }
                            },
                        )
                    }
                }
            }
            }
            }
        }
        if (!searching) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = SidebarFloatingBarBottomPadding),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                SidebarQuotaFooterBar(
                    modifier = Modifier.fillMaxWidth(),
                )
                SidebarFloatingActionBar(
                    chatEnabled = ready && !worktreeChatBusy,
                    onChat = {
                        val target = sidebarFloatingChatDraftTarget(selectedProject?.projectPath.takeIf { inProject })
                        openNewChatDraft(
                            target.source,
                            preferredProjectPath = target.preferredProjectPath,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        ThreadRenameDialog(
            visible = renameTarget != null,
            initialName = renameTarget?.displayTitle.orEmpty(),
            busy = renameBusy,
            error = renameError,
            onDismiss = {
                if (!renameBusy) {
                    renameTarget = null
                    renameError = null
                }
            },
            onConfirm = { newName ->
                val target = renameTarget ?: return@ThreadRenameDialog
                if (newName.isBlank()) {
                    renameError = context.getString(R.string.thread_rename_dialog_empty)
                    return@ThreadRenameDialog
                }
                renameBusy = true
                renameError = null
                scope.launch {
                    try {
                        repository.renameThread(target.id, newName)
                        renameTarget = null
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        Log.e("RemodexTitle", "operation=thread/name/set", error)
                        renameError = context.getString(threadActionError(error))
                    } finally {
                        renameBusy = false
                    }
                }
            },
        )
        hostAction?.let { pending ->
            ThreadActionDialog(repository, pending, pinDeviceId, pending.thread.id in workingIds) { hostAction = null }
        }
        deleteLocalTarget?.let { target ->
            RemodexAlertDialog(
                onDismissRequest = {
                    if (!deleteLocalBusy) {
                        deleteLocalTarget = null
                        deleteLocalError = null
                    }
                },
                title = { Text(stringResource(R.string.sidebar_thread_delete_local_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.sidebar_thread_delete_local_message, target.displayTitle))
                        deleteLocalError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                },
                confirmButton = {
                    DialogConfirmButton(
                        destructive = true,
                        enabled = !deleteLocalBusy,
                        onClick = {
                            deleteLocalBusy = true
                            deleteLocalError = null
                            scope.launch {
                                runCatching {
                                    repository.deleteThreadLocally(target.id)
                                }.onSuccess {
                                    deleteLocalTarget = null
                                }.onFailure { e ->
                                    deleteLocalError = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                                }
                                deleteLocalBusy = false
                            }
                        },
                    ) {
                        Text(
                            text =
                                if (deleteLocalBusy) {
                                    stringResource(R.string.sidebar_thread_delete_local_deleting)
                                } else {
                                    stringResource(R.string.sidebar_thread_delete_local_confirm)
                                },
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        enabled = !deleteLocalBusy,
                        onClick = {
                            deleteLocalTarget = null
                            deleteLocalError = null
                        },
                    ) {
                        Text(stringResource(android.R.string.cancel))
                    }
                },
            )
        }
        archiveGroupTarget?.let { group ->
            RemodexAlertDialog(
                onDismissRequest = {
                    if (!archiveGroupBusy) {
                        archiveGroupTarget = null
                        archiveGroupError = null
                    }
                },
                title = { Text(stringResource(R.string.sidebar_project_archive_title, group.label)) },
                text = {
                    Column(
                        Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (archiveGroupError == null) Text(stringResource(R.string.sidebar_project_archive_message))
                        archiveGroupError?.let { ArchiveReportContent(it) }
                    }
                },
                confirmButton = {
                    DialogConfirmButton(
                        enabled = !archiveGroupBusy && (archiveGroupError != null || (ready && pinDeviceId != null)),
                        onClick = {
                            if (archiveGroupError != null) {
                                archiveGroupTarget = null
                                archiveGroupError = null
                                return@DialogConfirmButton
                            }
                            archiveGroupBusy = true
                            archiveGroupError = null
                            val ids = SidebarThreadGrouping.liveThreadIdsForGroup(group, threads)
                            val titles = threads.associate { it.id to it.displayTitle }
                            scope.launch {
                                try {
                                    repository.archiveThreadGroup(ids)
                                    archiveGroupTarget = null
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (error: Exception) {
                                    Log.e("RemodexArchive", "operation=thread/archive stage=project", error)
                                    archiveGroupError = ArchiveReport(error, titles)
                                } finally {
                                    archiveGroupBusy = false
                                }
                            }
                        },
                    ) {
                        Text(
                            text =
                                if (archiveGroupError != null) {
                                    stringResource(android.R.string.ok)
                                } else if (archiveGroupBusy) {
                                    stringResource(R.string.sidebar_project_archive_busy)
                                } else {
                                    stringResource(R.string.sidebar_project_archive_confirm)
                                },
                        )
                    }
                },
                dismissButton = {
                    if (archiveGroupError == null) TextButton(
                        enabled = !archiveGroupBusy,
                        onClick = {
                            archiveGroupTarget = null
                            archiveGroupError = null
                        },
                    ) {
                        Text(stringResource(android.R.string.cancel))
                    }
                },
            )
        }
        deleteLocalGroupTarget?.let { group ->
            RemodexAlertDialog(
                onDismissRequest = {
                    if (!deleteLocalGroupBusy) {
                        deleteLocalGroupTarget = null
                        deleteLocalGroupError = null
                    }
                },
                title = { Text(stringResource(R.string.sidebar_project_delete_local_title, group.label)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.sidebar_project_delete_local_message))
                        deleteLocalGroupError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                },
                confirmButton = {
                    DialogConfirmButton(
                        destructive = true,
                        enabled = !deleteLocalGroupBusy,
                        onClick = {
                            deleteLocalGroupBusy = true
                            deleteLocalGroupError = null
                            scope.launch {
                                runCatching {
                                    val ids = SidebarThreadGrouping.liveThreadIdsForGroup(group, threads)
                                    repository.deleteLocalThreadGroup(ids)
                                }.onSuccess {
                                    deleteLocalGroupTarget = null
                                }.onFailure { e ->
                                    deleteLocalGroupError = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                                }
                                deleteLocalGroupBusy = false
                            }
                        },
                    ) {
                        Text(
                            text =
                                if (deleteLocalGroupBusy) {
                                    stringResource(R.string.sidebar_project_delete_local_busy)
                                } else {
                                    stringResource(R.string.sidebar_project_delete_local_confirm)
                                },
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        enabled = !deleteLocalGroupBusy,
                        onClick = {
                            deleteLocalGroupTarget = null
                            deleteLocalGroupError = null
                        },
                    ) {
                        Text(stringResource(android.R.string.cancel))
                    }
                },
            )
        }
        SidebarNewWorktreeSheet(
            repository = repository,
            visible = showWorktreeSheet,
            baseProjectPath = worktreeSheetBasePath,
            busy = worktreeChatBusy,
            onDismiss = {
                showWorktreeSheet = false
                worktreeSheetBasePath = null
                worktreeChatError = null
            },
            onCreate = { basePath, baseBranch, transfer ->
                startManagedWorktreeChat(
                    baseProjectPath = basePath,
                    selectedBaseBranch = baseBranch,
                    changeTransfer = transfer,
                )
            },
        )
        worktreeGitSyncAlert?.let { alert ->
            fun dismissWorktreeAlert() {
                worktreeGitSyncAlert = null
                pendingWorktreeChat = null
            }

            RemodexAlertDialog(
                onDismissRequest = { dismissWorktreeAlert() },
                title = { Text(alert.title) },
                text = { Text(alert.message) },
                confirmButton = {
                    Column {
                        alert.buttons
                            .filter { it.role != TurnGitSyncAlertButtonRole.cancel }
                            .forEach { button ->
                                TextButton(
                                    onClick = {
                                        when (button.action) {
                                            TurnGitSyncAlertAction.continuePendingGitOperation,
                                            TurnGitSyncAlertAction.continueGitBranchOperation,
                                            -> {
                                                val pending = pendingWorktreeChat
                                                dismissWorktreeAlert()
                                                if (pending != null) {
                                                    startManagedWorktreeChat(
                                                        preselected = pending,
                                                        changeTransfer = pending.changeTransfer,
                                                        skipPreflight = true,
                                                    )
                                                }
                                            }
                                            TurnGitSyncAlertAction.pullRebase -> {
                                                val pending = pendingWorktreeChat
                                                dismissWorktreeAlert()
                                                if (pending != null) {
                                                    worktreeChatBusy = true
                                                    scope.launch {
                                                        runCatching {
                                                            com.remodex.mobile.services.GitActionsService(
                                                                repository,
                                                                pending.baseProjectPath,
                                                            ).pull()
                                                        }.onFailure { e ->
                                                            worktreeChatError =
                                                                GitBranchDisplayMapper.userVisibleMessage(e)
                                                        }
                                                        worktreeChatBusy = false
                                                    }
                                                }
                                            }
                                            else -> dismissWorktreeAlert()
                                        }
                                    },
                                ) {
                                    Text(
                                        text = button.title,
                                        color =
                                            if (button.role == TurnGitSyncAlertButtonRole.destructive) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                    )
                                }
                            }
                        if (alert.buttons.none { it.role != TurnGitSyncAlertButtonRole.cancel }) {
                            TextButton(onClick = { dismissWorktreeAlert() }) {
                                Text(stringResource(android.R.string.ok))
                            }
                        }
                    }
                },
                dismissButton = {
                    val cancel = alert.buttons.firstOrNull { it.role == TurnGitSyncAlertButtonRole.cancel }
                    if (cancel != null && alert.buttons.size > 1) {
                        TextButton(onClick = { dismissWorktreeAlert() }) {
                            Text(cancel.title)
                        }
                    }
                },
            )
        }
    }
}

private data class PendingSidebarWorktreeChat(
    val baseProjectPath: String,
    val baseBranch: String,
    val changeTransfer: GitWorktreeChangeTransferMode,
)

internal data class SidebarFloatingChatDraftTarget(
    val source: NewChatDraftSource,
    val preferredProjectPath: String?,
)

internal fun sidebarFloatingChatDraftTarget(selectedProjectPath: String?): SidebarFloatingChatDraftTarget =
    SidebarFloatingChatDraftTarget(
        source = if (selectedProjectPath == null) NewChatDraftSource.generalChat else NewChatDraftSource.folderChat,
        preferredProjectPath = selectedProjectPath,
    )

@Composable
private fun SidebarStatusPill(
    selected: Boolean,
    label: String,
    dotColor: Color,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) colors.onSurface else colors.composerToolColor(),
        contentColor = if (selected) colors.surface else colors.onSurface,
        border = if (selected) null else BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier.semantics { this.selected = selected },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.5.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun SidebarEmptyHintCard(
    text: String,
    colors: SidebarColorPalette,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        shape = RoundedCornerShape(14.dp),
        color = colors.selectedRow.copy(alpha = 0.55f),
        border = BorderStroke(0.75.dp, colors.border.copy(alpha = 0.42f)),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.secondaryText,
        )
    }
}

@Composable
private fun SidebarInlineErrorBanner(
    message: String,
    actionLabel: String? = null,
    actionEnabled: Boolean = true,
    onAction: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        shape = RoundedCornerShape(11.dp),
        color = scheme.errorContainer,
        contentColor = scheme.onErrorContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = message,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (actionLabel != null && onAction != null) {
                TextButton(
                    onClick = onAction,
                    enabled = actionEnabled,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onErrorContainer,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

private const val PROJECT_SECTION_RECENT_ID = "__proj_recent__"
private const val PROJECT_SECTION_ALL_ID = "__proj_all__"

@Composable
private fun SidebarSectionHeaderRow(
    icon: ImageVector,
    label: String,
    count: Int,
    collapsed: Boolean,
    colors: SidebarColorPalette,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val disclosure = stringResource(if (collapsed) R.string.sidebar_state_collapsed else R.string.sidebar_state_expanded)
    val headerShape = RoundedCornerShape(9.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 34.dp)
            .clip(headerShape)
            .semantics { stateDescription = disclosure }
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.mutedText.copy(alpha = 0.78f),
            modifier = Modifier.size(13.5.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.secondaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = count.toString(),
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            color = colors.mutedText.copy(alpha = 0.78f),
        )
        val angle by androidx.compose.animation.core.animateFloatAsState(
            if (collapsed) -90f else 0f,
            androidx.compose.animation.core.tween(
                220,
                easing = androidx.compose.animation.core.CubicBezierEasing(.215f, .61f, .355f, 1f),
            ),
            label = "section disclosure",
        )
        Icon(
            imageVector = Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            tint = colors.mutedText.copy(alpha = 0.78f),
            modifier = Modifier.size(16.dp).rotate(angle),
        )
    }
}

@Composable
private fun RepoHeader(
    group: SidebarThreadGroup,
    modifier: Modifier,
    worktreeChatBusy: Boolean,
    colors: SidebarColorPalette,
    onNewChatInProject: (() -> Unit)?,
    onNewWorktreeInProject: (() -> Unit)? = null,
    onArchiveProjectGroup: (() -> Unit)? = null,
    onDeleteLocalGroup: (() -> Unit)? = null,
    onOpenArchivedChats: (() -> Unit)? = null,
    directory: Boolean,
    selectedProject: Boolean = false,
    hasRunningThread: Boolean = false,
    hasUnreadThread: Boolean = false,
    disambiguationParent: String? = null,
    collapsed: Boolean = false,
    onToggleCollapse: (() -> Unit)? = null,
) {
    val menu = remember(group.id) { PressContextMenuState() }
    val hasMenuActions =
        onNewChatInProject != null ||
            onNewWorktreeInProject != null ||
            onArchiveProjectGroup != null ||
            onDeleteLocalGroup != null
    val canCollapse = !directory
    val disclosure = stringResource(if (collapsed) R.string.sidebar_state_collapsed else R.string.sidebar_state_expanded)

    Box(if (hasMenuActions) modifier.observeMenuPress(menu) else modifier) {
        if (directory) {
            val rowShape = RoundedCornerShape(12.dp)
            val relativeTime = remember(group.sortDate) {
                group.sortDate.takeIf { it != java.time.Instant.EPOCH }?.let {
                    SidebarRelativeTimeFormatter.compactRelativeTime(start = it, end = java.time.Instant.now())
                }
            }
            val chatCountText = pluralStringResource(R.plurals.sidebar_chat_count, group.totalCount, group.totalCount)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 1.dp)
                    .clip(rowShape)
                    .background(if (selectedProject) colors.selectedRow else Color.Transparent, rowShape)
                    .then(
                        if (selectedProject) {
                            Modifier.border(BorderStroke(0.75.dp, colors.border.copy(alpha = 0.68f)), rowShape)
                        } else {
                            Modifier
                        },
                    )
                    .combinedClickable(
                        role = Role.Button,
                        onClick = { if (onOpenArchivedChats != null) onOpenArchivedChats() else onToggleCollapse?.invoke() },
                        onLongClickLabel = stringResource(R.string.sidebar_project_actions_cd),
                        onLongClick = if (hasMenuActions && !worktreeChatBusy) menu::open else null,
                    )
                    .semantics { this.selected = selectedProject }
                    .padding(horizontal = 10.dp, vertical = 8.5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier.size(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = group.leadingIcon(),
                        contentDescription = null,
                        tint = if (selectedProject) colors.primaryText.copy(alpha = 0.90f) else colors.secondaryText,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val label = if (group.kind == SidebarThreadGroupKind.Chats) {
                        stringResource(R.string.sidebar_tab_chats)
                    } else {
                        group.label
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selectedProject || hasUnreadThread) FontWeight.SemiBold else FontWeight.Medium,
                        color = colors.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (hasRunningThread) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(colors.green),
                            )
                            Text(
                                text = stringResource(R.string.drawer_working),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = colors.green,
                                maxLines = 1,
                                softWrap = false,
                            )
                            Text(
                                text = "·",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.mutedText.copy(alpha = 0.55f),
                            )
                        } else if (hasUnreadThread) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(colors.unread),
                            )
                            Text(
                                text = stringResource(R.string.sidebar_unread_badge),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = colors.unread,
                                maxLines = 1,
                                softWrap = false,
                            )
                            Text(
                                text = "·",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.mutedText.copy(alpha = 0.55f),
                            )
                        }
                        val metaSummary = listOfNotNull(
                            disambiguationParent,
                            chatCountText,
                            relativeTime,
                        ).joinToString(" · ")
                        Text(
                            text = metaSummary,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = colors.mutedText.copy(alpha = 0.80f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (worktreeChatBusy) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                } else if (onNewChatInProject != null) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.sidebar_new_chat_in_project),
                                onClick = onNewChatInProject,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(LucideR.drawable.lucide_ic_plus),
                            contentDescription = stringResource(R.string.sidebar_new_chat_in_project),
                            tint = colors.secondaryText,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        } else {
            val headerShape = RoundedCornerShape(9.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 34.dp)
                    .clip(headerShape)
                    .then(if (canCollapse) Modifier.semantics { stateDescription = disclosure } else Modifier)
                    .combinedClickable(
                        role = Role.Button,
                        onClick = { if (onOpenArchivedChats != null) onOpenArchivedChats() else onToggleCollapse?.invoke() },
                        onLongClickLabel = stringResource(R.string.sidebar_project_actions_cd),
                        onLongClick = if (hasMenuActions && !worktreeChatBusy) menu::open else null,
                    )
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = group.leadingIcon(),
                    contentDescription = null,
                    tint = colors.mutedText.copy(alpha = 0.78f),
                    modifier = Modifier.size(13.5.dp),
                )
                val label = when (group.kind) {
                    SidebarThreadGroupKind.Pinned -> stringResource(R.string.session_pinned)
                    SidebarThreadGroupKind.Working -> stringResource(R.string.drawer_working)
                    SidebarThreadGroupKind.Updated -> stringResource(R.string.drawer_updated)
                    else -> stringResource(R.string.session_recent)
                }
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.secondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = group.totalCount.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.mutedText.copy(alpha = 0.78f),
                )
                if (canCollapse) {
                    val angle by androidx.compose.animation.core.animateFloatAsState(
                        if (collapsed) -90f else 0f,
                        androidx.compose.animation.core.tween(
                            220,
                            easing = androidx.compose.animation.core.CubicBezierEasing(.215f, .61f, .355f, 1f),
                        ),
                        label = "project disclosure",
                    )
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colors.mutedText.copy(alpha = 0.78f),
                        modifier = Modifier.size(16.dp).rotate(angle),
                    )
                }
            }
        }

        if (hasMenuActions) {
            PressContextMenu(menu) {
                onNewChatInProject?.let { action ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sidebar_new_chat_in_project)) },
                        leadingIcon = { Icon(painterResource(LucideR.drawable.lucide_ic_plus), null) },
                        onClick = {
                            menu.close()
                            action()
                        },
                    )
                }
                onNewWorktreeInProject?.let { action ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sidebar_new_managed_worktree_chat)) },
                        onClick = {
                            menu.close()
                            action()
                        },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(LucideR.drawable.lucide_ic_git_branch),
                                contentDescription = null,
                            )
                        },
                    )
                }
                onArchiveProjectGroup?.let { action ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sidebar_project_archive_menu)) },
                        onClick = {
                            menu.close()
                            action()
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Archive,
                                contentDescription = null,
                            )
                        },
                    )
                }
                onDeleteLocalGroup?.let { action ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(R.string.sidebar_thread_delete_local),
                                color = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menu.close()
                            action()
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ShowAllRow(
    expanded: Boolean,
    hiddenCount: Int,
    onClick: () -> Unit,
) {
    val colors = rememberSidebarColorPalette()
    val angle by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = androidx.compose.animation.core.tween(180),
        label = "ShowMoreChevron",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 34.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = if (expanded) {
                stringResource(R.string.sidebar_group_show_less)
            } else {
                stringResource(R.string.sidebar_group_show_more, hiddenCount)
            },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = colors.secondaryText,
        )
        Icon(
            imageVector = Icons.Filled.KeyboardArrowDown,
            contentDescription = null,
            tint = colors.mutedText,
            modifier = Modifier.size(16.dp).rotate(angle),
        )
    }
}

private fun SidebarThreadGroup.leadingIcon(): ImageVector =
    when (kind) {
        SidebarThreadGroupKind.Pinned -> Icons.Outlined.PushPin
        SidebarThreadGroupKind.Working -> Icons.Outlined.Bolt
        SidebarThreadGroupKind.Recent, SidebarThreadGroupKind.Updated -> Icons.Outlined.History
        SidebarThreadGroupKind.Archived -> Icons.Outlined.Archive
        SidebarThreadGroupKind.Chats -> Icons.Outlined.ChatBubbleOutline
        SidebarThreadGroupKind.Project -> {
            val t = threads.firstOrNull()
            when {
                t == null -> Icons.Outlined.Folder
                t.normalizedProjectPath == null -> Icons.Outlined.ChatBubbleOutline
                t.isManagedWorktreeProject -> Icons.Outlined.AccountTree
                else -> Icons.Outlined.Folder
            }
        }
    }

private fun filterThreadsForSidebar(
    threads: List<CodexThread>,
    query: String,
): List<CodexThread> {
    val t = query.trim().lowercase()
    if (t.isEmpty()) return threads
    return threads.filter { thread ->
        thread.displayTitle.lowercase().contains(t) ||
            thread.id.lowercase().contains(t) ||
            (thread.preview?.lowercase()?.contains(t) == true) ||
            (thread.cwd?.lowercase()?.contains(t) == true)
    }
}
