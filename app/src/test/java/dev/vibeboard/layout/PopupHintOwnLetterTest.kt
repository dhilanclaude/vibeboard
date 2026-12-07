// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import androidx.core.content.edit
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
import kotlin.test.assertTrue

/** long-press menu edits on real keyboards. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class PopupHintOwnLetterTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    init {
        ShadowLog.setupLogging(); ShadowLog.stream = System.out
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, false) }
    }

    @AfterTest fun clean() {
        PopupEdits.publish(null)
        latinIME.prefs().edit { remove(PopupEdits.PREF); remove(Settings.PREF_VB_SELF_POPUP); remove(Settings.PREF_SHOW_NUMBER_ROW) }
    }

    private fun kb(): Keyboard = PopupTestKit.build(latinIME, "qwerty", KeyboardElement.ALPHABET)
    private fun plain(): Keyboard = PopupEdits.withPlain { kb() }
    private fun Keyboard.key(label: String): Key = sortedKeys.first { it.label.equals(label, ignoreCase = true) }
    private fun Key.specs(): List<String> = popupKeys?.map { it.mSpec }.orEmpty()
    private fun publish(edit: PopupEdits.Edit?) = PopupEdits.publish(PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, "qwerty", "e", edit)))

    /** "Add each key's own letter" is on and the person only chose a hint for the key e: the menu is not theirs, so the own letter must still be entry 1 */
    @Test fun aHintOnlyEditKeepsTheOwnLetterEntry() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_VB_SELF_POPUP, true) }
        assertEquals("e", kb().key("e").specs().getOrNull(1), "with no edit the own letter is entry 1")
        val d = plain().key("e").specs()
        publish(PopupEdits.diff(d, d, PopupEdits.HINT_NONE))   // only the hint: "None"
        assertEquals("e", kb().key("e").specs().getOrNull(1), "a hint-only edit dropped the own letter of the key e: ${kb().key("e").specs()}")
    }
}
