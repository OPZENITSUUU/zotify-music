package com.music.bitchord

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.zotifymusic.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Launches the real app Activity and verifies that its Compose UI is exposed in
 * the visible accessibility tree while the Activity remains resumed.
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
            // Avoid ActivityScenario.onActivity: posting a synchronous callback to
            // this app's very large cold-start Compose composition blocked for
            // 44 minutes in the API 35 emulator run. Querying the system's visible
            // accessibility tree keeps this smoke check bounded and independent
            // of the application's main-thread work queue.
            val renderDeadline = SystemClock.elapsedRealtime() + RENDER_TIMEOUT_MS
            var rendered = false
            while (!rendered && SystemClock.elapsedRealtime() < renderDeadline) {
                assertEquals(
                    "MainActivity must remain RESUMED while Compose renders",
                    Lifecycle.State.RESUMED,
                    scenario.state,
                )
                val root = instrumentation.uiAutomation.rootInActiveWindow
                rendered = root?.let {
                    it.packageName?.toString() == appContext.packageName &&
                        it.isVisibleToUser && hasVisibleComposeSemantics(it)
                } == true
                if (!rendered) SystemClock.sleep(POLL_INTERVAL_MS)
            }
            assertTrue(
                "MainActivity did not expose visible Compose semantics within ${RENDER_TIMEOUT_MS}ms",
                rendered,
            )

            val stabilityDeadline = SystemClock.elapsedRealtime() + STABILITY_WINDOW_MS
            while (SystemClock.elapsedRealtime() < stabilityDeadline) {
                assertEquals(
                    "MainActivity must remain RESUMED during the startup stability window",
                    Lifecycle.State.RESUMED,
                    scenario.state,
                )
                val root = instrumentation.uiAutomation.rootInActiveWindow
                assertTrue(
                    "The visible Compose UI disappeared during the startup stability window",
                    root?.let {
                        it.packageName?.toString() == appContext.packageName &&
                            it.isVisibleToUser && hasVisibleComposeSemantics(it)
                    } == true,
                )
                SystemClock.sleep(POLL_INTERVAL_MS)
            }
        } finally {
            scenario.close()
        }
    }

    private fun hasVisibleComposeSemantics(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false
        if (!node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank()) return true
        return (0 until node.childCount).any { index ->
            node.getChild(index)?.let(::hasVisibleComposeSemantics) == true
        }
    }

    private companion object {
        const val RENDER_TIMEOUT_MS = 20_000L
        const val STABILITY_WINDOW_MS = 5_000L
        const val POLL_INTERVAL_MS = 250L
    }
}
