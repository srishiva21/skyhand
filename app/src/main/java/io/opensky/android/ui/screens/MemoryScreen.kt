package io.opensky.android.ui.screens

import android.app.AlertDialog
import android.content.Context
import android.widget.LinearLayout
import io.opensky.android.R
import io.opensky.android.commands.WorkflowStore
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
    private val onNotice: (String, String) -> Unit
) {
    companion object {
        fun normalizeStepsToJsonArray(rawStepsText: String): String {
            val trimmed = rawStepsText.trim()
            if (trimmed.startsWith("[")) return trimmed
            val lines = trimmed.split('\n', ';', ',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val arr = JSONArray()
            for (line in lines) arr.put(line)
            return arr.toString()
        }
    }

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
            try {
                val jsonSteps = normalizeStepsToJsonArray(rawSteps)
                val res = engine.workflowStore.handleCommand(
                    "save workflow $nameVal $jsonSteps",
                    fromVoice = false
                ) { engine.appIndex.hasApp(it) }
                val msg = (res as? WorkflowStore.CommandResult.Message)?.text ?: "Saved"
                onNotice(context.getString(R.string.mem_shortcuts_title), msg)
                onRefresh()
            } catch (e: Exception) {
                onNotice(context.getString(R.string.mem_shortcuts_title), e.message ?: "Check shortcut commands.")
            }
        })

        engine.lastLocalCommand?.let { lastCmd ->
            scCard.addView(UiKit.secondaryButton(context, "${context.getString(R.string.mem_sc_save_last)} (“$lastCmd”)") {
                scSteps.setText(lastCmd)
                if (scName.text.isNullOrBlank()) scName.setText("quick-action")
            })
        }

        val existing = try { engine.workflowStore.loadAll() } catch (_: Exception) { mutableMapOf() }
        if (existing.isEmpty()) {
            scCard.addView(UiKit.caption(context, context.getString(R.string.mem_sc_empty), DesignTokens.Color.TEXT_3).apply {
                setPaddingRelative(0, context.dp(8), 0, 0)
            })
        } else {
            for ((name, steps) in existing) {
                scCard.addView(UiKit.secondaryButton(context, "▶  $name (${steps.size})") {
                    AlertDialog.Builder(context)
                        .setTitle(name)
                        .setMessage(steps.joinToString("\n• ", prefix = "• "))
                        .setPositiveButton(context.getString(R.string.btn_run)) { _, _ -> onRunShortcut(name) }
                        .setNegativeButton(context.getString(R.string.btn_delete)) { _, _ ->
                            engine.workflowStore.deleteWorkflow(name)
                            onRefresh()
                        }
                        .setNeutralButton(context.getString(R.string.btn_close), null)
                        .show()
                })
            }
        }
        slot.addView(scCard)

        // 2. Private Memory card
        val memCard = UiKit.card(context)
        val docs = engine.ragStore.listDocuments()
        val totalSections = docs.sumOf { it.chunkCount }
        memCard.addView(
            UiKit.heading(context, context.resources.getQuantityString(R.plurals.mem_notes_title, totalSections, totalSections))
        )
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
                withContext(Dispatchers.Main) { onRefresh() }
            }
        })

        memCard.addView(UiKit.secondaryButton(context, context.getString(R.string.mem_note_import)) {
            onLaunchImportPicker()
        })

        if (docs.isNotEmpty()) {
            memCard.addView(UiKit.sectionLabel(context, context.getString(R.string.mem_docs_section)))
            for (d in docs) {
                memCard.addView(UiKit.secondaryButton(context, "🗑  ${d.source} (${d.chunkCount})") {
                    AlertDialog.Builder(context)
                        .setTitle(d.source)
                        .setPositiveButton(context.getString(R.string.btn_delete)) { _, _ ->
                            scope.launch(Dispatchers.IO) {
                                engine.ragStore.deleteDocument(d.source)
                                withContext(Dispatchers.Main) { onRefresh() }
                            }
                        }
                        .setNegativeButton(context.getString(R.string.btn_cancel), null)
                        .show()
                })
            }

            memCard.addView(UiKit.secondaryButton(context, context.getString(R.string.mem_clear_all)) {
                AlertDialog.Builder(context)
                    .setTitle(context.getString(R.string.mem_clear_all))
                    .setPositiveButton(context.getString(R.string.btn_delete)) { _, _ ->
                        scope.launch(Dispatchers.IO) {
                            engine.ragStore.clearAll()
                            withContext(Dispatchers.Main) { onRefresh() }
                        }
                    }
                    .setNegativeButton(context.getString(R.string.btn_cancel), null)
                    .show()
            })
        }
        slot.addView(memCard)
    }
}
