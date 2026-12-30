package com.remodex.mobile.ui.sidebar

import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.CodexThreadSyncState
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SidebarProjectDirectoryTest {
    private fun projectGroup(
        id: String,
        label: String,
        path: String,
        sortEpochSec: Long,
        threadIds: List<String> = listOf("t-$id"),
    ): SidebarThreadGroup {
        val instant = Instant.ofEpochSecond(sortEpochSec)
        val threads = threadIds.map { tid ->
            CodexThread(
                id = tid,
                cwd = path,
                updatedAt = instant,
                syncState = CodexThreadSyncState.live,
            )
        }
        return SidebarThreadGroup(
            id = "project:$id",
            label = label,
            kind = SidebarThreadGroupKind.Project,
            sortDate = instant,
            projectPath = path,
            threads = threads,
        )
    }

    @Test
    fun `small project list stays flat ordered by running then recent activity`() {
        val alpha = projectGroup("a", "alpha", "/data/alpha", 100)
        val beta = projectGroup("b", "beta", "/data/beta", 300)
        val gamma = projectGroup("g", "gamma", "/data/gamma", 200, listOf("t-run"))

        val sections = partitionSidebarProjectsForDirectory(
            groups = listOf(alpha, beta, gamma),
            workingThreadIds = setOf("t-run"),
        )
        assertTrue(sections.recent.isEmpty())
        assertEquals(listOf("gamma", "beta", "alpha"), sections.remaining.map { it.label })
    }

    @Test
    fun `large project list lifts top recent and running projects without duplicating them below`() {
        val groups = listOf(
            projectGroup("a", "alpha", "/data/alpha", 100),
            projectGroup("b", "beta", "/data/beta", 500),
            projectGroup("c", "charlie", "/data/charlie", 200, listOf("t-active")),
            projectGroup("d", "delta", "/data/delta", 300),
            projectGroup("x", "xdd-remodex", "/data/xdd/xdd-remodex", 900),
        )

        val sections = partitionSidebarProjectsForDirectory(
            groups = groups,
            workingThreadIds = setOf("t-active"),
        )
        assertEquals(listOf("charlie", "xdd-remodex", "beta"), sections.recent.map { it.label })
        assertEquals(listOf("alpha", "delta"), sections.remaining.map { it.label })
    }

    @Test
    fun `duplicate project labels are flagged and parentDirectoryLabel extracts parent segment`() {
        val p1 = projectGroup("1", "app", "/data/projects/imes/app", 100)
        val p2 = projectGroup("2", "App", "/data/projects/xdd/app", 200)
        val p3 = projectGroup("3", "horon", "/data/codex-runtime/horon", 300)

        val sections = partitionSidebarProjectsForDirectory(listOf(p1, p2, p3))
        assertEquals(setOf("app"), sections.duplicateLabels)
        assertEquals("imes", parentDirectoryLabel("/data/projects/imes/app"))
        assertEquals("xdd", parentDirectoryLabel("C:\\projects\\xdd\\app\\"))
        assertNull(parentDirectoryLabel("/rootonly"))
        assertNull(parentDirectoryLabel(null))
    }

    @Test
    fun `groupProjectDetailThreads splits working pinned today last7days and earlier without duplication`() {
        val now = Instant.parse("2026-12-29T10:00:00Z")
        val tRun = CodexThread(id = "t-run", updatedAt = Instant.parse("2026-12-20T08:00:00Z"))
        val tPin = CodexThread(id = "t-pin", updatedAt = Instant.parse("2026-12-10T08:00:00Z"))
        val tToday = CodexThread(id = "t-today", updatedAt = Instant.parse("2026-12-29T01:00:00Z"))
        val tWeek = CodexThread(id = "t-week", updatedAt = Instant.parse("2026-12-25T12:00:00Z"))
        val tOld = CodexThread(id = "t-old", updatedAt = Instant.parse("2026-12-01T00:00:00Z"))

        val sections = groupProjectDetailThreads(
            threads = listOf(tOld, tWeek, tToday, tPin, tRun),
            pinnedIds = listOf("t-pin", "t-run"),
            workingIds = setOf("t-run"),
            now = now,
            zoneId = ZoneOffset.UTC,
        )

        assertEquals(
            listOf(
                SidebarProjectDetailSectionKind.Working,
                SidebarProjectDetailSectionKind.Pinned,
                SidebarProjectDetailSectionKind.Today,
                SidebarProjectDetailSectionKind.Last7Days,
                SidebarProjectDetailSectionKind.Earlier,
            ),
            sections.map { it.kind },
        )
        assertEquals(listOf("t-run"), sections[0].threads.map { it.id })
        assertEquals(listOf("t-pin"), sections[1].threads.map { it.id })
        assertEquals(listOf("t-today"), sections[2].threads.map { it.id })
        assertEquals(listOf("t-week"), sections[3].threads.map { it.id })
        assertEquals(listOf("t-old"), sections[4].threads.map { it.id })
    }
}
