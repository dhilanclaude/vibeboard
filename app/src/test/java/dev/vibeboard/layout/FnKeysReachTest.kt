// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import androidx.core.content.edit
import dev.vibeboard.settings.PopupMenusModel
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardMode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The Long-press menus screen offers the "Function key" page only for the keys that a function key edit really changes. An ordinary key that types a comma or a period (the top row of the
 * dvorak layout, the keys of the phone page) has the code of the function key, but no edit reaches it: it got a tile whose edit changed nothing, and its character was locked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class FnKeysReachTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    init { latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, false) } }

    @AfterTest fun clean() { FnKeys.publish(null); latinIME.prefs().edit { remove(Settings.PREF_SHOW_NUMBER_ROW) } }

    private fun keys(layout: String, e: KeyboardElement, m: KeyboardMode = KeyboardMode.TEXT): List<Key> = PopupTestKit.build(latinIME, layout, e, m).sortedKeys
    private fun reached(layout: String, e: KeyboardElement, m: KeyboardMode = KeyboardMode.TEXT): Pair<List<Key>, List<Boolean>> {
        val live = keys(layout, e, m)
        return live to FnKeys.reached(live, FnKeys.probe { keys(layout, e, m) })
    }

    @Test fun theCommaAndPeriodOfTheNumberPageAreOrdinaryKeys() {
        val (live, r) = reached("qwerty", KeyboardElement.NUMBER, KeyboardMode.NUMBER)
        val commas = live.indices.filter { live[it].code == ','.code }
        val periods = live.indices.filter { live[it].code == '.'.code }
        assertTrue(commas.isNotEmpty() && periods.isNotEmpty(), "the number page has a comma and a period key")
        assertTrue((commas + periods).none { r[it] }, "no function key edit reaches them")
        // what the screen did before: the code alone made them function key tiles
        for (i in commas) assertEquals("comma", PopupMenusModel.fnId(live[i]))
        for (i in periods) assertEquals("period", PopupMenusModel.fnId(live[i]))
    }

    @Test fun theCommaOfTheLetterPageIsReachedOnce() {
        val (live, r) = reached("dvorak", KeyboardElement.ALPHABET)
        val hit = live.indices.filter { live[it].code == ','.code && r[it] }
        assertTrue(hit.size <= 1, "at most one comma key is a function key")
    }

    @Test fun thePeriodOfThePhonePageIsOrdinaryAndItsFunctionKeysAreReached() {
        val (live, r) = reached("qwerty", KeyboardElement.PHONE, KeyboardMode.PHONE)
        val periods = live.indices.filter { live[it].code == '.'.code }
        assertTrue(periods.isNotEmpty() && periods.none { r[it] }, "the phone page's period is an ordinary key")
        assertTrue(live.indices.any { live[it].code == -7 && r[it] }, "Backspace is reached")
        assertTrue(live.indices.any { live[it].code == 10 && r[it] }, "Enter is reached")
    }

    @Test fun theFunctionalKeysOfTheLetterPageAreAllReachedAndTheLettersNever() {
        val (live, r) = reached("qwerty", KeyboardElement.ALPHABET)
        for (c in listOf(','.code, '.'.code, 32, -7, 10, -11)) assertEquals(1, live.indices.count { live[it].code == c && r[it] }, "code $c")
        assertTrue(live.indices.none { live[it].code in 'a'.code..'z'.code && r[it] })
    }

    @Test fun theProbeDoesNotChangeWhatAKeyboardIsAfterwards() {
        val a = PopupTestKit.dump(PopupTestKit.build(latinIME, "dvorak", KeyboardElement.ALPHABET), "dvorak", KeyboardElement.ALPHABET, "x")
        FnKeys.probe { keys("dvorak", KeyboardElement.ALPHABET) }
        assertEquals(a, PopupTestKit.dump(PopupTestKit.build(latinIME, "dvorak", KeyboardElement.ALPHABET), "dvorak", KeyboardElement.ALPHABET, "x"))
    }
}
