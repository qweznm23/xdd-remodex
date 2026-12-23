package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.ui.shell.ApprovalVisualCategory
import com.remodex.mobile.ui.shell.PendingRequestPresentation
import com.remodex.mobile.ui.shell.classifyApprovalVisualCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AntigravityBatchETest {

    @Test
    fun classifiesMcpAndBrowserApprovalsAndSupportsAgySessionScope() {
        assertEquals(
            ApprovalVisualCategory.Mcp,
            classifyApprovalVisualCategory("item/tool/requestApproval", "github/create_issue", "mcp"),
        )
        assertEquals(
            ApprovalVisualCategory.Browser,
            classifyApprovalVisualCategory("item/tool/requestApproval", null, "browserAction"),
        )
        assertFalse(PendingRequestPresentation.supportsAcceptForSession("item/fileChange/requestApproval", false))
        assertTrue(PendingRequestPresentation.supportsAcceptForSession("item/fileChange/requestApproval", true))
        assertTrue(PendingRequestPresentation.supportsAcceptForSession("item/tool/requestApproval", true))
    }

    @Test
    fun decodesArtifactsAndDiffsPayloadWithPartialErrors() {
        val json = JSONValue.Obj(
            mapOf(
                "artifacts" to JSONValue.Arr(
                    listOf(
                        JSONValue.Obj(
                            mapOf(
                                "name" to JSONValue.Str("plan.md"),
                                "path" to JSONValue.Str("/tmp/plan.md"),
                                "sizeBytes" to JSONValue.NumLong(128L),
                            ),
                        ),
                    ),
                ),
                "diffs" to JSONValue.Arr(
                    listOf(
                        JSONValue.Obj(
                            mapOf(
                                "path" to JSONValue.Str("/tmp/App.kt"),
                                "status" to JSONValue.Str("added"),
                                "additions" to JSONValue.NumLong(10L),
                                "deletions" to JSONValue.NumLong(2L),
                                "unifiedDiff" to JSONValue.Str("+++ b/App.kt\n+val x = 1"),
                            ),
                        ),
                    ),
                ),
                "partialErrors" to JSONValue.Arr(
                    listOf(JSONValue.Obj(mapOf("message" to JSONValue.Str("turn diff unavailable")))),
                ),
            ),
        )
        val parsed = decodeAntigravityArtifactsPayload(json)
        assertEquals(1, parsed.artifacts.size)
        assertEquals("plan.md", parsed.artifacts.first().name)
        assertEquals(1, parsed.diffs.size)
        assertEquals("added", parsed.diffs.first().status)
        assertEquals(10, parsed.totalAdditions)
        assertEquals(2, parsed.totalDeletions)
        assertEquals(listOf("turn diff unavailable"), parsed.partialErrors)
    }

    @Test
    fun decodesAndMergesAgyNativeSlashCommandsWorkflowsSkillsAndFileMatches() {
        val catalogJson = JSONValue.Obj(
            mapOf(
                "commands" to JSONValue.Arr(
                    listOf(
                        JSONValue.Obj(
                            mapOf(
                                "name" to JSONValue.Str("deploy"),
                                "description" to JSONValue.Str("Deploy build"),
                                "source" to JSONValue.Str("workflow"),
                            ),
                        ),
                    ),
                ),
                "skills" to JSONValue.Arr(
                    listOf(
                        JSONValue.Obj(
                            mapOf(
                                "name" to JSONValue.Str("remodex-m3e"),
                                "description" to JSONValue.Str("UI guide"),
                                "path" to JSONValue.Str("/tmp/SKILL.md"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val catalog = decodeAntigravityAutocompleteCatalog(catalogJson)
        assertEquals(1, catalog.commands.size)
        assertEquals(1, catalog.skills.size)

        val parse = TurnComposerTrailingTokens.parseTrailingToken("/dep")
        val state = buildComposerAutocompleteState(
            parse = parse,
            skillSuggestions = catalog.skills,
            fileCandidates = emptyList(),
            isThreadRunning = false,
            extraSlashCommands = catalog.commands,
        )
        assertEquals("/deploy", state?.items?.firstOrNull()?.title)
        assertEquals("Workflow · Deploy build", state?.items?.firstOrNull()?.subtitle)

        val searchJson = JSONValue.Obj(
            mapOf(
                "files" to JSONValue.Arr(
                    listOf(
                        JSONValue.Obj(
                            mapOf(
                                "path" to JSONValue.Str("android/App.kt"),
                                "root" to JSONValue.Str("/repo"),
                                "fileName" to JSONValue.Str("App.kt"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val matches = decodeAntigravityFileSearchMatches(searchJson, defaultRoot = "/repo")
        assertEquals(1, matches.size)
        assertEquals("android/App.kt", matches.first().path)
    }
}
