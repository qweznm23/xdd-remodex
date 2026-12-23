package com.remodex.mobile.ui.sidebar

import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.CodexThreadSyncState
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SidebarNeedsYouFilterTest {
    private fun fakeThread(id: String, title: String = id) =
        CodexThread(
            id = id,
            title = title,
            syncState = CodexThreadSyncState.live,
        )

    @Test
    fun `computeNeedsYouThreadIds unions pending approval and question thread ids within live threads`() {
        val live = listOf(fakeThread("t1"), fakeThread("antigravity:desktop:abc"), fakeThread("t3"))
        val ids = computeNeedsYouThreadIds(
            liveThreads = live,
            pendingApprovalThreadId = "antigravity:desktop:abc",
            pendingQuestionThreadIds = setOf("t1", "archived-dead"),
            questionThreadIds = setOf("t3", "not-live"),
        )
        assertEquals(setOf("antigravity:desktop:abc", "t1", "t3"), ids)
    }

    @Test
    fun `filterSidebarGroupsForNeedsYou drops empty groups and keeps only matching threads`() {
        val t1 = fakeThread("t1")
        val t2 = fakeThread("t2")
        val t3 = fakeThread("t3")
        val groups = listOf(
            SidebarThreadGroup("g1", "Repo A", SidebarThreadGroupKind.Project, Instant.EPOCH, "/a", listOf(t1, t2), listOf(t1, t2)),
            SidebarThreadGroup("g2", "Repo B", SidebarThreadGroupKind.Project, Instant.EPOCH, "/b", listOf(t3), listOf(t3)),
        )
        val filtered = filterSidebarGroupsForNeedsYou(groups, setOf("t2"))
        assertEquals(1, filtered.size)
        assertEquals("g1", filtered.single().id)
        assertEquals(listOf(t2), filtered.single().visibleThreads)
        assertTrue(filterSidebarGroupsForNeedsYou(groups, emptySet()).isEmpty())
    }
}
