// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageButton
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** TalkBack reaches the locked state of the pause-resizing button through a custom "Lock" action; the taps are unchanged. */
@RunWith(RobolectricTestRunner::class)
class PauseLockActionTest {
    @After fun reset() { KeyPriors.setPauseState(KeyPriors.PauseState.OFF) }

    private fun actionId(b: ImageButton, label: String): Int {
        val info = AccessibilityNodeInfo()
        b.onInitializeAccessibilityNodeInfo(info)
        return assertNotNull(info.actionList.firstOrNull { it.label?.toString() == label }, "the node lists a \"$label\" action").id
    }

    @Test fun theLockActionLocksFromEveryState() {
        val b = ImageButton(RuntimeEnvironment.getApplication())
        PauseButton.addLockAction(b, "Lock")
        val id = actionId(b, "Lock")
        for (start in KeyPriors.PauseState.values()) {
            KeyPriors.setPauseState(start)
            assertEquals(true, b.performAccessibilityAction(id, null))
            assertEquals(KeyPriors.PauseState.LOCKED, KeyPriors.pauseState, "from $start")
        }
    }

    @Test fun sightedTapsAreUnchanged() {
        KeyPriors.setPauseState(KeyPriors.PauseState.OFF)
        KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.ONE_SHOT, KeyPriors.pauseState, "one tap is the next key only")
        KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED)
        KeyPriors.tapPauseButton()
        assertEquals(KeyPriors.PauseState.OFF, KeyPriors.pauseState, "a tap on the locked button lets the key targets move again")
    }
}
