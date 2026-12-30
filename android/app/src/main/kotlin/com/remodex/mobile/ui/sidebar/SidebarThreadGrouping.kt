package com.remodex.mobile.ui.sidebar

import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.CodexThreadSyncState
import java.time.Instant
import java.time.ZoneId

/**
 * Parity with [SidebarThreadGrouping.swift](../../../../../../../../CodexMobile/CodexMobile/Views/Sidebar/SidebarThreadGrouping.swift).
 */
enum class SidebarThreadGroupKind {
    Pinned,
    Recent,
    Working,
    Updated,
    Project,
    Chats,
    Archived;

    val canCollapse: Boolean get() = this == Pinned || this == Recent || this == Project
}

data class SidebarThreadGroup(
    val id: String,
    val label: String,
    val kind: SidebarThreadGroupKind,
    val sortDate: Instant,
    val projectPath: String?,
    val threads: List<CodexThread>,
    val visibleThreads: List<CodexThread> = threads,
    val hiddenCount: Int = 0,
    val totalCount: Int = threads.size,
)

object SidebarThreadGrouping {
    private const val CHATS_GROUP_ID = "__chats__"

    fun makeGroups(
        threads: List<CodexThread>,
        pinnedThreadIds: List<String> = emptyList(),
        recentThreadIds: List<String> = emptyList(),
        includeEmptyShortcuts: Boolean = false,
        projectlessRoots: List<String> = emptyList(),
    ): List<SidebarThreadGroup> {
        val byId = threads.filter { it.syncState == CodexThreadSyncState.live }.associateBy { it.id }
        val pinned = pinnedThreadIds.distinct().mapNotNull { byId[it] }
        val pinnedIds = pinned.mapTo(hashSetOf()) { it.id }
        val remaining = threads.filterNot { it.id in pinnedIds }
        val pinnedGroup = pinned.takeIf { it.isNotEmpty() || includeEmptyShortcuts }?.let {
            SidebarThreadGroup(id = "__pinned__", label = "Pinned", kind = SidebarThreadGroupKind.Pinned,
                sortDate = Instant.EPOCH, projectPath = null, threads = it)
        }
        // Recent is a shortcut list: visiting a chat must not remove or reorder its project section.
        val recent = recentThreadIds.distinct().filterNot { it in pinnedIds }.mapNotNull { byId[it] }.take(30)
        val recentGroup = recent.takeIf { it.isNotEmpty() || includeEmptyShortcuts }?.let {
            SidebarThreadGroup(id = "__recent__", label = "Recently used", kind = SidebarThreadGroupKind.Recent,
                sortDate = Instant.EPOCH, projectPath = null, threads = it)
        }
        val archivedThreads = threads.filter { it.syncState == CodexThreadSyncState.archivedLocal }
        val (chats, projects) = remaining.partition { isProjectless(it, projectlessRoots) }
        val projectGroups = makeProjectGroups(threads = projects)
        val chatsGroup = makeChatsGroup(threads = chats)
        val sortedArchived = sortThreadsByRecentActivity(archivedThreads)
        val archivedGroup =
            sortedArchived.firstOrNull()?.let { first ->
                SidebarThreadGroup(
                    id = "archived",
                    label = "Archived (${sortedArchived.size})",
                    kind = SidebarThreadGroupKind.Archived,
                    sortDate = first.updatedAt ?: first.createdAt ?: Instant.EPOCH,
                    projectPath = null,
                    threads = sortedArchived,
                )
            }
        return listOfNotNull(pinnedGroup, recentGroup) + projectGroups + listOfNotNull(chatsGroup, archivedGroup)
    }

    fun applyGroupLimit(
        groups: List<SidebarThreadGroup>,
        limit: Int,
        expandedGroupIds: Set<String> = emptySet(),
        pinnedThreadIds: Set<String> = emptySet(),
    ): List<SidebarThreadGroup> {
        val safeLimit = limit.coerceAtLeast(0)
        return groups.map { group ->
            val expanded = group.id in expandedGroupIds
            if (expanded || group.threads.size <= safeLimit) {
                group.copy(
                    visibleThreads = group.threads,
                    hiddenCount = 0,
                    totalCount = group.threads.size,
                )
            } else {
                val head = group.threads.take(safeLimit)
                val pinnedFromTail =
                    if (pinnedThreadIds.isEmpty()) {
                        emptyList()
                    } else {
                        group.threads.drop(safeLimit).filter { it.id in pinnedThreadIds }
                    }
                val visible = head + pinnedFromTail
                group.copy(
                    visibleThreads = visible,
                    hiddenCount = group.threads.size - visible.size,
                    totalCount = group.threads.size,
                )
            }
        }
    }

    /**
     * Resolves all live thread IDs for a project group, including threads not in the
     * currently-visible filtered list. Parity: iOS [liveThreadIDsForProjectGroup].
     */
    fun liveThreadIdsForGroup(
        group: SidebarThreadGroup,
        allThreads: List<CodexThread>,
    ): List<String> {
        if (group.kind != SidebarThreadGroupKind.Project) return emptyList()
        return sortThreadsByRecentActivity(
            allThreads.filter { thread ->
                thread.syncState != CodexThreadSyncState.archivedLocal &&
                    projectGroupId(thread) == group.id
            },
        ).map { it.id }
    }

    internal fun isProjectless(thread: CodexThread, roots: List<String>): Boolean {
        fun normalize(path: String) = path.replace('\\', '/').trimEnd('/')
        val path = thread.normalizedProjectPath?.let(::normalize) ?: return true
        if (thread.metadata?.get("remodexLegacyProjectlessCwd")?.stringValue?.let(::normalize) == path) return true
        if (roots.any { root ->
            val base = normalize(root)
            base.isNotEmpty() && (path == base || path.startsWith("$base/"))
        }) return true
        return "/.codex/threads/" in path || generatedChatPath.containsMatchIn(path)
    }

    private val generatedChatPath = Regex("/Documents/Codex/[0-9]{4}-[0-9]{2}-[0-9]{2}/[^/]+")

    private fun makeProjectGroup(
        projectKey: String,
        threads: List<CodexThread>,
    ): SidebarThreadGroup {
        val sortedThreads = sortThreadsByRecentActivity(threads)
        val representative = sortedThreads.first()
        val sortDate = representative.updatedAt ?: representative.createdAt ?: Instant.EPOCH
        return SidebarThreadGroup(
            id = "project:$projectKey",
            label = representative.projectDisplayName,
            kind = SidebarThreadGroupKind.Project,
            sortDate = sortDate,
            projectPath = representative.normalizedProjectPath,
            threads = sortedThreads,
        )
    }

    private fun makeProjectGroups(threads: List<CodexThread>): List<SidebarThreadGroup> {
        val liveByProject = LinkedHashMap<String, MutableList<CodexThread>>()
        for (thread in threads) {
            if (thread.syncState == CodexThreadSyncState.archivedLocal) continue
            if (thread.normalizedProjectPath == null) continue
            liveByProject.getOrPut(thread.projectKey) { mutableListOf() }.add(thread)
        }
        return liveByProject
            .map { (key, list) -> makeProjectGroup(key, list) }
            .sortedWith { lhs, rhs ->
                // Conversation activity may reorder children, never their project sections.
                val byName = lhs.label.compareTo(rhs.label, ignoreCase = true)
                if (byName != 0) byName else lhs.id.compareTo(rhs.id)
            }
    }

    private fun makeChatsGroup(threads: List<CodexThread>): SidebarThreadGroup? {
        val chatThreads =
            sortThreadsByRecentActivity(
                threads.filter { thread ->
                    thread.syncState != CodexThreadSyncState.archivedLocal
                },
            )
        val first = chatThreads.firstOrNull() ?: return null
        return SidebarThreadGroup(
            id = CHATS_GROUP_ID,
            label = "Chats",
            kind = SidebarThreadGroupKind.Chats,
            sortDate = first.updatedAt ?: first.createdAt ?: Instant.EPOCH,
            projectPath = null,
            threads = chatThreads,
        )
    }

    internal fun sortThreadsByRecentActivity(threads: List<CodexThread>): List<CodexThread> =
        threads.sortedWith { lhs, rhs ->
            val l = lhs.updatedAt ?: lhs.createdAt ?: Instant.EPOCH
            val r = rhs.updatedAt ?: rhs.createdAt ?: Instant.EPOCH
            when {
                l != r -> r.compareTo(l)
                else -> lhs.id.compareTo(rhs.id)
            }
        }

    private fun projectGroupId(thread: CodexThread): String = "project:${thread.projectKey}"
}

/** All providers share server-backed pin, visit and running state. */
internal fun sidebarHomeGroups(
    live: List<CodexThread>,
    pinnedIds: List<String>,
    recentIds: List<String>,
    workingIds: Set<String>,
): List<SidebarThreadGroup> {
    val byId = live.associateBy { it.id }
    val running = SidebarThreadGrouping.sortThreadsByRecentActivity(workingIds.mapNotNull(byId::get))
    val pinned = pinnedIds.distinct().mapNotNull(byId::get)
    val displayed = workingIds + pinnedIds
    val recent = recentIds.distinct().mapNotNull(byId::get)
    val useActivity = recent.isEmpty()
    val history = if (useActivity) {
        SidebarThreadGrouping.sortThreadsByRecentActivity(live).filterNot { it.id in displayed }
    } else recent.filterNot { it.id in displayed }
    // Preserve OpenCode's existing activity fallback until it supplies visit records.
    val updated = if (useActivity) emptyList() else SidebarThreadGrouping.sortThreadsByRecentActivity(
        live.filter { it.id.startsWith("opencode:") && it.id !in displayed && it.id !in recentIds },
    )
    return buildList {
        fun section(kind: SidebarThreadGroupKind, rows: List<CodexThread>) {
            if (rows.isNotEmpty()) add(SidebarThreadGroup("home/${kind.name}", "", kind, Instant.EPOCH, null, rows))
        }
        section(SidebarThreadGroupKind.Working, running)
        section(SidebarThreadGroupKind.Pinned, pinned)
        section(if (useActivity) SidebarThreadGroupKind.Updated else SidebarThreadGroupKind.Recent, history)
        section(SidebarThreadGroupKind.Updated, updated)
    }
}

internal const val SIDEBAR_RECENT_PROJECTS_LIMIT = 3
internal const val SIDEBAR_PROJECT_SPLIT_THRESHOLD = 4

internal data class SidebarProjectDirectorySections(
    val recent: List<SidebarThreadGroup>,
    val remaining: List<SidebarThreadGroup>,
    val duplicateLabels: Set<String>,
)

internal fun parentDirectoryLabel(projectPath: String?): String? {
    val normalized = projectPath?.replace('\\', '/')?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
    val parent = normalized.substringBeforeLast('/', missingDelimiterValue = "")
    return parent.substringAfterLast('/', missingDelimiterValue = parent).takeIf { it.isNotBlank() }
}

/**
 * Splits the project directory into a concise "Recent" tier (running projects first, then most recently active)
 * and a deduplicated alphabetical "All projects" tier once the project list grows beyond [SIDEBAR_PROJECT_SPLIT_THRESHOLD].
 */
internal fun partitionSidebarProjectsForDirectory(
    groups: List<SidebarThreadGroup>,
    workingThreadIds: Set<String> = emptySet(),
    recentLimit: Int = SIDEBAR_RECENT_PROJECTS_LIMIT,
    splitThreshold: Int = SIDEBAR_PROJECT_SPLIT_THRESHOLD,
): SidebarProjectDirectorySections {
    val duplicateLabels = groups
        .asSequence()
        .filter { it.kind == SidebarThreadGroupKind.Project }
        .groupingBy { it.label.lowercase() }
        .eachCount()
        .filterValues { it > 1 }
        .keys

    fun hasRunning(group: SidebarThreadGroup): Boolean =
        workingThreadIds.isNotEmpty() && group.threads.any { it.id in workingThreadIds }

    val activityComparator = Comparator<SidebarThreadGroup> { lhs, rhs ->
        val lhsChats = lhs.kind == SidebarThreadGroupKind.Chats
        val rhsChats = rhs.kind == SidebarThreadGroupKind.Chats
        if (lhsChats != rhsChats) return@Comparator if (lhsChats) 1 else -1
        val lhsRunning = hasRunning(lhs)
        val rhsRunning = hasRunning(rhs)
        if (lhsRunning != rhsRunning) return@Comparator if (lhsRunning) -1 else 1
        val byDate = rhs.sortDate.compareTo(lhs.sortDate)
        if (byDate != 0) return@Comparator byDate
        val byName = lhs.label.compareTo(rhs.label, ignoreCase = true)
        if (byName != 0) byName else lhs.id.compareTo(rhs.id)
    }

    if (groups.size <= splitThreshold) {
        return SidebarProjectDirectorySections(
            recent = emptyList(),
            remaining = groups.sortedWith(activityComparator),
            duplicateLabels = duplicateLabels,
        )
    }

    val projectOnly = groups.filter { it.kind == SidebarThreadGroupKind.Project }
    val recentProjects = projectOnly
        .sortedWith(activityComparator)
        .take(recentLimit.coerceAtLeast(1))
    val recentIds = recentProjects.mapTo(hashSetOf()) { it.id }
    val remaining = groups.filterNot { it.id in recentIds }
    return SidebarProjectDirectorySections(
        recent = recentProjects,
        remaining = remaining,
        duplicateLabels = duplicateLabels,
    )
}

internal enum class SidebarProjectDetailSectionKind {
    Working,
    Pinned,
    Today,
    Last7Days,
    Earlier,
}

internal data class SidebarProjectDetailSection(
    val id: String,
    val kind: SidebarProjectDetailSectionKind,
    val threads: List<CodexThread>,
)

/**
 * Organizes threads inside a single project detail view into lightweight status & recency sections
 * (Working -> Pinned -> Today -> Last 7 days -> Earlier) so long histories stay scannable.
 */
internal fun groupProjectDetailThreads(
    threads: List<CodexThread>,
    pinnedIds: List<String>,
    workingIds: Set<String>,
    now: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): List<SidebarProjectDetailSection> {
    if (threads.isEmpty()) return emptyList()
    val byId = threads.associateBy { it.id }
    val working = SidebarThreadGrouping.sortThreadsByRecentActivity(
        threads.filter { it.id in workingIds },
    )
    val workingSet = working.mapTo(hashSetOf()) { it.id }
    val pinned = pinnedIds.distinct()
        .filterNot { it in workingSet }
        .mapNotNull { byId[it] }
    val claimed = workingSet + pinned.map { it.id }
    val rest = SidebarThreadGrouping.sortThreadsByRecentActivity(
        threads.filterNot { it.id in claimed },
    )

    val todayStart = now.atZone(zoneId).toLocalDate().atStartOfDay(zoneId).toInstant()
    val last7DaysStart = now.atZone(zoneId).toLocalDate().minusDays(6).atStartOfDay(zoneId).toInstant()

    val today = mutableListOf<CodexThread>()
    val last7Days = mutableListOf<CodexThread>()
    val earlier = mutableListOf<CodexThread>()

    rest.forEach { thread ->
        val ref = thread.updatedAt ?: thread.createdAt
        when {
            ref != null && !ref.isBefore(todayStart) -> today += thread
            ref != null && !ref.isBefore(last7DaysStart) -> last7Days += thread
            else -> earlier += thread
        }
    }

    return buildList {
        fun addIfNotEmpty(kind: SidebarProjectDetailSectionKind, list: List<CodexThread>) {
            if (list.isNotEmpty()) {
                add(SidebarProjectDetailSection(id = "proj-detail/${kind.name}", kind = kind, threads = list))
            }
        }
        addIfNotEmpty(SidebarProjectDetailSectionKind.Working, working)
        addIfNotEmpty(SidebarProjectDetailSectionKind.Pinned, pinned)
        addIfNotEmpty(SidebarProjectDetailSectionKind.Today, today)
        addIfNotEmpty(SidebarProjectDetailSectionKind.Last7Days, last7Days)
        addIfNotEmpty(SidebarProjectDetailSectionKind.Earlier, earlier)
    }
}
