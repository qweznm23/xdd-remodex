package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.model.CommandActivity
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.data.HistoryMessageMerge
import com.remodex.mobile.data.ThreadHistoryDecoder
import com.remodex.mobile.ui.agent.TimelineListItem
import com.remodex.mobile.ui.agent.toTimelineListItems
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class CommandActivitySummaryTest {
    private fun history() = ThreadHistoryDecoder.decodeFromThreadRead("thread",
        JSONValue.fromJsonElement(Json.parseToJsonElement(
            """{"turns":[{"id":"turn","items":[
                {"type":"commandExecution","id":"1","command":"wrapped","status":"completed","commandActions":[{"type":"read"},{"type":"read"}]},
                {"type":"commandExecution","id":"2","command":"wrapped","status":"completed","commandActions":[{"type":"search"}]},
                {"type":"commandExecution","id":"3","command":"wrapped","status":"failed","commandActions":[{"type":"listFiles"}]},
                {"type":"commandExecution","id":"4","command":"cat x","status":"declined","commandActions":[{"type":"unknown"}]},
                {"type":"commandExecution","id":"5","command":"rg key src","status":"inProgress"}
            ]}]}""",
        )).objectValue!!,
    )

    @Test fun typedActionsCountOncePerExecutionAndFallbackOnlyWithoutMetadata() {
        val rows = history()
        val summary = requireNotNull(commandSummary(rows))
        assertEquals(5, summary.total)
        assertEquals(1, summary.running)
        assertEquals(1, summary.failures)
        assertEquals(1, summary.stopped)
        assertEquals(mapOf(CommandActivity.Read to 1, CommandActivity.Search to 2,
            CommandActivity.ListFiles to 1, CommandActivity.Run to 1), summary.counts)
        assertNull(commandSummary(rows.map { it.copy(threadId = "antigravity:thread") }))
        assertNull(commandSummary(listOf(rows.first().copy(text = "Context compacted"))))
    }

    @Test fun terminalHistoryKeepsTypeAndCountWhenOlderRunningPageArrives() {
        val rows = history()
        val completed = rows.map { it.copy(text = it.text.replace("running>", "completed>")) }
        val merged = HistoryMessageMerge.mergeItemPage(completed, rows.map { it.copy(commandActivity = null) })
        val group = assertIs<TimelineListItem.CommandExecutionGroup>(merged.toTimelineListItems().single())
        val summary = requireNotNull(commandSummary(group.messages))
        assertEquals(5, summary.total)
        assertEquals(0, summary.running)
        assertEquals(CommandActivity.Read, group.messages.first().commandActivity)
    }

    @Test fun twoCommandsGroupAndFinishedActivityKeepsCountsOnBothSidesOfAReply() {
        val rows = history().map { it.copy(text = it.text.replace("running>", "completed>")) }
        val pair = rows.take(2).toTimelineListItems(collapseLatestTurn = false, activeTurnId = "turn")
        assertEquals(2, assertIs<TimelineListItem.CommandExecutionGroup>(pair.single()).messages.size)
        val reply = rows.first().copy(
            id = "reply", itemId = "reply", role = com.remodex.mobile.core.model.CodexMessageRole.assistant,
            kind = com.remodex.mobile.core.model.CodexMessageKind.chat, text = "Progress", commandActivity = null,
        )
        val items = (rows.take(2) + reply + rows.drop(2)).toTimelineListItems()
        assertEquals(reply, assertIs<TimelineListItem.Single>(items[1]).message)
        val groups = items.filterIsInstance<TimelineListItem.AssistantWorkGroup>()
        assertEquals(listOf(2, 3), groups.map { commandSummary(it.messages)?.total })
    }
}
