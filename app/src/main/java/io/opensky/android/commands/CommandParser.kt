package io.opensky.android.commands

import io.opensky.android.controls.NumberCommand
import io.opensky.android.controls.NumberedControls
import io.opensky.android.system.PowerToolParsers

/**
 * Zero-latency (<1ms) local command parser replicating opensky-main's commands.js, shortcuts.js,
 * and complete.js, extended with instant Android navigation, media, and URL shortcuts.
 *
 * Rules:
 * - CMD-1: Whole sentence must match. Extra clauses fall through to the AI in one piece.
 * - CMD-2: Natural prefixes ("Hey Skyhand", "can you", "please") are optional.
 * - CMD-4: Everything after `type ` is preserved verbatim even if it looks like a command.
 * - CMD-5: "a little more" works for 15 seconds after a local scroll in the same direction.
 */
object CommandParser {
    private val PREFIX_OPENSKY = Regex("^(?:hey,?\\s+)?(?:sky\\s*hand|open\\s*sky),?\\s+", RegexOption.IGNORE_CASE)
    private val PREFIX_CAN_YOU = Regex("^(?:please,?\\s+)?(?:can|could)\\s+you\\s+", RegexOption.IGNORE_CASE)
    private val PREFIX_PLEASE = Regex("^please,?\\s+", RegexOption.IGNORE_CASE)
    private val TRAILING_PUNCT = Regex("[.!?]+$")
    private val TRAILING_PLEASE = Regex(",? please$")

    private val TYPE_REGEX = Regex("^type ([\\s\\S]+)$", RegexOption.IGNORE_CASE)
    private val LABEL_REGEX = Regex("^label ([\\s\\S]+)$", RegexOption.IGNORE_CASE)
    private val OPEN_REGEX = Regex("^open (?:up )?(?:(?:my|the) )?([a-z0-9 ._\\-&']+?)(?: (app|folder))?$")
    private val PRESS_REGEX = Regex("^press ([\\s\\S]+)$", RegexOption.IGNORE_CASE)
    private val RECORD_REGEX = Regex("^record (\\d+)(?: seconds?)?$")
    private val SCROLL_REGEX = Regex("^scroll (up|down)(?: (a (?:little(?: bit)?|bit)(?: more)?|more|again|\\d+))?$")
    private val TAB_NUM_REGEX = Regex("^(?:go to |switch to )?tab ([1-9])$")
    private val RELATIVE_TAB_REGEX = Regex("^(?:go|switch) to (?:the )?((?:next|previous|last) tab)$")
    private val ARROW_REGEX = Regex("^press (?:the )?(left|right|up|down) arrow(?: key)?$")
    private val YOUTUBE_REGEX = Regex("^(?:youtube search|search youtube(?: for)?|youtube) (.+)$", RegexOption.IGNORE_CASE)
    private val OPEN_URL_REGEX = Regex("^open url (\\S+)$", RegexOption.IGNORE_CASE)
    private val CH_CHROME_REGEX = Regex("^(?:打开|打開|开启|開啟) *(?:Google +)?Chrome[。！.!]?$", RegexOption.IGNORE_CASE)
    private val CH_ARROW_REGEX = Regex("^按下?向([左右上下])[键鍵][。！.!]?$")

    private val CH_ARROWS = mapOf("左" to "left", "右" to "right", "上" to "up", "下" to "down")

    private val SHORTCUT_KEYS = mapOf(
        "new tab" to "primary+t",
        "open a new tab" to "primary+t",
        "open new tab" to "primary+t",
        "next tab" to "ctrl+tab",
        "previous tab" to "ctrl+shift+tab",
        "last tab" to "primary+9",
        "reopen closed tab" to "primary+shift+t",
        "reopen the last tab" to "primary+shift+t",
        "address bar" to "primary+l",
        "select the address bar" to "primary+l",
        "focus the address bar" to "primary+l",
        "find on page" to "primary+f",
        "find on this page" to "primary+f",
        "zoom in" to "primary+=",
        "zoom out" to "primary+-",
        "reset zoom" to "primary+0",
        "actual size" to "primary+0",
        "page down" to "pagedown",
        "page up" to "pageup",
        "select all" to "primary+a",
        "copy selection" to "primary+c",
        "copy the selection" to "primary+c",
        "copy selected text" to "primary+c",
        "bold the selection" to "primary+b",
        "bold selected text" to "primary+b",
        "italicize the selection" to "primary+i",
        "italicize selected text" to "primary+i",
        "underline the selection" to "primary+u",
        "underline selected text" to "primary+u",
        "go forward" to "alt+right",
        "start of line" to "home",
        "end of line" to "end",
        "select to the start of the line" to "shift+home",
        "select to the end of the line" to "shift+end",
        "select previous word" to "ctrl+shift+left",
        "select next word" to "ctrl+shift+right"
    )

    val KNOWN_APP_ALIASES = mapOf(
        "web browser" to "browser",
        "default browser" to "browser",
        "google chrome" to "chrome",
        "system settings" to "settings",
        "system preferences" to "settings",
        "file explorer" to "files",
        "finder" to "files",
        "downloads" to "files",
        "yt" to "youtube",
        "wa" to "whatsapp",
        "ig" to "instagram",
        "calc" to "calculator"
    )

    // Words that indicate a compound request ("open settings and turn on wifi") so we don't swallow them
    private val CLAUSE_STOP_WORDS = setOf("and", "then", "to", "for", "with", "on", "in")

    fun withoutCommandPrefix(input: String): String {
        return input
            .replace(PREFIX_OPENSKY, "")
            .replace(PREFIX_CAN_YOU, "")
            .replace(PREFIX_PLEASE, "")
    }

    fun spoken(input: String): String {
        val cleaned = input.trim()
            .lowercase()
            .replace(TRAILING_PUNCT, "")
            .trim()
            .replace(Regex("\\s+"), " ")
        return withoutCommandPrefix(cleaned).replace(TRAILING_PLEASE, "")
    }

    fun parseLocal(
        input: String,
        language: String = "auto",
        knownAppMatcher: ((String) -> Boolean)? = null
    ): ActionStep? {
        // CMD-4: literal typing takes precedence before any normalization
        val typeMatch = TYPE_REGEX.matchEntire(input.trimStart())
        if (typeMatch != null && typeMatch.groupValues[1].trim().isNotEmpty()) {
            return ActionStep(action = "type", text = typeMatch.groupValues[1])
        }

        val labelMatch = LABEL_REGEX.matchEntire(input.trim())
        if (labelMatch != null && labelMatch.groupValues[1].isNotEmpty()) {
            return ActionStep(action = "label", text = labelMatch.groupValues[1], x = 500, y = 400)
        }

        if (LanguagePhrases.chineseCommands(language)) {
            val trimmed = input.trim()
            if (CH_CHROME_REGEX.matches(trimmed)) {
                return ActionStep(action = "open", text = "chrome")
            }
            val chArrow = CH_ARROW_REGEX.matchEntire(trimmed)
            if (chArrow != null) {
                return ActionStep(action = "press", text = CH_ARROWS[chArrow.groupValues[1]])
            }
        }

        val text = spoken(input)
        if (text.isEmpty()) return null

        // Instant Android hardware/system actions (zero latency)
        when (text) {
            "go back", "back" -> return ActionStep(action = "go_back")
            "go home", "home", "home screen" -> return ActionStep(action = "go_home")
            "open recents", "recent apps", "switch apps", "app switcher" -> return ActionStep(action = "open_recents")
            "open notifications", "show notifications", "notification shade", "pull down notifications" ->
                return ActionStep(action = "open_notifications")
            "scroll to the top", "scroll to top", "top of page" -> return ActionStep(action = "scroll", dy = -2400)
            "scroll to the bottom", "scroll to bottom", "bottom of page" -> return ActionStep(action = "scroll", dy = 2400)
            "play", "resume", "resume music", "play music" -> return ActionStep(action = "control_media", text = "play")
            "pause", "pause music", "pause media" -> return ActionStep(action = "control_media", text = "pause")
            "play pause", "toggle playback" -> return ActionStep(action = "control_media", text = "play_pause")
            "next", "next song", "next track", "skip track", "skip song" -> return ActionStep(action = "control_media", text = "next")
            "previous", "previous song", "previous track", "last song" -> return ActionStep(action = "control_media", text = "previous")
            "volume up", "louder", "turn up the volume", "turn volume up", "increase volume" ->
                return ActionStep(action = "control_media", text = "volume_up")
            "volume down", "quieter", "turn down the volume", "turn volume down", "decrease volume" ->
                return ActionStep(action = "control_media", text = "volume_down")
            "click", "tap" -> return ActionStep(action = "click")
            "double click", "double-click", "double tap" -> return ActionStep(action = "double_click")
            "long press", "right click", "right-click" -> return ActionStep(action = "long_press")
            "screenshot", "take a screenshot", "copy a screenshot" ->
                return ActionStep(action = "copy_region", x = 0, y = 0, w = 1000, h = 1000)
        }

        // Open URL (preserve original case for case-sensitive paths/video IDs) & YouTube 1-step local execution
        val rawNoPrefix = withoutCommandPrefix(input.trim()).replace(TRAILING_PUNCT, "").trim()
        OPEN_URL_REGEX.matchEntire(rawNoPrefix)?.let { m ->
            return ActionStep(action = "open_url", text = m.groupValues[1])
        }
        YOUTUBE_REGEX.matchEntire(rawNoPrefix)?.let { m ->
            val query = m.groupValues[1].trim()
            if (query.isNotEmpty()) return ActionStep(action = "youtube_search", text = query)
        }

        // Phase 2 Native 1-step Android Power Tools
        PowerToolParsers.parseFlashlight(text)?.let { mode ->
            return ActionStep(action = "toggle_flashlight", text = mode)
        }
        PowerToolParsers.parseAlarm(text)?.let { alarm ->
            val hhmm = "%02d:%02d".format(alarm.hour, alarm.minute)
            return ActionStep(action = "set_alarm", text = hhmm, title = alarm.label.ifEmpty { null })
        }
        PowerToolParsers.parseTimer(text)?.let { timer ->
            return ActionStep(action = "set_timer", seconds = timer.seconds, title = timer.label.ifEmpty { null })
        }
        PowerToolParsers.parseCalendarEvent(withoutCommandPrefix(input.trim()).replace(TRAILING_PUNCT, ""))?.let { title ->
            return ActionStep(action = "calendar_event", text = title)
        }
        PowerToolParsers.parseDial(text)?.let { num ->
            return ActionStep(action = "dial_contact", text = num, effect = ActionEffect.SEND)
        }

        // Scroll commands
        SCROLL_REGEX.matchEntire(text)?.let { m ->
            val dir = m.groupValues[1]
            val amt = m.groupValues[2]
            val dy = when {
                amt.startsWith("a ") -> 200
                amt.isEmpty() || amt == "more" || amt == "again" -> 600
                else -> amt.toIntOrNull()?.coerceIn(1, ActionStep.MAX_SCROLL_DY) ?: return null
            }
            return ActionStep(action = "scroll", dy = if (dir == "up") -dy else dy)
        }

        // Open app
        OPEN_REGEX.matchEntire(text)?.let { m ->
            val rawName = m.groupValues[1].trim()
            val words = rawName.split(" ")
            if (words.size <= 3 && words.none { it in CLAUSE_STOP_WORDS }) {
                val canonical = KNOWN_APP_ALIASES[rawName] ?: rawName
                val allowedBuiltIn = canonical in setOf(
                    "calculator", "browser", "chrome", "settings", "files", "camera",
                    "calendar", "mail", "notes", "music", "spotify", "youtube",
                    "whatsapp", "maps", "clock", "contacts", "phone", "messages", "gmail"
                )
                if (allowedBuiltIn || knownAppMatcher?.invoke(canonical) == true) {
                    return ActionStep(action = "open", text = canonical)
                }
            }
        }

        // Keyboard / browser shortcuts
        SHORTCUT_KEYS[text]?.let { return ActionStep(action = "press", text = it) }
        RELATIVE_TAB_REGEX.matchEntire(text)?.let { m ->
            SHORTCUT_KEYS[m.groupValues[1]]?.let { return ActionStep(action = "press", text = it) }
        }
        TAB_NUM_REGEX.matchEntire(text)?.let { m ->
            return ActionStep(action = "press", text = "primary+${m.groupValues[1]}")
        }
        ARROW_REGEX.matchEntire(text)?.let { m ->
            return ActionStep(action = "press", text = m.groupValues[1])
        }

        // `press <chord>` supporting spoken modifiers without plus signs
        val spaced = input.trim().replace(Regex("\\s+"), " ")
        for (candidate in listOf(input.trim(), withoutCommandPrefix(spaced), text)) {
            val pm = PRESS_REGEX.matchEntire(candidate) ?: continue
            var chord = ActionValidator.normalizeShortcut(pm.groupValues[1])
            if (!chord.contains("+") && chord.contains(" ")) {
                val words = chord.split(" ").toMutableList()
                val mods = mutableListOf<String>()
                while (mods.size < 4 && words.size > 1) {
                    val mod = ActionValidator.normalizeShortcut(words[0])
                    if (mod !in setOf("primary", "ctrl", "alt", "shift", "meta")) break
                    mods.add(mod)
                    words.removeAt(0)
                }
                chord = (mods + ActionValidator.normalizeShortcut(words.joinToString(" "))).joinToString("+")
            }
            if (ActionValidator.isValidChord(chord)) {
                return ActionStep(action = "press", text = chord)
            }
        }

        RECORD_REGEX.matchEntire(text)?.let { m ->
            val sec = m.groupValues[1].toIntOrNull()
            if (sec != null && sec in 1..15) {
                return ActionStep(action = "record", seconds = sec)
            }
        }

        return LanguagePhrases.quickCommand(input, language)
    }

    fun isNavigation(step: ActionStep?): Boolean {
        if (step == null) return false
        return step.action in setOf("scroll", "open", "go_back", "go_home", "open_recents", "open_notifications", "control_media") ||
            (step.action == "press" && step.text != null &&
                Regex("^(?:primary\\+[0-9tfl=-]|ctrl\\+(?:shift\\+)?tab|pageup|pagedown|left|right|up|down)$")
                    .matches(step.text))
    }

    /**
     * Port of opensky-main/app/complete.js:
     * Decides if partial/early speech is a complete built-in command that can commit after ~260ms
     * instead of waiting the full 1.2s sentence pause.
     */
    private val AMBIGUOUS_SINGLE_FAST_WORDS = setOf("play", "pause", "next", "previous", "back", "home", "resume")

    fun isCompleteFastCommand(
        text: String,
        localCommands: LocalCommands,
        language: String = "auto",
        knownAppMatcher: ((String) -> Boolean)? = null
    ): Boolean {
        val norm = spoken(text)
        if (norm in AMBIGUOUS_SINGLE_FAST_WORDS) return false
        val numCmd = NumberedControls.parseCommand(text, active = false, language = language)
        if (numCmd is NumberCommand.Show || numCmd is NumberCommand.Hide) return true
        val step = localCommands.peek(text, language, knownAppMatcher) ?: return false
        if (step.action in setOf("scroll", "open", "copy_region", "go_back", "go_home", "open_recents", "open_notifications")) {
            return true
        }
        return step.action == "press" && (isNavigation(step) || !norm.startsWith("press"))
    }
}

/**
 * Stateful 15-second scroll follow-up tracker (exact port of LocalCommands in commands.js).
 * "a little more" repeats the last local scroll direction within 15 seconds.
 */
class LocalCommands(private val nowMs: () -> Long = { System.currentTimeMillis() }) {
    private data class PreviousScroll(val atMs: Long, val direction: Int)

    @Volatile
    private var previous: PreviousScroll? = null

    fun reset() {
        previous = null
    }

    fun peek(
        input: String,
        language: String = "auto",
        knownAppMatcher: ((String) -> Boolean)? = null
    ): ActionStep? {
        val prev = previous
        if (prev != null && nowMs() - prev.atMs < 15_000L) {
            val s = CommandParser.spoken(input)
            val isEnFollowUp = s in setOf("a little more", "a bit more", "scroll a little more", "more")
            val isZhFollowUp = LanguagePhrases.chineseCommands(language) &&
                Regex("^(?:再滚动一点|再滾動一點|再捲動一點)[。！？.!?]?$").matches(input.trim())
            if (isEnFollowUp || isZhFollowUp) {
                return ActionStep(action = "scroll", dy = prev.direction * 200)
            }
        }
        return CommandParser.parseLocal(input, language, knownAppMatcher)
    }

    fun match(
        input: String,
        language: String = "auto",
        knownAppMatcher: ((String) -> Boolean)? = null
    ): ActionStep? {
        val step = peek(input, language, knownAppMatcher)
        reset()
        return step
    }

    fun completed(step: ActionStep) {
        val dy = step.dy
        if (step.action == "scroll" && dy != null && dy != 0) {
            previous = PreviousScroll(nowMs(), if (dy > 0) 1 else -1)
        }
    }
}
