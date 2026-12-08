// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import dev.vibeboard.auto.AutoSetup
import dev.vibeboard.engine.KeyPriors
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Setup wizard, Back: a person who answered the key targets step and "Let the keyboard choose" and then left the wizard with Back is not asked again when they open it
 * (the answers sat in memory only, and choosing Balanced or Yes writes nothing to a setting). The answer is kept in one new flag per step, removed when the wizard reaches its last step.
 */
@RunWith(RobolectricTestRunner::class)
class WizardBackTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private fun prefs() = ctx.getSharedPreferences("wizard-back-test-" + System.nanoTime(), Context.MODE_PRIVATE)

    @Test fun keysStepStaysAnsweredAfterContinueUntilTheRunIsOver() {
        val p = prefs()
        assertFalse(KeysSetup.done(p, keyboardSelected = false), "a fresh run asks")
        KeysSetup.apply(p, KeysSetup.BALANCED)   // writes nothing: the flag is what remembers the answer
        assertEquals(emptySet<String>(), p.all.keys)
        KeysSetup.markDone(p)
        assertTrue(KeysSetup.done(p, keyboardSelected = false), "after Back and a new start the step is not shown again")
        KeysSetup.clearDone(p)
        assertFalse(KeysSetup.done(p, keyboardSelected = false), "the next run asks again")
    }

    @Test fun keysStepIsSkippedWhenTheKeyboardIsSelectedOrAnotherModeIsStored() {
        val p = prefs()
        assertTrue(KeysSetup.done(p, keyboardSelected = true))
        p.edit().putString(KeyPriors.MODE_PREF, "off").commit()
        assertTrue(KeysSetup.done(p, keyboardSelected = false), "Off and Protected are not asked")
    }

    @Test fun autoStepStaysAnsweredAfterContinueUntilTheRunIsOver() {
        val p = prefs()
        assertFalse(AutoSetup.done(p, keyboardSelected = false))
        AutoSetup.markDone(p)
        assertTrue(AutoSetup.done(p, keyboardSelected = false))
        AutoSetup.clearDone(p)
        assertFalse(AutoSetup.done(p, keyboardSelected = false))
        assertTrue(AutoSetup.done(p, keyboardSelected = true))
    }

    @Test fun theFlagsAreNewKeysThatDoNotTouchAnyExistingOne() {
        assertEquals("vb_wizard_keys_done", KeysSetup.PREF_DONE)
        assertEquals("vb_wizard_auto_done", AutoSetup.PREF_DONE)
        assertEquals("vb_key_targets", KeyPriors.MODE_PREF)
    }
}
