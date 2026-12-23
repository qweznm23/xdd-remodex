package com.remodex.mobile.ui.sidebar

import com.remodex.mobile.core.model.CodexThread

/**
 * Pure helpers for the sidebar "Needs you" filter (pending approvals, structured questions,
 * or conversation questions awaiting user action).
 */
internal fun computeNeedsYouThreadIds(
    liveThreads: List<CodexThread>,
    pendingApprovalThreadId: String?,
    pendingQuestionThreadIds: Set<String?>,
    questionThreadIds: Set<String>,
): Set<String> {
    if (liveThreads.isEmpty()) return emptySet()
    val liveIds = liveThreads.mapTo(HashSet(liveThreads.size)) { it.id }
    val result = LinkedHashSet<String>()
    if (!pendingApprovalThreadId.isNullOrBlank() && pendingApprovalThreadId in liveIds) {
        result += pendingApprovalThreadId
    }
    for (id in pendingQuestionThreadIds) {
        if (!id.isNullOrBlank() && id in liveIds) result += id
    }
    for (id in questionThreadIds) {
        if (id in liveIds) result += id
    }
    return result
}

internal enum class SidebarStatusFilter {
    None,
    NeedsYou,
    Working,
    Unread,
}

internal fun filterSidebarGroupsByIds(
    groups: List<SidebarThreadGroup>,
    targetIds: Set<String>,
): List<SidebarThreadGroup> {
    if (targetIds.isEmpty()) return emptyList()
    return groups.mapNotNull { group ->
        val filtered = group.threads.filter { it.id in targetIds }
        if (filtered.isEmpty()) {
            null
        } else {
            group.copy(
                threads = filtered,
                visibleThreads = filtered,
            )
        }
    }
}

internal fun filterSidebarGroupsForNeedsYou(
    groups: List<SidebarThreadGroup>,
    needsYouIds: Set<String>,
): List<SidebarThreadGroup> = filterSidebarGroupsByIds(groups, needsYouIds)
