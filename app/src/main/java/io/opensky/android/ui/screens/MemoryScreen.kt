package io.opensky.android.ui.screens

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.widget.LinearLayout
import io.opensky.android.R
import io.opensky.android.core.OpenSkyEngine
import io.opensky.android.design.DesignTokens
import io.opensky.android.ui.UiKit
import io.opensky.android.ui.UiKit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Tab 3 — Memory & Shortcuts Screen:
 * - Shortcuts: simple one-command-per-line editor (also accepts JSON) + 1-tap "Save last command as shortcut"
 * - Memory: private notes, text file import (.txt/.md/.csv/.json), per-item delete, Clear All confirmation
 */
class MemoryScreen(
    private val context: Context,
    private val engine: OpenSkyEngine,
    private val scope: CoroutineScope,
    private val onLaunchImportPicker: () -> Unit,
    private val onRunShortcut: (String) -> Unit,
    private val onRefresh: () -> Unit,
    private val onNotice: (String, String) -> Unit,
    private val isStillActive: () -> Boolean = { true }
) {
    companion object {
        /**
         * Splits newline/semicolon-separated shortcut steps (never splitting on commas,
         * so commands like "type hello, world" stay intact) into a JSON array string.
         */
        fun normalizeStepsToJsonArray(rawStepsText: String): String {
            val trimmed = rawStepsText.trim()
            if (trimmed.startsWith("[")) return trimmed
            val lines = trimmed.split('\n', ';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val arr = JSONArray()
            for (line in lines) arr.put(line)
            return arr.toString()
        }

        fun parseStepsList(rawStepsText: String): List<String> {
            val arr = JSONArray(normalizeStepsToJsonArray(rawStepsText))
            return (0 until arr.length()).map { i ->
                val el = arr.opt(i)
                if (el !is String) throw IllegalArgumentException("Expected a local command.")
                el.trim()
            }.filter { it.isNotEmpty() }
        }
    }

    private fun canShowDialog(): Boolean =
        isStillActive() && (context as? Activity)?.let { !it.isFinishing && !it.isDestroyed } != false

    fun renderInto(slot: LinearLayout) {
        // 1. Shortcuts card
        val scCard = UiKit.card(context)
        scCard.addView(UiKit.heading(context, context.getString(R.string.mem_shortcuts_title)))
        scCard.addView(UiKit.caption(context, context.getString(R.string.mem_shortcuts_lead)))

        val scName = UiKit.inputField(context, context.getString(R.string.mem_sc_name_hint))
        val scSteps = UiKit.multiLineInputField(context, context.getString(R.string.mem_sc_steps_hint), minLinesCount = 3)
        scCard.addView(scName)
        scCard.addView(scSteps)

        scCard.addView(UiKit.accentButton(context, context.getString(R.string.mem_sc_save)) {
            val nameVal = scName.text.toString().trim()
            val rawSteps = scSteps.text.toString().trim()
            if (nameVal.isEmpty() || rawSteps.isEmpty()) {
                onNotice(context.getString(R.string.mem_shortcuts_title), context.getString(R.string.mem_sc_steps_hint))
                return@accentButton
            }
            scope.launch(Dispatchers.IO) {
                try {
                    val steps = parseStepsList(rawSteps)
                    val msg = engine.workflowStore.saveWorkflow(nameVal, steps) { engine.appIndex.hasApp(it) }
                    withContext(Dispatchers.Main) {
                        if (!isStillActive()) return@withContext
                        onNotice(context.getString(R.string.mem_shortcuts_title), msg)
                        onRefresh()
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        if (isStillActive()) {
                            onNotice(context.getString(R.string.mem_shortcuts_title), e.message ?: "Check shortcut commands.")
                        }
                    }
                }
            }
        })

        engine.lastLocalCommand?.let { lastCmd ->
            scCard.addView(UiKit.secondaryButton(context, "${context.getString(R.string.mem_sc_save_last)} (“$lastCmd”)") {
                scSteps.setText(lastCmd)
                if (scName.text.isNullOrBlank()) scName.setText("quick-action")
            })
        }

        val scListBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scCard.addView(scListBox)
        slot.addView(scCard)

        // 2. Private Memory card
        val memCard = UiKit.card(context)
        val memHeading = UiKit.heading(context, context.resources.getQuantityString(R.plurals.mem_notes_title, 0, 0))
        memCard.addView(memHeading)
        memCard.addView(UiKit.caption(context, context.getString(R.string.mem_notes_lead)))

        val noteTitle = UiKit.inputField(context, context.getString(R.string.mem_note_title_hint))
        val noteBody = UiKit.multiLineInputField(context, context.getString(R.string.mem_note_body_hint), minLinesCount = 3)
        memCard.addView(noteTitle)
        memCard.addView(noteBody)

        memCard.addView(UiKit.accentButton(context, context.getString(R.string.mem_note_save)) {
            val content = noteBody.text.toString().trim()
            val title = noteTitle.text.toString().trim().ifEmpty { "Note" }
            if (content.isEmpty()) {
                onNotice(context.getString(R.string.tab_memory), context.getString(R.string.mem_note_body_hint))
                return@accentButton
            }
            scope.launch(Dispatchers.IO) {
                engine.ragStore.addDocument(title, content)
                withContext(Dispatchers.Main) { if (isStillActive()) onRefresh() }
            }
        })

        memCard.addView(UiKit.secondaryButton(context, context.getString(R.string.mem_note_import)) {
            onLaunchImportPicker()
        })

        val memDocsBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        memCard.addView(memDocsBox)
        slot.addView(memCard)

        // Load disk-backed workflows and SQLite memory documents asynchronously off the main thread
        scope.launch(Dispatchers.IO) {
            val existing = try { engine.workflowStore.loadAll() } catch (_: Exception) { mutableMapOf() }
            val docs = try { engine.ragStore.listDocuments() } catch (_: Exception) { emptyList() }
            withContext(Dispatchers.Main) {
                if (!isStillActive()) return@withContext
                bindShortcuts(scListBox, existing)
                val totalSections = docs.sumOf { it.chunkCount }
                memHeading.text = context.resources.getQuantityString(R.plurals.mem_notes_title, totalSections, totalSections)
                bindDocs(memDocsBox, docs)
            }
        }
    }

    private fun bindShortcuts(box: LinearLayout, existing: Map<String, List<String>>) {
        box.removeAllViews()
        if (existing.isEmpty()) {
            box.addView(UiKit.caption(context, context.getString(R.string.mem_sc_empty), DesignTokens.Color.TEXT_3).apply {
                setPaddingRelative(0, context.dp(8), 0, 0)
            })
            return
        }
        for ((name, steps) in existing) {
            box.addView(UiKit.secondaryButton(context, "▶  $name (${steps.size})") {
                if (!canShowDialog()) return@secondaryButton
                AlertDialog.Builder(context)
                    .setTitle(name)
                    .setMessage(steps.joinToString("\n• ", prefix = "• "))
                    .setPositiveButton(context.getString(R.string.btn_run)) { _, _ -> onRunShortcut(name) }
                    .setNegativeButton(context.getString(R.string.btn_delete)) { _, _ ->
                        scope.launch(Dispatchers.IO) {
                            try { engine.workflowStore.deleteWorkflow(name) } catch (_: Exception) {}
                            withContext(Dispatchers.Main) { if (isStillActive()) onRefresh() }
                        }
                    }
                    .setNeutralButton(context.getString(R.string.btn_close), null)
                    .show()
            })
        }
    }

    private fun bindDocs(box: LinearLayout, docs: List<io.opensky.android.rag.RagBm25Engine.DocumentSummary>) {
        box.removeAllViews()
        if (docs.isEmpty()) return
        box.addView(UiKit.sectionLabel(context, context.getString(R.string.mem_docs_section)))
        for (d in docs) {
            box.addView(UiKit.secondaryButton(context, "🗑  ${d.source} (${d.chunkCount})") {
                if (!canShowDialog()) return@secondaryButton
                AlertDialog.Builder(context)
                    .setTitle(d.source)
                    .setMessage("Remove “${d.source}” (${d.chunkCount} saved sections) from Memory?")
                    .setPositiveButton(context.getString(R.string.btn_delete)) { _, _ ->
                        scope.launch(Dispatchers.IO) {
                            engine.ragStore.deleteDocument(d.source)
                            withContext(Dispatchers.Main) { if (isStillActive()) onRefresh() }
                        }
                    }
                    .setNegativeButton(context.getString(R.string.btn_cancel), null)
                    .show()
            })
        }
        box.addView(UiKit.secondaryButton(context, context.getString(R.string.mem_clear_all)) {
            if (!canShowDialog()) return@secondaryButton
            AlertDialog.Builder(context)
                .setTitle(context.getString(R.string.mem_clear_all))
                .setMessage("Remove all saved notes and imported files from Memory?")
                .setPositiveButton(context.getString(R.string.btn_delete)) { _, _ ->
                    scope.launch(Dispatchers.IO) {
                        engine.ragStore.clearAll()
                        withContext(Dispatchers.Main) { if (isStillActive()) onRefresh() }
                    }
                }
                .setNegativeButton(context.getString(R.string.btn_cancel), null)
                .show()
        })
    }
}
