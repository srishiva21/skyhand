package io.opensky.android

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Emulator & physical-device instrumentation smoke test executed in CI on Android API 34.
 */
@RunWith(AndroidJUnit4::class)
class SkyhandSmokeInstrumentedTest {
    @Test
    fun appContextUsesSkyhandPackageAndMainActivityLaunchesCleanly() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("io.skyhand.android", appContext.packageName)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals("io.skyhand.android", activity.packageName)
            }
        }
    }
}
