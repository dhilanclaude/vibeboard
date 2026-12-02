// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import androidx.core.content.edit
import dev.vibeboard.settings.PopupMenusModel
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Hint shown on the key" on real keyboards: None, an entry of the menu, the fall back to Default, reset, and that the menu itself is untouched by a hint choice. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class PopupHintKeyboardTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    init {
        ShadowLog.setupLogging(); ShadowLog.stream = System.out
        // the number row is off, so that the key e has the hint 3 from the number source (with the row on its digit is on the row and the key has no hint)
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, false) }
    }

    @AfterTest fun clean() {
        PopupEdits.publish(null)
        latinIME.prefs().edit { remove(PopupEdits.PREF); remove(Settings.PREF_SHOW_HINTS); remove(Settings.PREF_SHOW_NUMBER_ROW) }
    }

    private fun kb(e: KeyboardElement = KeyboardElement.ALPHABET): Keyboard = PopupTestKit.build(latinIME, "qwerty", e)
    private fun plain(): Keyboard = PopupEdits.withPlain { PopupTestKit.build(latinIME, "qwerty", KeyboardElement.ALPHABET) }
    private fun Keyboard.key(label: String): Key = sortedKeys.first { it.label.equals(label, ignoreCase = true) }
    private fun Key.specs(): List<String> = popupKeys?.map { it.mSpec }.orEmpty()
    private fun publish(edit: PopupEdits.Edit?) = PopupEdits.publish(PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, "qwerty", "e", edit)))

    @Test fun noneShowsNoHintAndLeavesTheMenuAlone() {
        val p = plain().key("e")
        val d = p.specs()
        assertNotNull(p.hintLabel, "the default menu of e in this configuration has a hint")
        publish(PopupEdits.diff(d, d, PopupEdits.HINT_NONE))
        val k = kb().key("e")
        assertNull(k.hintLabel); assertNull(PopupTestKit.hintIcon(k))
        assertEquals(d, k.specs())
        assertEquals(PopupTestKit.flags(p), PopupTestKit.flags(k), "a hint choice alone leaves the arrangement of the menu as it was")
        assertEquals(PopupTestKit.dump(plain(), "qwerty", KeyboardElement.ALPHABET, "x").filter { !it.contains("|e|") },
            PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x").filter { !it.contains("|e|") })
    }

    @Test fun aNonFirstEntryCanBeTheHint() {
        val d = plain().key("e").specs()
        val pick = d.last { it != "3" && it.length == 1 && it[0].code < 0x250 } // a Latin letter, so that the shifted label is its capital
        assertTrue(d.indexOf(pick) > 0)
        publish(PopupEdits.diff(d, d, pick))
        assertEquals(pick, kb().key("e").hintLabel)
        assertEquals(d, kb().key("e").specs())
        assertTrue(kb(KeyboardElement.ALPHABET_MANUAL_SHIFTED).key("e").hintLabel.equals(pick, ignoreCase = true), "also on the shifted keyboard")
    }

    @Test fun anEntryTheMenuGotFromTheEditCanBeTheHint() {
        val d = plain().key("e").specs()
        publish(PopupEdits.diff(d, d + PopupEdits.literal("€"), "€"))
        val k = kb().key("e")
        assertEquals(d + "€", k.specs())
        assertEquals("€", k.hintLabel)
    }

    @Test fun aHintWhoseEntryLeavesTheMenuFallsBackToDefault() {
        val p = plain().key("e")
        val d = p.specs()
        val gone = d.first { it != p.hintLabel && it.length == 1 }
        publish(PopupEdits.Edit(d - gone, emptySet(), setOf(gone), gone)) // chosen, then removed from the menu
        val k = kb().key("e")
        assertEquals(d - gone, k.specs())
        assertEquals(p.hintLabel, k.hintLabel, "back to what Select hint source gives")
    }

    @Test fun resetBringsTheDefaultHintBack() {
        val before = PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x")
        val d = plain().key("e").specs()
        publish(PopupEdits.diff(d, d, PopupEdits.HINT_NONE))
        assertTrue(before != PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x"))
        PopupEdits.publish(null)
        assertEquals(before, PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x"))
    }

    @Test fun aChoiceOverridesWhatTheHintSourcesGiveForAnEditedMenu() {
        val p = plain().key("e")
        val d = p.specs()
        // Default: the hint sources decide as before (the entries the person added count as the layout's own: here the layout source comes first in the hint order)
        publish(PopupEdits.diff(d, d + PopupEdits.literal("€")))
        assertNotNull(kb().key("e").hintLabel)
        // a choice wins over them
        publish(PopupEdits.diff(d, d + PopupEdits.literal("€"), "3"))
        assertEquals("3", kb().key("e").hintLabel)
        publish(PopupEdits.diff(d, d + PopupEdits.literal("€"), PopupEdits.HINT_NONE))
        assertNull(kb().key("e").hintLabel)
        assertEquals(d + "€", kb().key("e").specs())
    }

    @Test fun theScreenKnowsWhetherHintsAreOn() {
        assertTrue(PopupMenusModel.hintsOn())
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_HINTS, false) }
        assertFalse(PopupMenusModel.hintsOn())
    }
}
