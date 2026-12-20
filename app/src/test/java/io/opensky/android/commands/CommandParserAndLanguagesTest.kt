package io.opensky.android.commands

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandParserAndLanguagesTest {
    @Test
    fun parsesNaturalPrefixesAndPreservesVerbatimType() {
        val scroll = CommandParser.parseLocal("Hey Skyhand, please scroll down.")
        assertEquals("scroll", scroll?.action)
        assertEquals(600, scroll?.dy)

        val legacyPrefix = CommandParser.parseLocal("Hey Opensky, go back")
        assertEquals("go_back", legacyPrefix?.action)

        val small = CommandParser.parseLocal("Can you scroll up a little bit?")
        assertEquals("scroll", small?.action)
        assertEquals(-200, small?.dy)

        // CMD-4: literal text after `type ` is untouched even if it looks like a command
        val typed = CommandParser.parseLocal("type scroll down and click 2")
        assertEquals("type", typed?.action)
        assertEquals("scroll down and click 2", typed?.text)

        // CMD-1: compound clauses fall through to AI
        assertNull(CommandParser.parseLocal("scroll down and then send it"))
        assertNull(CommandParser.parseLocal("open settings and turn off bluetooth"))
    }

    @Test
    fun parsesAndroidSystemMediaAndChordCommands() {
        assertEquals("go_back", CommandParser.parseLocal("go back")?.action)
        assertEquals("go_home", CommandParser.parseLocal("Hey Opensky, go home")?.action)
        assertEquals("open_recents", CommandParser.parseLocal("switch apps")?.action)
        assertEquals("open_notifications", CommandParser.parseLocal("show notifications")?.action)
        assertEquals("pause", CommandParser.parseLocal("pause music")?.text)
        assertEquals("play", CommandParser.parseLocal("resume music")?.text)
        assertEquals("volume_up", CommandParser.parseLocal("turn up the volume")?.text)
        assertEquals("youtube_search", CommandParser.parseLocal("youtube lo-fi beats")?.action)
        assertEquals("open_url", CommandParser.parseLocal("open url example.com")?.action)

        val chord = CommandParser.parseLocal("press command shift t")
        assertEquals("press", chord?.action)
        assertEquals("primary+shift+t", chord?.text)
    }

    @Test
    fun fifteenSecondFollowUpScrollMemoryWorksAndExpires() {
        var now = 1000L
        val local = LocalCommands(nowMs = { now })

        val first = local.match("scroll down")
        assertEquals(600, first?.dy)
        local.completed(first!!)

        now += 5_000L
        val follow = local.match("a little more")
        assertEquals("scroll", follow?.action)
        assertEquals(200, follow?.dy)

        local.completed(ActionStep("scroll", dy = -600))
        now += 16_000L
        assertNull(local.match("a little more"))
    }

    @Test
    fun multilingualQuickCommandsWorkAcrossScripts() {
        assertEquals(600, CommandParser.parseLocal("Desplázate hacia abajo")?.dy)
        assertEquals(600, CommandParser.parseLocal("مرر للأسفل")?.dy)
        assertEquals(600, CommandParser.parseLocal("Sogeza chini")?.dy)
        assertEquals(600, CommandParser.parseLocal("向下滚动")?.dy)
        assertEquals(-600, CommandParser.parseLocal("ऊपर स्क्रॉल करें")?.dy)
        assertEquals("calculator", CommandParser.parseLocal("Öffne den Taschenrechner")?.text)
        assertEquals("browser", CommandParser.parseLocal("ブラウザを開く")?.text)
        assertEquals("chrome", CommandParser.parseLocal("打开 Chrome")?.text)

        // Language filter blocks unrelated languages when pinned to English
        assertNull(LanguagePhrases.quickCommand("向下滚动", language = "en"))
        assertNotNull(LanguagePhrases.quickCommand("向下滚动", language = "zh-Hans"))
    }

    @Test
    fun actionValidatorEnforcesAtomicBatchRules() {
        val valid = ActionValidator.validate(
            listOf(
                ActionStep("open", text = "youtube"),
                ActionStep("wait"),
                ActionStep("click", x = 500, y = 300, effect = ActionEffect.NONE)
            )
        )
        assertEquals(3, valid.size)

        // > 8 steps rejected
        val tooMany = List(9) { ActionStep("wait") }
        assertThrowsIllegal { ActionValidator.validate(tooMany) }

        // Out-of-bounds coordinates rejected
        assertThrowsIllegal { ActionValidator.validate(listOf(ActionStep("click", x = 1001, y = 200))) }

        // Invalid scroll amount rejected
        assertThrowsIllegal { ActionValidator.validate(listOf(ActionStep("scroll", dy = 4000))) }

        // Unsupported action rejected
        assertThrowsIllegal { ActionValidator.validate(listOf(ActionStep("shell_exec", text = "rm -rf /"))) }
    }

    @Test
    fun conversationMemoryMatchesOnlyPureFollowUps() {
        val history = listOf(
            ConversationMemory.Message("user", "What is the capital of France?"),
            ConversationMemory.Message("assistant", "Paris.")
        )
        val pure = ConversationMemory.buildDialogueMessages("Can you repeat your last answer?", history)
        assertNotNull(pure)
        assertEquals("system", pure!!.first().role)

        // Visual or action follow-up must return null so it takes the normal screen path
        assertNull(ConversationMemory.buildDialogueMessages("What button did you just click on screen?", history))
        assertNull(ConversationMemory.buildDialogueMessages("Repeat that and open Chrome", history))
    }

    @Test
    fun fastCompleteDetectsWholeBuiltInCommandsOnly() {
        val local = LocalCommands()
        assertTrue(CommandParser.isCompleteFastCommand("scroll down", local))
        assertTrue(CommandParser.isCompleteFastCommand("go back", local))
        assertTrue(CommandParser.isCompleteFastCommand("show numbers", local))
        assertFalse(CommandParser.isCompleteFastCommand("click", local))
        assertFalse(CommandParser.isCompleteFastCommand("type hello", local))
        assertFalse(CommandParser.isCompleteFastCommand("tell Sam we are over budget", local))
    }

    private fun assertThrowsIllegal(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected IllegalArgumentException", threw)
    }
}
