package io.opensky.android.commands

import io.opensky.android.providers.optStringOrNull
import io.opensky.android.providers.optStringSafe
import org.json.JSONArray
import org.json.JSONObject

/**
 * Unified action & step model replicating opensky-main's `desktop` tool (1-8 ordered steps,
 * atomic validation before step 1 executes, mandatory `effect` risk declaration) extended for
 * native Android power actions.
 */
enum class ActionEffect(val wire: String) {
    NONE("none"),
    PAY("pay"),
    DELETE("delete"),
    SEND("send"),
    MOVE("move"),
    RUN("run"),
    AGREE("agree");

    companion object {
        val declared = setOf(PAY, DELETE, RUN, SEND, MOVE, AGREE)
        fun fromWire(value: String?): ActionEffect =
            entries.firstOrNull { it.wire.equals(value?.trim(), ignoreCase = true) } ?: NONE
    }
}

data class ActionStep(
    val action: String,
    val x: Int? = null,
    val y: Int? = null,
    val w: Int? = null,
    val h: Int? = null,
    val x2: Int? = null,
    val y2: Int? = null,
    val text: String? = null,
    val title: String? = null,
    val dy: Int? = null,
    val id: Int? = null,
    val submit: Boolean = false,
    val seconds: Int? = null,
    val effect: ActionEffect = ActionEffect.NONE
) {
    fun isMutating(): Boolean =
        action in MUTATING_ACTIONS

    fun isClickLike(): Boolean =
        action in CLICK_ACTIONS

    companion object {
        const val MAX_STEPS = 8
        const val MAX_TEXT_LENGTH = 5000
        const val MAX_SCROLL_DY = 3000

        val SUPPORTED_ACTIONS = setOf(
            "open",
            "click",
            "double_click",
            "long_press",
            "click_id",
            "tap_text",
            "move",
            "scroll",
            "swipe",
            "press",
            "type",
            "label",
            "box",
            "line",
            "copy_region",
            "record",
            "wait",
            "go_home",
            "go_back",
            "open_recents",
            "open_notifications",
            "control_media",
            "open_url",
            "youtube_search",
            "rag_search",
            "rag_save",
            "set_alarm",
            "set_timer",
            "toggle_flashlight",
            "calendar_event",
            "dial_contact"
        )

        val CLICK_ACTIONS = setOf("click", "double_click", "long_press", "click_id", "tap_text")
        val MUTATING_ACTIONS = setOf(
            "open", "click", "double_click", "long_press", "click_id", "tap_text",
            "scroll", "swipe", "press", "type", "go_home", "go_back",
            "open_recents", "open_notifications", "control_media", "open_url", "youtube_search",
            "set_alarm", "set_timer", "toggle_flashlight", "calendar_event", "dial_contact",
            "copy_region", "record"
        )
    }
}

object ActionValidator {
    private val CHORD_PATTERN = Regex(
        "^(?:(?:primary|ctrl|alt|shift|meta)\\+){0,4}(?:[a-z0-9,./=\\[\\]-]|space|enter|tab|escape|backspace|delete|home|end|left|right|up|down|pageup|pagedown)$",
        RegexOption.IGNORE_CASE
    )

    private val ALIAS_KEYS = mapOf(
        "control" to "ctrl",
        "ctl" to "ctrl",
        "cmd" to "primary",
        "command" to "primary",
        "win" to "meta",
        "windows" to "meta",
        "super" to "meta",
        "os" to "meta",
        "gui" to "meta",
        "option" to "alt",
        "opt" to "alt",
        "return" to "enter",
        "cr" to "enter",
        "esc" to "escape",
        "del" to "delete",
        "bs" to "backspace",
        "spacebar" to "space",
        "space bar" to "space",
        "arrowup" to "up",
        "arrow_up" to "up",
        "arrow up" to "up",
        "arrowdown" to "down",
        "arrow_down" to "down",
        "arrow down" to "down",
        "arrowleft" to "left",
        "arrow_left" to "left",
        "arrow left" to "left",
        "arrowright" to "right",
        "arrow_right" to "right",
        "arrow right" to "right",
        "pgup" to "pageup",
        "page_up" to "pageup",
        "page up" to "pageup",
        "prior" to "pageup",
        "pgdn" to "pagedown",
        "page_down" to "pagedown",
        "page down" to "pagedown",
        "next" to "pagedown",
        "equal" to "=",
        "equals" to "=",
        "minus" to "-",
        "dash" to "-",
        "hyphen" to "-",
        "comma" to ",",
        "period" to ".",
        "dot" to ".",
        "slash" to "/",
        "forwardslash" to "/",
        "bracketleft" to "[",
        "leftbracket" to "[",
        "bracketright" to "]",
        "rightbracket" to "]"
    )

    private val MEDIA_ACTIONS = setOf("play_pause", "play", "pause", "next", "previous", "prev", "volume_up", "volume_down")

    fun normalizeShortcut(raw: String): String {
        return raw.lowercase()
            .replace(Regex("\\s+"), " ")
            .trim()
            .replace(Regex("\\s*\\+\\s*"), "+")
            .split("+")
            .joinToString("+") { part -> ALIAS_KEYS[part] ?: part }
    }

    fun isValidChord(chord: String): Boolean = CHORD_PATTERN.matches(chord)

    /**
     * RUN-2: Validate every step in a batch (1..8) BEFORE step 1 runs.
     * Throws IllegalArgumentException if any step is malformed.
     */
    fun validate(steps: List<ActionStep>): List<ActionStep> {
        if (steps.isEmpty() || steps.size > ActionStep.MAX_STEPS) {
            throw IllegalArgumentException("Expected 1–${ActionStep.MAX_STEPS} actions")
        }
        return steps.map { validateSingle(it) }
    }

    private fun validateSingle(s: ActionStep): ActionStep {
        val a = s.action.trim().lowercase()
        if (a !in ActionStep.SUPPORTED_ACTIONS) {
            throw IllegalArgumentException("Unsupported action: $a")
        }

        if (a in setOf("open", "type", "press", "label", "tap_text", "open_url", "youtube_search", "rag_search", "rag_save", "control_media", "set_alarm", "toggle_flashlight", "calendar_event", "dial_contact")) {
            val txt = s.text
            if (txt.isNullOrEmpty() || txt.length > ActionStep.MAX_TEXT_LENGTH) {
                throw IllegalArgumentException("Invalid text for $a")
            }
        }

        var normalized = s.copy(action = a)

        if (a == "press") {
            val chord = normalizeShortcut(s.text!!)
            if (!isValidChord(chord)) {
                throw IllegalArgumentException("Unsupported shortcut: $chord")
            }
            normalized = normalized.copy(text = chord)
        }

        if (a == "control_media") {
            val m = s.text!!.trim().lowercase()
            if (m !in MEDIA_ACTIONS) {
                throw IllegalArgumentException("Unsupported media action: $m")
            }
            normalized = normalized.copy(text = m)
        }

        if (a == "scroll") {
            val dy = s.dy ?: throw IllegalArgumentException("Invalid scroll amount")
            if (dy == 0 || kotlin.math.abs(dy) > ActionStep.MAX_SCROLL_DY) {
                throw IllegalArgumentException("Invalid scroll amount: $dy")
            }
        }

        if (a == "record") {
            val sec = s.seconds ?: throw IllegalArgumentException("Record 1–15 seconds")
            if (sec !in 1..15) {
                throw IllegalArgumentException("Record 1–15 seconds")
            }
        }

        if (a == "set_timer") {
            val sec = s.seconds ?: throw IllegalArgumentException("Timer must be 1–86400 seconds")
            if (sec !in 1..86400) {
                throw IllegalArgumentException("Timer must be 1–86400 seconds")
            }
        }

        if (a == "click_id") {
            val id = s.id ?: throw IllegalArgumentException("Invalid control id")
            if (id <= 0 || id > 512) {
                throw IllegalArgumentException("Invalid control id: $id")
            }
        }

        if (a in setOf("move", "label", "line", "box", "copy_region") || s.x != null || s.y != null) {
            val x = s.x
            val y = s.y
            if (x == null || y == null || x !in 0..1000 || y !in 0..1000) {
                throw IllegalArgumentException("Invalid position")
            }
        }

        if (a == "swipe") {
            val x1 = s.x
            val y1 = s.y
            val x2 = s.x2
            val y2 = s.y2
            if (x1 == null || y1 == null || x2 == null || y2 == null ||
                x1 !in 0..1000 || y1 !in 0..1000 || x2 !in 0..1000 || y2 !in 0..1000
            ) {
                throw IllegalArgumentException("Invalid swipe coordinates")
            }
        }

        if (a in setOf("box", "line", "copy_region")) {
            val x = s.x!!
            val y = s.y!!
            val w = s.w
            val h = s.h
            if (w == null || h == null || w <= 0 || h <= 0 || x + w > 1000 || y + h > 1000) {
                throw IllegalArgumentException("Invalid region")
            }
        }

        return normalized
    }

    private fun optFiniteInt(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key)
        if (raw !is Number) throw IllegalArgumentException("Expected numeric value for $key")
        val d = raw.toDouble()
        if (!d.isFinite()) throw IllegalArgumentException("Invalid numeric value for $key")
        return d.toInt()
    }

    fun parseStepsFromJson(argsObj: JSONObject): List<ActionStep> {
        val arr = argsObj.optJSONArray("steps")
            ?: throw IllegalArgumentException("Expected steps array")
        val list = ArrayList<ActionStep>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: throw IllegalArgumentException("Invalid step object")
            list.add(
                ActionStep(
                    action = obj.optStringSafe("action"),
                    x = optFiniteInt(obj, "x"),
                    y = optFiniteInt(obj, "y"),
                    w = optFiniteInt(obj, "w"),
                    h = optFiniteInt(obj, "h"),
                    x2 = optFiniteInt(obj, "x2"),
                    y2 = optFiniteInt(obj, "y2"),
                    text = obj.optStringOrNull("text"),
                    title = obj.optStringOrNull("title"),
                    dy = optFiniteInt(obj, "dy"),
                    id = optFiniteInt(obj, "id"),
                    submit = obj.optBoolean("submit", false),
                    seconds = optFiniteInt(obj, "seconds"),
                    effect = ActionEffect.fromWire(obj.optStringSafe("effect", "none"))
                )
            )
        }
        return validate(list)
    }

    /**
     * Unified tool JSON Schema used across OpenAI Chat Completions, OpenAI Responses,
     * OpenRouter, Vercel, DeepSeek, TrustedRouter, Custom Servers, and Gemini Live.
     */
    fun desktopToolSchema(): JSONObject {
        val coord = JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 1000)
        val stepProps = JSONObject()
            .put("action", JSONObject().put("type", "string").put("enum", JSONArray(ActionStep.SUPPORTED_ACTIONS.toList())))
            .put("x", coord)
            .put("y", coord)
            .put("w", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 1000))
            .put("h", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 1000))
            .put("x2", coord)
            .put("y2", coord)
            .put("id", JSONObject().put("type", "integer").put("description", "Control #id when using click_id or type"))
            .put("text", JSONObject().put("type", "string").put("description", "App name, URL, search query, typed text, label text, media action, or shortcut chord"))
            .put("title", JSONObject().put("type", "string").put("description", "Title for rag_save"))
            .put("dy", JSONObject().put("type", "integer").put("description", "Scroll amount (-3000..3000). Positive scrolls down."))
            .put("submit", JSONObject().put("type", "boolean").put("description", "Press IME Enter/Search after type"))
            .put("seconds", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 86400).put("description", "1–15 for record, 1–86400 for set_timer"))
            .put(
                "effect",
                JSONObject()
                    .put("type", "string")
                    .put("enum", JSONArray(ActionEffect.entries.map { it.wire }))
                    .put(
                        "description",
                        "What this step causes. pay: buys/books/orders. delete: removes data. send: sends/posts/shares. move: moves/renames. run: executes command. agree: accepts terms/installs/grants access. Otherwise none."
                    )
            )

        val stepSchema = JSONObject()
            .put("type", "object")
            .put("required", JSONArray().put("action").put("effect"))
            .put("properties", stepProps)

        val stepsArray = JSONObject()
            .put("type", "array")
            .put("minItems", 1)
            .put("maxItems", ActionStep.MAX_STEPS)
            .put("items", stepSchema)

        return JSONObject()
            .put("type", "object")
            .put("required", JSONArray().put("steps"))
            .put("properties", JSONObject().put("steps", stepsArray))
    }

    const val TOOL_NAME = "desktop"
    const val TOOL_DESCRIPTION =
        "Perform 1–8 ordered Android device actions per call, including waits, taps, typing, scrolling, app launching, media control, visual markers, and local RAG search/save. All coordinates use 0..1000 (origin top-left). Inspect the new screen before the next batch."
}
