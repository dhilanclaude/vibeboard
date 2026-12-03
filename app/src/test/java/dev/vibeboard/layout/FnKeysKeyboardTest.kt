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
import kotlin.test.assertTrue

/** "Function keys" on real keyboards: label and action of Shift, Backspace, ?123, comma, period, space and Enter, the place and width kept, the invariants, other pages untouched. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class FnKeysKeyboardTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    init {
        ShadowLog.setupLogging(); ShadowLog.stream = System.out
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, false) }
    }

    @AfterTest fun clean() {
        FnKeys.publish(null)
        latinIME.prefs().edit { remove(FnKeys.PREF); remove(Settings.PREF_SHOW_NUMBER_ROW) }
    }

    private val clipboard = SpecialKeys.all().first { it.id == "clipboard" }.spec
    private val symbols = SpecialKeys.all().first { it.id == "symbols" }.spec

    private fun kb(e: KeyboardElement = KeyboardElement.ALPHABET): Keyboard = PopupTestKit.build(latinIME, "qwerty", e)
    private fun stock(e: KeyboardElement = KeyboardElement.ALPHABET): Keyboard = FnKeys.withoutEdits { kb(e) }
    private fun Keyboard.byCode(code: Int): Key = sortedKeys.first { it.code == code }
    private fun Keyboard.at(x: Int, y: Int): Key = sortedKeys.first { it.x == x && it.y == y }
    private fun Key.specs(): List<String> = popupKeys?.map { it.mSpec }.orEmpty()
    private fun publish(vararg e: Pair<String, FnKeys.Edit>) = FnKeys.publish(FnKeys.render(FnKeys.Store(mapOf(*e))))

    @Test fun withNothingStoredTheKeyboardIsTheLayoutFile() {
        val a = PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x")
        FnKeys.publish(null)
        assertEquals(a, PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x"))
        publish("shift" to FnKeys.Edit()) // an edit with nothing set is no edit (render drops it)
        assertEquals(a, PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x"))
    }

    @Test fun aTextOnShiftChangesWhatItShowsAndNothingElse() {
        val s = stock(); val sh = s.byCode(KeyCode.SHIFT)
        publish("shift" to FnKeys.Edit(text = "UP"))
        val k = kb().at(sh.x, sh.y)
        assertEquals(KeyCode.SHIFT, k.code, "still Shift")
        assertEquals("UP", k.label)
        assertEquals(sh.width, k.width); assertEquals(sh.height, k.height)
        assertEquals(sh.specs(), k.specs(), "the caps lock entry of Shift stays")
        assertEquals(sh.backgroundType, k.backgroundType, "the look of the slot")
        // every other key is as it was
        fun rest(b: Keyboard) = PopupTestKit.dump(b, "qwerty", KeyboardElement.ALPHABET, "x").filter { !it.startsWith("qwerty|ALPHABET|x|UP|") && !it.contains("|${KeyCode.SHIFT}|") }
        assertEquals(rest(s), rest(kb()))
    }

    @Test fun anIconOnBackspaceKeepsItsAction() {
        val s = stock(); val d = s.byCode(KeyCode.DELETE)
        publish("delete" to FnKeys.Edit(icon = "tab_key"))
        val k = kb().at(d.x, d.y)
        assertEquals(KeyCode.DELETE, k.code)
        assertEquals("tab_key", k.iconName)
    }

    @Test fun aTextOnCommaStillTypesTheCommaAndKeepsItsMenu() {
        val s = stock(); val c = s.byCode(','.code)
        publish("comma" to FnKeys.Edit(text = "；"))
        val k = kb().at(c.x, c.y)
        assertEquals(','.code, k.code, "the output is the comma")
        assertEquals("；", k.label)
        assertEquals(c.specs(), k.specs(), "the menu of the comma key stays")
    }

    @Test fun anActionOnAKeyKeepsItsPlaceAndWidth() {
        val s = stock(); val p = s.byCode('.'.code)
        publish("period" to FnKeys.Edit(action = clipboard))
        val k = kb().at(p.x, p.y)
        assertEquals(KeyCode.CLIPBOARD, k.code)
        assertEquals(p.width, k.width); assertEquals(p.height, k.height)
        assertNotNull(k.iconName ?: k.label)
        // the stock keyboard still has a period key? no: the slot is the clipboard key now, there is no other period key; the invariants do not need one
        assertTrue(kb().sortedKeys.none { it.code == '.'.code && it.y == p.y && it.x == p.x })
    }

    @Test fun backspaceAndShiftCanSwapPlaces() {
        val s = stock(); val sh = s.byCode(KeyCode.SHIFT); val d = s.byCode(KeyCode.DELETE)
        publish("shift" to FnKeys.Edit(action = "delete"), "delete" to FnKeys.Edit(action = "shift"))
        val k = kb()
        assertEquals(KeyCode.DELETE, k.at(sh.x, sh.y).code); assertEquals(KeyCode.SHIFT, k.at(d.x, d.y).code)
        assertEquals(sh.width, k.at(sh.x, sh.y).width); assertEquals(d.width, k.at(d.x, d.y).width)
    }

    @Test fun theSymbolsKeyCanBeTheSymbolsPageEntry() {
        val s = stock(); val a = s.byCode(KeyCode.SYMBOL_ALPHA)
        publish("symbol_alpha" to FnKeys.Edit(action = symbols))
        val k = kb().at(a.x, a.y)
        assertEquals(KeyCode.SYMBOL, k.code)
        assertEquals(a.width, k.width, "the symbols key's width setting stays with its slot")
    }

    @Test fun aTextOnTheSymbolsKeyOrEnterKeepsTheirWidthSettings() {
        val s = stock(); val a = s.byCode(KeyCode.SYMBOL_ALPHA); val e = s.byCode(Constants.CODE_ENTER)
        publish("symbol_alpha" to FnKeys.Edit(text = "SYM"), "action" to FnKeys.Edit(text = "GO"))
        val k = kb()
        assertEquals(KeyCode.SYMBOL_ALPHA, k.at(a.x, a.y).code); assertEquals("SYM", k.at(a.x, a.y).label); assertEquals(a.width, k.at(a.x, a.y).width)
        assertEquals(Constants.CODE_ENTER, k.at(e.x, e.y).code); assertEquals("GO", k.at(e.x, e.y).label); assertEquals(e.width, k.at(e.x, e.y).width)
    }

    @Test fun anEditThatWouldRemoveBackspaceIsIgnoredAsAWhole() {
        val a = PopupTestKit.dump(stock(), "qwerty", KeyboardElement.ALPHABET, "x")
        publish("delete" to FnKeys.Edit(action = clipboard), "shift" to FnKeys.Edit(text = "UP"))
        assertEquals(a, PopupTestKit.dump(kb(), "qwerty", KeyboardElement.ALPHABET, "x"), "the keyboard is left whole: no Backspace would be left")
    }

    @Test fun aSecondEnterLetsTheFirstBeChanged() {
        val s = stock(); val e = s.byCode(Constants.CODE_ENTER); val p = s.byCode('.'.code)
        publish("period" to FnKeys.Edit(action = "action"), "action" to FnKeys.Edit(action = clipboard))
        val k = kb()
        assertEquals(Constants.CODE_ENTER, k.at(p.x, p.y).code)
        assertEquals(KeyCode.CLIPBOARD, k.at(e.x, e.y).code)
        assertEquals(p.width, k.at(p.x, p.y).width, "the period slot keeps its width"); assertEquals(e.width, k.at(e.x, e.y).width, "the Enter slot keeps the Enter width setting")
    }

    @Test fun theSpaceBarKeepsItsWidthWhenItsLabelIsChanged() {
        val s = stock(); val sp = s.byCode(Constants.CODE_SPACE)
        publish("space" to FnKeys.Edit(text = "SPC"))
        val k = kb().at(sp.x, sp.y)
        assertEquals(Constants.CODE_SPACE, k.code); assertEquals("SPC", k.label); assertEquals(sp.width, k.width)
    }

    @Test fun theShiftedPageIsChangedAndTheSymbolsPageIsNot() {
        val shifted = stock(KeyboardElement.ALPHABET_MANUAL_SHIFTED).byCode(KeyCode.DELETE)
        publish("delete" to FnKeys.Edit(text = "DEL"))
        assertEquals("DEL", kb(KeyboardElement.ALPHABET_MANUAL_SHIFTED).at(shifted.x, shifted.y).label)
        val a = PopupTestKit.dump(stock(KeyboardElement.SYMBOLS), "qwerty", KeyboardElement.SYMBOLS, "x")
        assertEquals(a, PopupTestKit.dump(kb(KeyboardElement.SYMBOLS), "qwerty", KeyboardElement.SYMBOLS, "x"), "the symbols page is as it was: the way back is there")
    }

    @Test fun theCacheStampFollowsTheEdits() {
        FnKeys.publish(null); val a = FnKeys.stamp()
        publish("shift" to FnKeys.Edit(text = "UP")); val b = FnKeys.stamp()
        publish("shift" to FnKeys.Edit(text = "UP2")); val c = FnKeys.stamp()
        assertTrue(a == 0 && b != 0 && c != 0 && b != c)
    }
}
