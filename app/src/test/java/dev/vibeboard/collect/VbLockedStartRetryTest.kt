// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.text.InputType
import android.view.inputmethod.EditorInfo
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The keyboard process can start while the device is locked without an unlock broadcast following (after the first unlock the broadcast ends the process, but the
 * new process may still see the keyguard locked; an update at night restarts the process behind a locked screen). A store that found the device locked at start
 * must be read again at the next field start, like the collection store and the personal store are; the learner was read once and never again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class VbLockedStartRetryTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    @AfterTest fun tearDown() { VbLearner.drainForTest(); VbLearner.resetForTest(); VbLearner.inlineForTest = false; VbLearner.lockedForTest = null }

    @Test fun learnerStartedWhileLockedIsReadAtTheNextFieldStart() {
        VbLearner.drainForTest()   // the load the service's own start queued
        VbLearner.resetForTest(); VbLearner.inlineForTest = true; VbLearner.lockedForTest = true
        VbLearner.init(latinIME)
        assertFalse(VbLearner.isLoaded(), "locked at start: nothing read")

        VbLearner.lockedForTest = false   // the screen is unlocked; no unlock broadcast comes (the user was unlocked already)
        val ei = EditorInfo().also { it.inputType = InputType.TYPE_CLASS_TEXT }
        VbCollect.startField(latinIME, ei, Settings.getValues())
        assertTrue(VbLearner.isLoaded(), "the next field start reads the learner's file")
    }
}
