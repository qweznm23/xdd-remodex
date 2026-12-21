package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.model.JSONValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AntigravityBackgroundTasksAccessoryTest {
    @Test
    fun parseAntigravityRunningTasks_handlesForegroundBackgroundDaemonAndFallbacks() {
        val raw = JSONValue.Arr(
            listOf(
                JSONValue.Obj(
                    mapOf(
                        "taskId" to JSONValue.Str("conv/task-12"),
                        "stepIndex" to JSONValue.NumLong(12),
                        "toolName" to JSONValue.Str("run_command"),
                        "toolSummary" to JSONValue.Str("运行 Gradle 单测"),
                        "description" to JSONValue.Str("./gradlew test"),
                        "startedAtMs" to JSONValue.NumLong(1797000000000),
                        "isDaemon" to JSONValue.Bool(false),
                        "mode" to JSONValue.Str("foreground"),
                        "hasLog" to JSONValue.Bool(true),
                    ),
                ),
                JSONValue.Obj(
                    mapOf(
                        "taskId" to JSONValue.Str("conv/task-5"),
                        "stepIndex" to JSONValue.NumLong(5),
                        "toolName" to JSONValue.Str("run_command"),
                        "toolSummary" to JSONValue.Str(""),
                        "description" to JSONValue.Str("python3 -m http.server 10021\n--bind 0.0.0.0"),
                        "isDaemon" to JSONValue.Bool(true),
                        // Even if a broken payload sent mode=foreground with isDaemon=true, daemon forces background.
                        "mode" to JSONValue.Str("foreground"),
                        "hasLog" to JSONValue.Bool(false),
                    ),
                ),
                JSONValue.Obj(
                    mapOf(
                        "stepIndex" to JSONValue.NumLong(99),
                        "toolName" to JSONValue.Str("command_status"),
                        "mode" to JSONValue.Str("background"),
                    ),
                ),
            ),
        )

        val parsed = parseAntigravityRunningTasks(raw)
        assertEquals(3, parsed.size)
        assertEquals(AntigravityTaskExecutionMode.Foreground, parsed[0].mode)
        assertEquals("运行 Gradle 单测", parsed[0].displayTitle)
        assertTrue(parsed[0].hasLog)

        assertEquals(AntigravityTaskExecutionMode.Background, parsed[1].mode)
        assertTrue(parsed[1].isDaemon)
        assertEquals("python3 -m http.server 10021", parsed[1].displayTitle)
        assertFalse(parsed[1].hasLog)

        assertEquals("step-99", parsed[2].taskId)
        assertEquals("command_status", parsed[2].displayTitle)
    }

    @Test
    fun summarizeAntigravityRunningTasks_splitsCountsAndDemotesForegroundWhenIdle() {
        val foregroundTask = AntigravityRunningTask(
            taskId = "t-fg",
            stepIndex = 12,
            toolName = "run_command",
            toolSummary = "打包 APK",
            description = "./gradlew assembleRelease",
            startedAtMs = 1797000000000,
            isDaemon = false,
            mode = AntigravityTaskExecutionMode.Foreground,
            hasLog = true,
        )
        val daemonTask = AntigravityRunningTask(
            taskId = "t-bg",
            stepIndex = 5,
            toolName = "run_command",
            toolSummary = "启动只读APK公网下载服务10021",
            description = "python3 -m http.server 10021",
            startedAtMs = 1796999000000,
            isDaemon = true,
            mode = AntigravityTaskExecutionMode.Background,
            hasLog = true,
        )

        assertEquals(
            AntigravityRunningTasksSummary(totalCount = 1, foregroundCount = 1, backgroundCount = 0, leadTitle = "打包 APK"),
            summarizeAntigravityRunningTasks(listOf(foregroundTask), isThreadRunning = true),
        )
        assertEquals(
            AntigravityRunningTasksSummary(totalCount = 1, foregroundCount = 0, backgroundCount = 1, leadTitle = "启动只读APK公网下载服务10021"),
            summarizeAntigravityRunningTasks(listOf(daemonTask), isThreadRunning = false),
        )
        assertEquals(
            AntigravityRunningTasksSummary(totalCount = 2, foregroundCount = 1, backgroundCount = 1, leadTitle = "打包 APK"),
            summarizeAntigravityRunningTasks(listOf(daemonTask, foregroundTask), isThreadRunning = true),
        )
        // Once thread turns idle, any unrefreshed foreground marker is demoted to background cleanly.
        assertEquals(
            AntigravityRunningTasksSummary(totalCount = 2, foregroundCount = 0, backgroundCount = 2, leadTitle = "启动只读APK公网下载服务10021"),
            summarizeAntigravityRunningTasks(listOf(daemonTask, foregroundTask), isThreadRunning = false),
        )
        assertNull(summarizeAntigravityRunningTasks(emptyList(), isThreadRunning = true).leadTitle)
    }
}
