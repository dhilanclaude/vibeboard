// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.latin.LatinIME
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse

import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Switching from a landscape app to a portrait one with the keyboard open can build the keyboard with the new window bounds but the old insets (948 of 1080 px: an empty strip at the right,
 * shapes and labels for that width). A keyboard whose width differs from the width computed now is loaded again; one of the right width is left alone. Synthetic numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyboardWidthStaleTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()

    init { ks.onCreateInputView(latinIME, true); ks.reloadMainKeyboard() }

    @AfterTest fun after() { ks.widthNow = { helium314.keyboard.latin.utils.ResourceUtils.getKeyboardWidth(latinIME, helium314.keyboard.latin.settings.Settings.getValues()) }; ks.reloadMainKeyboard() }

    @Test fun aKeyboardBuiltNarrowerThanTheWindowIsLoadedAgainAndOneOfTheRightWidthIsKept() {
        val kb = ks.keyboard!!
        ks.widthNow = { kb.mOccupiedWidth }
        assertFalse(ks.reloadIfWidthStale(), "the right width: nothing happens")
        assertSame(kb, ks.keyboard)
        ks.widthNow = { kb.mOccupiedWidth + 132 }     // the window is 132 px wider than the keyboard that was built with stale insets
        assertTrue(ks.reloadIfWidthStale(), "a stale width: loaded again")
        assertTrue(org.robolectric.shadows.ShadowLog.getLogs().any { it.tag == "VbKeyboardWidth" }, "logged")
        ks.widthNow = { kb.mOccupiedWidth + 1 }
        val k2 = ks.keyboard
        assertFalse(ks.reloadIfWidthStale(), "one pixel of rounding is not stale")
        assertSame(k2, ks.keyboard); assertTrue(org.robolectric.shadows.ShadowLog.getLogs().count { it.tag == "VbKeyboardWidth" } == 1, "once")
    }
}
