package com.example.piliplus.nativeapp

import android.os.Looper
import androidx.compose.ui.test.junit4.ComposeTestRule
import org.robolectric.Shadows.shadowOf

/**
 * Upper bound for Compose waits in Robolectric tests. Shared CI runners are much slower than a
 * workstation, and fixed 4–10 second waits timed out on different tests from run to run.
 * Waits return as soon as their condition holds, so a passing test is not slowed down.
 */
const val UI_WAIT = 30_000L

// Unlike a semantics query, polling a plain callback flag does not drain Robolectric's
// paused main looper. Run pending messages without advancing the clock or the deadline.
internal fun ComposeTestRule.waitForMainCallback(condition: () -> Boolean) {
    waitUntil(UI_WAIT) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }
}
