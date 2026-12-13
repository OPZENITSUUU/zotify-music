package com.music.bitchord

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.music.zotifymusic.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Launches MainActivity using the emulator shell and checks foreground,
 * process stability and rendered frames without synchronously touching the app
 * process's main thread from the instrumentation runner.
 */
@RunWith(AndroidJUnit4::class)
class StartupSmokeTest {

    @Test
    fun mainActivityLaunchesAndRemainsAliveAfterStartup() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val packageName = instrumentation.targetContext.packageName
        assertEquals(BuildConfig.APPLICATION_ID, packageName)
        val activityName = "$packageName/com.music.bitchord.MainActivity"

        // Instrumentation shares the target app process on this runner. The
        // host-side verifier performs the true cold force-stop/relaunch after
        // connected tests complete; stopping it here would kill this test.
        shell(instrumentation, "dumpsys gfxinfo $packageName reset")
        val launchOutput = shell(instrumentation, "am start -n $activityName")
        assertTrue("MainActivity launch was not accepted by ActivityManager: $launchOutput", launchOutput.contains(activityName))

        val launchDeadline = SystemClock.elapsedRealtime() + LAUNCH_TIMEOUT_MS
        var initialPid: String? = null
        var initiallyResumed = false
        while (SystemClock.elapsedRealtime() < launchDeadline && (!initiallyResumed || initialPid == null)) {
            val pid = shell(instrumentation, "pidof $packageName").trim().takeIf { it.isNotEmpty() }
            val activities = shell(instrumentation, "dumpsys activity activities")
            if (pid != null && isMainActivityResumed(activities, activityName)) {
                initialPid = pid
                initiallyResumed = true
                break
            }
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
        assertTrue("MainActivity did not reach the resumed state within ${LAUNCH_TIMEOUT_MS}ms", initiallyResumed)
        assertTrue("MainActivity process did not start", initialPid != null)

        // Catch asynchronous startup crashes and verify the same process and
        // Activity remain in front for the complete stability interval.
        SystemClock.sleep(STABILITY_WINDOW_MS)
        val finalPid = shell(instrumentation, "pidof $packageName").trim()
        assertEquals("App process changed or exited during startup", initialPid, finalPid)
        val finalActivities = shell(instrumentation, "dumpsys activity activities")
        assertTrue(
            "MainActivity left the resumed state during startup stability",
            isMainActivityResumed(finalActivities, activityName),
        )

        val gfxInfo = shell(instrumentation, "dumpsys gfxinfo $packageName")
        val renderedFrames = TOTAL_FRAMES_REGEX.find(gfxInfo)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("Compose UI did not render any frames during startup", renderedFrames > 0)
    }

    private fun shell(instrumentation: android.app.Instrumentation, command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("timeout 5 $command"),
        ).bufferedReader().use { it.readText() }

    private fun isMainActivityResumed(activityDump: String, componentName: String): Boolean =
        activityDump.lineSequence().any { line ->
            line.contains(componentName) &&
                (line.contains("topResumedActivity=") || line.contains("ResumedActivity:"))
        }

    private companion object {
        const val LAUNCH_TIMEOUT_MS = 30_000L
        const val STABILITY_WINDOW_MS = 5_000L
        const val POLL_INTERVAL_MS = 500L
        val TOTAL_FRAMES_REGEX = Regex("Total frames rendered:\\s*(\\d+)")
    }
}
