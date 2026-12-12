package com.music.bitchord

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Verifies that the dev APK can cold-start and stay alive on an Android runtime. */
@RunWith(AndroidJUnit4::class)
class MainActivityStartupTest {
    @Test
    fun mainActivityLaunchesAndRemainsResumed() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            Thread.sleep(3_000)
            assertEquals(
                "MainActivity must remain resumed after startup",
                Lifecycle.State.RESUMED,
                scenario.state,
            )
        }
    }
}
