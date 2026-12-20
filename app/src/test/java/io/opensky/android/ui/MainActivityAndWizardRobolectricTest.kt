package io.opensky.android.ui

import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.test.core.app.ApplicationProvider
import io.opensky.android.MainActivity
import io.opensky.android.R
import io.opensky.android.SkyhandApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * JVM Robolectric UI, Accessibility (48dp touch targets & contentDescriptions),
 * and 5-language localization verification test suite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SkyhandApp::class)
class MainActivityAndWizardRobolectricTest {

    private fun findAllViews(root: View): List<View> {
        val out = mutableListOf<View>()
        fun walk(v: View) {
            out += v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(root)
        return out
    }

    private fun findButtonContaining(root: View, textPart: String): Button? =
        findAllViews(root).filterIsInstance<Button>()
            .firstOrNull { it.text?.toString()?.contains(textPart, ignoreCase = true) == true }

    private fun findExactText(root: View, exact: String): TextView? =
        findAllViews(root).filterIsInstance<TextView>()
            .firstOrNull { it.text?.toString() == exact }

    @Test
    fun setupWizardNavigatesAndBlocksAmbiguousSkKeyUntilProviderChosen() {
        val app = ApplicationProvider.getApplicationContext<SkyhandApp>()
        app.container.engine.configStore.updateSettings { it.copy(setupDone = false, setupStep = 0) }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val root = activity.findViewById<View>(android.R.id.content)

        // Step 0 -> Step 1 -> Step 2 (AI Choice)
        val getStarted = findButtonContaining(root, "Get started")
        assertNotNull("Welcome screen should show Get started", getStarted)
        getStarted!!.performClick()

        val skipMic = findButtonContaining(root, "typing instead")
        assertNotNull("Mic step should allow skipping to typing", skipMic)
        skipMic!!.performClick()

        // Step 2: 3-card AI mode selector — NO input panel expanded until chosen
        val visibleInputsBeforeChoice = findAllViews(root).filterIsInstance<EditText>()
            .filter { it.visibility == View.VISIBLE && (it.parent as? View)?.visibility == View.VISIBLE }
        assertEquals("AI step must keep panels collapsed until a card is tapped", 0, visibleInputsBeforeChoice.size)

        val cloudCard = findButtonContaining(root, "API key")
        assertNotNull("AI step must show cloud API key option", cloudCard)
        cloudCard!!.performClick()

        val passwordInput = findAllViews(root).filterIsInstance<EditText>()
            .first { it.visibility == View.VISIBLE && it.hint?.toString()?.contains("API key", ignoreCase = true) == true }
        passwordInput.setText("AIzaSyFakeTestGoogleKey123456")
        val flashBtn = findButtonContaining(root, "Flash")
        val liveBtn = findButtonContaining(root, "Live Audio")
        assertNotNull("Google key must offer Flash (Recommended)", flashBtn)
        assertNotNull("Google key must offer Live Audio", liveBtn)
        assertEquals(View.VISIBLE, (flashBtn!!.parent as View).visibility)

        passwordInput.setText("sk-1234567890ambiguouskey")

        // Ambiguous chooser buttons (OpenAI & DeepSeek) must now be visible!
        val openAiChoice = findButtonContaining(root, "OpenAI")
        val deepSeekChoice = findButtonContaining(root, "DeepSeek")
        assertNotNull("Ambiguous sk- key must reveal OpenAI choice", openAiChoice)
        assertNotNull("Ambiguous sk- key must reveal DeepSeek choice", deepSeekChoice)
        assertEquals(View.VISIBLE, (openAiChoice!!.parent as View).visibility)

        controller.destroy()
    }

    @Test
    fun mainTabsRenderSwitchesDropdownStarterCardsAndMeet48DpAccessibilityTargets() {
        val app = ApplicationProvider.getApplicationContext<SkyhandApp>()
        app.container.engine.configStore.updateSettings { it.copy(setupDone = true, setupStep = 5) }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val root = activity.findViewById<View>(android.R.id.content)
        val min48Px = (48 * activity.resources.displayMetrics.density).toInt()

        // Tab 0 (Home): Starter cards present
        assertNotNull("Home must render Scroll down starter card", findButtonContaining(root, "Scroll down"))

        // Tab 1 (Your AI): Provider Spinner dropdown present
        findExactText(root, activity.getString(R.string.tab_ai))!!.performClick()
        val spinner = findAllViews(root).filterIsInstance<Spinner>().firstOrNull()
        assertNotNull("Your AI tab must render a clean Spinner dropdown", spinner)
        assertTrue("Spinner must have contentDescription", !spinner!!.contentDescription.isNullOrBlank())

        // Tab 2 (Safety): Native SwitchCompat toggles + Advanced drawer
        findExactText(root, activity.getString(R.string.tab_safety))!!.performClick()
        val switches = findAllViews(root).filterIsInstance<SwitchCompat>()
        assertEquals("Safety tab must render 4 native SwitchCompat toggles", 4, switches.size)
        for (sw in switches) {
            assertTrue("Switch [${sw.text}] must meet 48dp minimumHeight", sw.minimumHeight >= min48Px)
        }

        val advToggle = findButtonContaining(root, "Advanced")
        assertNotNull("Safety tab must include collapsible Advanced section", advToggle)
        advToggle!!.performClick()
        assertNotNull("Expanded Advanced section must expose Open-source licenses", findButtonContaining(root, "licenses"))

        // Tab 3 (Memory): Shortcuts + Memory sections
        findExactText(root, activity.getString(R.string.tab_memory))!!.performClick()
        assertNotNull("Memory tab must show Shortcuts", findExactText(root, activity.getString(R.string.mem_shortcuts_title)))

        // Verify every visible Button across current screen meets >= 48dp touch height
        for (btn in findAllViews(root).filterIsInstance<Button>().filter { it.visibility == View.VISIBLE }) {
            assertTrue("Button [${btn.text}] height ${btn.minimumHeight} < $min48Px", btn.minimumHeight >= min48Px)
        }

        controller.destroy()
    }

    @Test
    fun allFiveUiLanguagesResolveLocalizedStringResources() {
        val baseContext = ApplicationProvider.getApplicationContext<SkyhandApp>()
        val expectedSafetyLabels = mapOf(
            Locale.ENGLISH to "Safety",
            Locale("hi") to "सुरक्षा",
            Locale("es") to "Seguridad",
            Locale("pt", "BR") to "Segurança",
            Locale("in") to "Keamanan"
        )
        for ((locale, expected) in expectedSafetyLabels) {
            val cfg = Configuration(baseContext.resources.configuration).apply { setLocale(locale) }
            val localizedCtx = baseContext.createConfigurationContext(cfg)
            assertEquals("Locale $locale mismatch", expected, localizedCtx.getString(R.string.tab_safety))
        }
    }
}
