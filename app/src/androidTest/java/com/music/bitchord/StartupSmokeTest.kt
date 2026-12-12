package com.music.bitchord

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.zotifymusic.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Launches the real app Activity on a device and verifies that startup reaches
 * the resumed state and stays there through the initial Compose render window.
 */
@RunWith(AndroidJUnit4::class)
class StartupSmokeTest {

    @Test
    fun mainActivityLaunchesAndRemainsAliveAfterStartup() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val appContext = instrumentation.targetContext
        assertEquals(BuildConfig.APPLICATION_ID, appContext.packageName)

        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            instrumentation.waitForIdleSync()
            // Catch asynchronous initialization crashes that happen just after onCreate.
            Thread.sleep(5_000L)

            scenario.onActivity { activity ->
                assertFalse("MainActivity must not be finishing after startup", activity.isFinishing)
                assertFalse("MainActivity must not be destroyed after startup", activity.isDestroyed)
                assertTrue(
                    "MainActivity should reach RESUMED after launch",
                    activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
                )
                assertNotNull("MainActivity must have a window decor view", activity.window?.decorView)
            }
        } finally {
            scenario.close()
        }
    }
}
