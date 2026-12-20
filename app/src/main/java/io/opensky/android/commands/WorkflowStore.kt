package io.opensky.android.commands

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Exact port of opensky-main/app/workflows.js.
 * Supports saving, listing, running (with {{placeholder}} arguments), and deleting reusable
 * local multi-step workflows. Malformed definitions or missing workflows are caught locally
 * and NEVER forwarded to an AI model. Voice can only `run` workflows, never `save`/`delete`.
 */
class WorkflowStore(private val storageFile: File) {

    data class WorkflowStep(
        val step: ActionStep? = null,
        val kind: String, // "local", "wait", "click_label", "wait_for", "expect"
        val label: String? = null,
        val field: String? = null
    )

    data class CompiledWorkflow(
        val steps: List<WorkflowStep>,
        val fields: List<String>
    )

    companion object {
        private val MANAGES_REGEX = Regex("^(?:(?:save|delete)\\s+workflow|list\\s+workflows)\\b", RegexOption.IGNORE_CASE)
        private val RUN_REGEX = Regex("^run\\s+workflow\\b", RegexOption.IGNORE_CASE)
        private val LIST_REGEX = Regex("^list\\s+workflows(?:,?\\s+please)?$", RegexOption.IGNORE_CASE)
        private val OP_REGEX = Regex(
            "^(save|delete|run)\\s+workflow\\s+([a-z][a-z0-9 -]*?)(?: (?:with (.+)|([\\[\\{].*)))?$",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val NAME_REGEX = Regex("^[a-z][a-z0-9-]{0,47}$")
        private val TARGET_REGEX = Regex("^(click|wait for|expect) (.+)$", RegexOption.IGNORE_CASE)
        private val FIELD_REGEX = Regex("^\\{\\{([a-z][a-z0-9_]{0,31})\\}\\}$", RegexOption.IGNORE_CASE)

        fun isWorkflowCommand(text: String): Boolean {
            val req = CommandParser.withoutCommandPrefix(text.trim())
            return MANAGES_REGEX.containsMatchIn(req) || RUN_REGEX.containsMatchIn(req)
        }

        fun managesWorkflows(text: String): Boolean {
            val req = CommandParser.withoutCommandPrefix(text.trim())
            return MANAGES_REGEX.containsMatchIn(req)
        }

        fun compile(lines: List<String>, knownAppMatcher: ((String) -> Boolean)? = null): CompiledWorkflow {
            if (lines.isEmpty() || lines.size > ActionStep.MAX_STEPS) {
                throw IllegalArgumentException("Expected 1–${ActionStep.MAX_STEPS} workflow steps.")
            }
            val fields = LinkedHashSet<String>()
            val compiled = lines.map { line ->
                if (line.length > ActionStep.MAX_TEXT_LENGTH) {
                    throw IllegalArgumentException("Expected a local command.")
                }
                val command = line.trim()
                if (command.equals("wait", ignoreCase = true)) {
                    return@map WorkflowStep(step = ActionStep("wait"), kind = "wait")
                }
                val target = TARGET_REGEX.matchEntire(command)
                if (target != null) {
                    val verb = target.groupValues[1].lowercase()
                    val rawLabel = target.groupValues[2].trim()
                    val fieldMatch = FIELD_REGEX.matchEntire(rawLabel)
                    if (fieldMatch != null) {
                        val fieldName = fieldMatch.groupValues[1]
                        fields.add(fieldName)
                        WorkflowStep(kind = if (verb == "click") "click_label" else verb.replace(' ', '_'), label = rawLabel, field = fieldName)
                    } else if (rawLabel.contains('{') || rawLabel.contains('}')) {
                        throw IllegalArgumentException("Use a separate input such as click {{button}}.")
                    } else {
                        WorkflowStep(kind = if (verb == "click") "click_label" else verb.replace(' ', '_'), label = rawLabel)
                    }
                } else {
                    val local = CommandParser.parseLocal(command, "auto", knownAppMatcher)
                        ?: throw IllegalArgumentException("Unknown workflow step: $command")
                    val fieldMatch = local.text?.let { FIELD_REGEX.matchEntire(it) }
                    if (fieldMatch != null && local.action == "type") {
                        val fieldName = fieldMatch.groupValues[1]
                        fields.add(fieldName)
                        WorkflowStep(step = local, kind = "local", field = fieldName)
                    } else if (local.action == "type" || line.contains('{') || line.contains('}')) {
                        throw IllegalArgumentException("Use a separate input such as type {{query}}.")
                    } else {
                        val validated = ActionValidator.validate(listOf(local)).first()
                        WorkflowStep(step = validated, kind = "local")
                    }
                }
            }
            return CompiledWorkflow(compiled, fields.toList())
        }

        fun bind(compiled: CompiledWorkflow, jsonArg: String?, singleArg: String?): List<WorkflowStep> {
            val inputs: Map<String, String> = when {
                singleArg != null -> {
                    if (compiled.fields.size != 1) {
                        throw IllegalArgumentException(
                            if (compiled.fields.isEmpty()) "This workflow takes no inputs."
                            else "Expected inputs · ${compiled.fields.joinToString(", ")}"
                        )
                    }
                    if (singleArg.trim().isEmpty() || singleArg.length > ActionStep.MAX_TEXT_LENGTH) {
                        throw IllegalArgumentException("Expected inputs · ${compiled.fields.joinToString(", ")}")
                    }
                    mapOf(compiled.fields[0] to singleArg)
                }
                !jsonArg.isNullOrBlank() -> {
                    val obj = try { JSONObject(jsonArg) } catch (_: Exception) {
                        throw IllegalArgumentException("Check the workflow JSON.")
                    }
                    val map = mutableMapOf<String, String>()
                    val keys = obj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val v = obj.opt(k)
                        if (v !is String || v.trim().isEmpty() || v.length > ActionStep.MAX_TEXT_LENGTH) {
                            throw IllegalArgumentException("Expected inputs · ${compiled.fields.joinToString(", ")}")
                        }
                        map[k] = v
                    }
                    map
                }
                else -> emptyMap()
            }

            if (inputs.size != compiled.fields.size || compiled.fields.any { it !in inputs }) {
                throw IllegalArgumentException(
                    if (compiled.fields.isEmpty()) "This workflow takes no inputs."
                    else "Expected inputs · ${compiled.fields.joinToString(", ")}"
                )
            }

            return compiled.steps.map { ws ->
                if (ws.field == null) return@map ws
                val value = inputs[ws.field]!!
                if (ws.kind in setOf("click_label", "wait_for", "expect")) {
                    if (value.trim().isEmpty() || value.length > 96) {
                        throw IllegalArgumentException("Expected a control name up to 96 characters.")
                    }
                    ws.copy(label = value, field = null)
                } else {
                    ws.copy(step = ws.step?.copy(text = value), field = null)
                }
            }
        }
    }

    @Synchronized
    fun loadAll(): MutableMap<String, List<String>> {
        if (!storageFile.exists()) return linkedMapOf()
        val raw = storageFile.readText(Charsets.UTF_8)
        if (raw.isBlank()) return linkedMapOf()
        val obj = try { JSONObject(raw) } catch (_: Exception) {
            throw IllegalStateException("Check the saved workflows.")
        }
        val result = linkedMapOf<String, List<String>>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val arr = obj.optJSONArray(k) ?: continue
            val lines = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                lines.add(arr.optString(i))
            }
            result[k] = lines
        }
        return result
    }

    @Synchronized
    private fun persistAll(map: Map<String, List<String>>) {
        storageFile.parentFile?.mkdirs()
        val obj = JSONObject()
        for ((k, v) in map) {
            obj.put(k, JSONArray(v))
        }
        val tmp = File(storageFile.parentFile, "${storageFile.name}.${UUID.randomUUID()}")
        try {
            tmp.writeText(obj.toString(2), Charsets.UTF_8)
            try {
                Files.move(
                    tmp.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Exception) {
                Files.move(tmp.toPath(), storageFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    @Synchronized
    fun saveWorkflow(name: String, lines: List<String>, knownAppMatcher: ((String) -> Boolean)? = null): String {
        val cleanName = name.trim().lowercase().replace(Regex("\\s+"), "-")
        if (!NAME_REGEX.matches(cleanName)) {
            throw IllegalArgumentException("Use a short workflow name with letters, numbers or hyphens.")
        }
        val all = loadAll()
        if (all.containsKey(cleanName)) {
            throw IllegalArgumentException("This workflow already exists.")
        }
        val compiled = compile(lines, knownAppMatcher)
        all[cleanName] = lines
        persistAll(all)
        return "Saved " + (listOf(cleanName) + compiled.fields).joinToString(" · ")
    }

    @Synchronized
    fun deleteWorkflow(name: String): String {
        val cleanName = name.trim().lowercase().replace(Regex("\\s+"), "-")
        val all = loadAll()
        if (!all.containsKey(cleanName)) throw IllegalArgumentException("Workflow not found.")
        all.remove(cleanName)
        persistAll(all)
        return "Deleted $cleanName"
    }

    @Synchronized
    fun listNames(): List<String> = loadAll().keys.sorted()

    sealed class CommandResult {
        data class Message(val text: String) : CommandResult()
        data class Execute(val name: String, val steps: List<WorkflowStep>) : CommandResult()
    }

    fun handleCommand(
        text: String,
        fromVoice: Boolean,
        knownAppMatcher: ((String) -> Boolean)? = null
    ): CommandResult {
        var line = CommandParser.withoutCommandPrefix(text.trim())
        if (fromVoice) {
            line = line.replace(Regex("[.?!。]+$"), "").trimEnd()
        }
        if (LIST_REGEX.matches(line)) {
            val names = listNames()
            return CommandResult.Message(if (names.isEmpty()) "No saved workflows" else names.joinToString(", "))
        }
        val match = OP_REGEX.matchEntire(line)
            ?: throw IllegalArgumentException("Check the workflow name and arguments.")
        val verb = match.groupValues[1].lowercase()
        val words = match.groupValues[2]
        val single = match.groupValues[3].ifEmpty { null }
        val jsonArg = match.groupValues[4].ifEmpty { null }

        if (fromVoice && verb != "run") {
            throw IllegalArgumentException("Type changes to saved workflows in the bar.")
        }
        val name = words.trim().lowercase().replace(Regex("\\s+"), "-")
        if (!NAME_REGEX.matches(name)) {
            throw IllegalArgumentException("Use a short workflow name with letters, numbers or hyphens.")
        }
        return when (verb) {
            "save" -> {
                val arr = try { JSONArray(jsonArg ?: "") } catch (_: Exception) {
                    throw IllegalArgumentException("Check the workflow JSON.")
                }
                val lines = (0 until arr.length()).map { i ->
                    val el = arr.opt(i)
                    if (el !is String) throw IllegalArgumentException("Expected a local command.")
                    el
                }
                CommandResult.Message(saveWorkflow(name, lines, knownAppMatcher))
            }
            "delete" -> {
                if (single != null || jsonArg != null) {
                    throw IllegalArgumentException("Specify only a workflow name.")
                }
                CommandResult.Message(deleteWorkflow(name))
            }
            "run" -> {
                val all = loadAll()
                val lines = all[name] ?: throw IllegalArgumentException("Workflow not found.")
                val compiled = compile(lines, knownAppMatcher)
                val bound = bind(compiled, jsonArg, single)
                CommandResult.Execute(name, bound)
            }
            else -> throw IllegalArgumentException("Unsupported workflow operation.")
        }
    }
}
