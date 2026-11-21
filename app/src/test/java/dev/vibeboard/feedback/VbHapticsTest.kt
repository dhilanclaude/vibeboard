// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.feedback

import android.content.Context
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
        assertFalse(VbHaptics.perform("classic", 30, HapticEvent.KEY_PRESS))
    }

    @Test fun vibeboardStyleHandlesEveryEventAndNeverThrows() {
        VbHaptics.init(context)
        assertTrue(context.getSystemService(Context.VIBRATOR_SERVICE) is Vibrator)
        for (e in HapticEvent.entries) {
            assertTrue(VbHaptics.perform("vibeboard", 30, e), e.name)
            assertTrue(VbHaptics.perform(null, 30, e), e.name)
        }
        assertTrue(VbHaptics.perform("vibeboard", 0, HapticEvent.KEY_PRESS))
        assertTrue(VbHaptics.preview(80))
    }

    @Test fun usableBeforeInit() {
        // e.g. when the vibrator service is missing: handled, nothing thrown
        VbHaptics.init(object : android.content.ContextWrapper(context) {
            override fun getSystemService(name: String): Any? = null
        })
        assertTrue(VbHaptics.perform("vibeboard", 30, HapticEvent.KEY_PRESS))
    }
}
