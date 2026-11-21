// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.feedback

import android.content.Context
import android.content.ContextWrapper
import android.os.Vibrator
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.event.HapticEvent
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
class VbHapticsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun classicStyleIsLeftToHeliBoard() {
        VbHaptics.init(context)
        assertFalse(VbHaptics.perform("classic", "cherry_brown", 60, HapticEvent.KEY_PRESS))
        VbHaptics.performRelease("classic", "cherry_brown", 60) // nothing, no exception
    }

    @Test fun vibeboardStyleHandlesEveryEventAndNeverThrows() {
        VbHaptics.init(context)
        assertTrue(context.getSystemService(Context.VIBRATOR_SERVICE) is Vibrator)
        for (e in HapticEvent.entries) {
            assertTrue(VbHaptics.perform("vibeboard", "cherry_brown", 60, e), e.name)
            assertTrue(VbHaptics.perform(null, null, 60, e), e.name) // unset values: defaults
            assertTrue(VbHaptics.perform("vibeboard", "no_such_profile", 60, e), e.name)
        }
        for (p in HapticPlanner.profiles) for (s in listOf(0, 1, 30, 100, 1000, -3)) {
            assertTrue(VbHaptics.perform("vibeboard", p.id, s, HapticEvent.KEY_PRESS))
            VbHaptics.performRelease("vibeboard", p.id, s)
        }
        VbHaptics.preview("topre", 80)
    }

    @Test fun usableWithoutVibrator() {
        VbHaptics.init(object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? = null
        })
        assertTrue(VbHaptics.perform("vibeboard", "cherry_brown", 60, HapticEvent.KEY_PRESS))
        VbHaptics.performRelease("vibeboard", "cherry_brown", 60)
        VbHaptics.preview("cherry_brown", 60)
    }
}
