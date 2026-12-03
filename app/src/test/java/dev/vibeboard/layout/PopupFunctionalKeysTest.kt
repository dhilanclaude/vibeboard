// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import androidx.core.content.edit
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.common.Constants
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Comma, period and Enter in the long-press menus: a hint chosen for comma or period is drawn like on a letter (their layout turns the hint off: functional_keys.json gives
 * them labelFlags 1073741824, so before the fix only the "..." of "Show functional hints" showed), None and Default keep what they were, and the Enter key can carry a menu.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class PopupFunctionalKeysTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    init {
        ShadowLog.setupLogging(); ShadowLog.stream = System.out
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, false) }
    }

    @AfterTest fun clean() {
        PopupEdits.publish(null)
        latinIME.prefs().edit { remove(PopupEdits.PREF); remove(Settings.PREF_SHOW_NUMBER_ROW) }
    }

    private fun kb(): Keyboard = PopupTestKit.build(latinIME, "qwerty", KeyboardElement.ALPHABET)
    private fun plain(): Keyboard = PopupEdits.withPlain { PopupTestKit.build(latinIME, "qwerty", KeyboardElement.ALPHABET) }
    private fun Keyboard.key(label: String): Key = sortedKeys.first { it.label == label }
    private fun Keyboard.enter(): Key = sortedKeys.first { it.code == Constants.CODE_ENTER }
    private fun Key.specs(): List<String> = popupKeys?.map { it.mSpec }.orEmpty()
    private fun publish(key: String, edit: PopupEdits.Edit?) = PopupEdits.publish(PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, "qwerty", key, edit)))

    @Test fun commaAndPeriodHaveNoHintByDefault() {
        for (m in listOf(",", ".")) {
            val k = plain().key(m)
            assertNull(k.hintLabel, "$m"); assertNull(PopupTestKit.hintIcon(k), "$m")
        }
    }

    @Test fun aTextEntryChosenAsTheHintOfTheCommaOrPeriodIsDrawn() {
        for (m in listOf(",", ".")) {
            val d = plain().key(m).specs()
            val pick = d.firstOrNull { !it.startsWith("!") && it.length == 1 && it != m } ?: continue
            publish(m, PopupEdits.diff(d, d, pick))
            val k = kb().key(m)
            assertEquals(pick, k.hintLabel, "hint of $m")
            assertEquals(d, k.specs(), "the menu of $m is as it was")
        }
    }

    @Test fun anIconEntryChosenAsTheHintOfTheCommaIsDrawnAsAnIcon() {
        val d = plain().key(",").specs()
        val icon = d.firstOrNull { it.startsWith("!icon/") } ?: return // a menu with no icon entry in this configuration
        publish(",", PopupEdits.diff(d, d, icon))
        val k = kb().key(",")
        assertNull(k.hintLabel)
        assertEquals(helium314.keyboard.keyboard.internal.KeySpecParser.getIconName(icon), PopupTestKit.hintIcon(k))
    }

    @Test fun noneAndDefaultKeepTheCommaAsItWas() {
        val d = plain().key(",").specs()
        publish(",", PopupEdits.diff(d, d, PopupEdits.HINT_NONE))
        assertNull(kb().key(",").hintLabel)
        publish(",", PopupEdits.diff(d, d + PopupEdits.literal("€")))
        assertNull(kb().key(",").hintLabel, "Default: the layout's turned-off hint stays off, also with an entry added")
        assertEquals(d + "€", kb().key(",").specs())
    }

    @Test fun theEnterKeyCanCarryAMenu() {
        val p = plain().enter()
        val d = p.specs()
        val wanted = d + PopupEdits.literal("€")
        publish(PopupEdits.ENTER, PopupEdits.diff(d, wanted))
        val k = kb().enter()
        assertEquals(wanted, k.specs())
        assertNotNull(k.popupKeys)
        // the other keys are as they were
        fun others(b: Keyboard) = PopupTestKit.dump(b, "qwerty", KeyboardElement.ALPHABET, "x").filter { it.split("|")[4] != Constants.CODE_ENTER.toString() }
        assertEquals(others(plain()), others(kb()))
        PopupEdits.publish(null)
        assertEquals(d, kb().enter().specs())
    }

    @Test fun thePageSwitchesEnterAndSpaceBecomeMenuEntriesWithTheirCodes() {
        val d = plain().key("e").specs()
        val ids = listOf("symbols", "letters", "enter", "space")
        val add = ids.map { id -> SpecialKeys.all().first { it.id == id }.spec }
        publish("e", PopupEdits.diff(d, d + add))
        val entries = kb().key("e").popupKeys!!
        val codes = add.map { s -> entries.first { it.mSpec == s }.mCode }
        assertEquals(listOf(KeyCode.SYMBOL, KeyCode.ALPHA, Constants.CODE_ENTER, Constants.CODE_SPACE), codes)
        assertEquals(d + add, entries.map { it.mSpec })
    }

    @Test fun theKeyIdsOfTheEditsAreTheLabelOrEnter() {
        assertEquals(PopupEdits.ENTER, PopupEdits.functionalId(Constants.CODE_ENTER))
        assertNull(PopupEdits.functionalId('e'.code))
        assertTrue(dev.vibeboard.settings.PopupMenusModel.keyId(plain().enter()) == PopupEdits.ENTER)
        assertEquals(",", dev.vibeboard.settings.PopupMenusModel.keyId(plain().key(",")))
        assertEquals("e", dev.vibeboard.settings.PopupMenusModel.keyId(plain().key("e")))
        // the keys that switch the layout or lose their repeat are not keys of the picture
        val ids = plain().sortedKeys.mapNotNull { dev.vibeboard.settings.PopupMenusModel.keyId(it) }.toSet()
        assertTrue(PopupEdits.ENTER in ids && "," in ids && "." in ids)
        assertTrue(plain().sortedKeys.filter { it.code < 0 && it.code != Constants.CODE_ENTER }.none { dev.vibeboard.settings.PopupMenusModel.keyId(it) != null })
    }
}
