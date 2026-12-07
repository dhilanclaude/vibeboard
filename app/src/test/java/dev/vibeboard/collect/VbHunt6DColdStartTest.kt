// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import java.util.concurrent.TimeUnit
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `health.cold_start` is "once per process" (HealthLog). The first field of a process starts before the delayed first load (4 s after the service was created) has run, and every field
 * start while the store is not READY asks for a load again; each load round folded the health counters again and counted another start.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class VbHunt6DColdStartTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    @Test fun aFieldThatStartsBeforeTheDelayedLoadDoesNotCountASecondColdStart() {
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())   // the store does not exist yet: this asks for a load now
        VbCollect.drainForTest()
        ShadowLooper.idleMainLooper(6, TimeUnit.SECONDS)                      // the load that init scheduled for 4 s later
        VbCollect.drainForTest()
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())   // and another field
        VbCollect.drainForTest()
        assertEquals(1L, VbCollect.data()!!.stats.counterTotal("health.cold_start"), "one process start, one cold_start")
    }
}
