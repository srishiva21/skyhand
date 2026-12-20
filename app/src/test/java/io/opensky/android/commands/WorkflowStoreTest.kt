package io.opensky.android.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkflowStoreTest {
    @Rule
    @JvmField
    val tmp = TemporaryFolder()

    @Test
    fun savesListsBindsAndDeletesWorkflows() {
        val store = WorkflowStore(File(tmp.root, "workflows.json"))
        assertTrue(WorkflowStore.isWorkflowCommand("save workflow find-note [\"open browser\"]"))
        assertTrue(WorkflowStore.isWorkflowCommand("run workflow find-note"))

        val saved = store.handleCommand(
            """save workflow search-docs ["open browser","click Search","type {{query}}","wait"]""",
            fromVoice = false
        )
        assertEquals(WorkflowStore.CommandResult.Message("Saved search-docs · query"), saved)

        val listed = store.handleCommand("list workflows", fromVoice = false)
        assertEquals(WorkflowStore.CommandResult.Message("search-docs"), listed)

        val run = store.handleCommand("run workflow search-docs with budget 2026", fromVoice = true)
        assertTrue(run is WorkflowStore.CommandResult.Execute)
        val exec = run as WorkflowStore.CommandResult.Execute
        assertEquals(4, exec.steps.size)
        assertEquals("click_label", exec.steps[1].kind)
        assertEquals("Search", exec.steps[1].label)
        assertEquals("budget 2026", exec.steps[2].step?.text)

        val deleted = store.handleCommand("delete workflow search-docs", fromVoice = false)
        assertEquals(WorkflowStore.CommandResult.Message("Deleted search-docs"), deleted)
    }

    @Test
    fun rejectsVoiceModificationsAndHardcodedTypeValues() {
        val store = WorkflowStore(File(tmp.root, "workflows.json"))

        // Voice cannot save or delete workflows
        var voiceBlocked = false
        try {
            store.handleCommand("""save workflow demo ["scroll down"]""", fromVoice = true)
        } catch (e: IllegalArgumentException) {
            voiceBlocked = e.message?.contains("Type changes") == true
        }
        assertTrue(voiceBlocked)

        // Hardcoded literal text in workflow `type` is rejected — must use {{placeholder}}
        var literalBlocked = false
        try {
            store.handleCommand("""save workflow secret ["type my-secret-password"]""", fromVoice = false)
        } catch (e: IllegalArgumentException) {
            literalBlocked = e.message?.contains("{{query}}") == true
        }
        assertTrue(literalBlocked)
    }
}
