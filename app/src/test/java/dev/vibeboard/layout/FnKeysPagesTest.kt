// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import androidx.core.content.edit
import dev.vibeboard.settings.PopupMenusModel
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardMode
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Function keys" on the pages other than the letters: the symbols pages (functional row) and the number pad, the phone pages and the number page (keys of the layout file), per page. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class FnKeysPagesTest {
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
    private val symbolsSpec = SpecialKeys.all().first { it.id == "symbols" }.spec

    private val pages = listOf(
        Triple(KeyOverrides.PAGE_SYMBOLS, KeyboardElement.SYMBOLS, KeyboardMode.TEXT),
        Triple(KeyOverrides.PAGE_MORE_SYMBOLS, KeyboardElement.SYMBOLS_SHIFTED, KeyboardMode.TEXT),
        Triple(KeyOverrides.PAGE_NUMPAD, KeyboardElement.NUMPAD, KeyboardMode.TEXT),
        Triple(KeyOverrides.PAGE_PHONE, KeyboardElement.PHONE, KeyboardMode.PHONE),
        Triple(KeyOverrides.PAGE_PHONE_SYMBOLS, KeyboardElement.PHONE_SYMBOLS, KeyboardMode.PHONE),
        Triple(KeyOverrides.PAGE_NUMBER, KeyboardElement.NUMBER, KeyboardMode.NUMBER),
    )

    private fun kb(scope: String): Keyboard = pages.first { it.first == scope }.let { (_, e, m) -> PopupTestKit.build(latinIME, "qwerty", e, m) }
    private fun stock(scope: String): Keyboard = FnKeys.withoutEdits { kb(scope) }
    private fun dump(scope: String): List<String> = pages.first { it.first == scope }.let { (_, e, _) -> PopupTestKit.dump(kb(scope), "q", e, "x") }
    private fun Keyboard.byCode(code: Int): Key = sortedKeys.first { it.code == code }
    private fun Keyboard.at(x: Int, y: Int): Key = sortedKeys.first { it.x == x && it.y == y }
    private fun publish(scope: String, vararg e: Pair<String, FnKeys.Edit>) = FnKeys.publish(FnKeys.render(FnKeys.Store(emptyMap(), mapOf(scope to mapOf(*e)))))

    @Test fun theStoredFormHoldsThePagesAndDropsUnknownOnes() {
        val s = FnKeys.Store(mapOf("shift" to FnKeys.Edit(text = "UP")), mapOf(KeyOverrides.PAGE_NUMPAD to mapOf("delete" to FnKeys.Edit(text = "DEL")), KeyOverrides.PAGE_SYMBOLS to mapOf("alpha" to FnKeys.Edit(action = clipboard))))
        val back = FnKeys.parse(FnKeys.render(s))
        assertEquals(s.keys, back.keys); assertEquals(s.pages, back.pages)
        assertEquals(FnKeys.render(s), FnKeys.render(back))
        assertTrue(FnKeys.parse("{\"v\":1,\"k\":{},\"p\":{\"page:nowhere\":{\"delete\":{\"t\":\"X\"}},\"page:numpad\":{\"nokey\":{\"t\":\"X\"}}}}").isEmpty())
        assertEquals(setOf(KeyOverrides.PAGE_NUMPAD), FnKeys.withOn(FnKeys.EMPTY, KeyOverrides.PAGE_NUMPAD, "space", FnKeys.Edit(text = "SP")).pages.keys)
        assertTrue(FnKeys.withOn(FnKeys.withOn(FnKeys.EMPTY, KeyOverrides.PAGE_NUMPAD, "space", FnKeys.Edit(text = "SP")), KeyOverrides.PAGE_NUMPAD, "space", null).isEmpty())
        assertTrue(FnKeys.withoutPage(s, KeyOverrides.PAGE_NUMPAD).pages.keys == setOf(KeyOverrides.PAGE_SYMBOLS))
    }

    @Test fun withNothingStoredEveryPageIsTheLayoutFile() {
        for ((scope, _, _) in pages) { val a = dump(scope); FnKeys.publish(null); assertEquals(a, dump(scope), scope) }
    }

    @Test fun aTextOnBackspaceOfTheSymbolsPageChangesItAndNothingElseOnThatPage() {
        val d = stock(KeyOverrides.PAGE_SYMBOLS).byCode(KeyCode.DELETE)
        val letters = PopupTestKit.dump(PopupTestKit.build(latinIME, "qwerty", KeyboardElement.ALPHABET), "q", KeyboardElement.ALPHABET, "x")
        val more = dump(KeyOverrides.PAGE_MORE_SYMBOLS)
        publish(KeyOverrides.PAGE_SYMBOLS, "delete" to FnKeys.Edit(text = "DEL"))
        val k = kb(KeyOverrides.PAGE_SYMBOLS).at(d.x, d.y)
        assertEquals(KeyCode.DELETE, k.code); assertEquals("DEL", k.label); assertEquals(d.width, k.width)
        assertEquals(letters, PopupTestKit.dump(PopupTestKit.build(latinIME, "qwerty", KeyboardElement.ALPHABET), "q", KeyboardElement.ALPHABET, "x"), "the letter page is not touched")
        assertEquals(more, dump(KeyOverrides.PAGE_MORE_SYMBOLS), "the shifted symbols page is its own page")
    }

    @Test fun theSymbolsPageCanSwapItsShiftAndBackspaceKeys() {
        val s = stock(KeyOverrides.PAGE_SYMBOLS); val sh = s.byCode(KeyCode.SHIFT); val d = s.byCode(KeyCode.DELETE)
        publish(KeyOverrides.PAGE_SYMBOLS, "shift" to FnKeys.Edit(action = "delete"), "delete" to FnKeys.Edit(action = "shift"))
        val k = kb(KeyOverrides.PAGE_SYMBOLS)
        assertEquals(KeyCode.DELETE, k.at(sh.x, sh.y).code); assertEquals(KeyCode.SHIFT, k.at(d.x, d.y).code)
    }

    @Test fun anEditThatTakesAwayBackspaceOrTheWayBackIsIgnoredOnEveryPage() {
        for ((scope, _, _) in pages) {
            val a = dump(scope)
            val s = stock(scope)
            val ids = FnKeys.IDS.filter { id -> s.sortedKeys.any { it.code == FnKeys.defaultCode(id) } }
            // Backspace: its only key is changed into the clipboard key
            if ("delete" in ids) { publish(scope, "delete" to FnKeys.Edit(action = clipboard)); assertEquals(a, dump(scope), "$scope: no Backspace would be left"); FnKeys.publish(null) }
            if ("space" in ids) { publish(scope, "space" to FnKeys.Edit(action = clipboard)); assertEquals(a, dump(scope), "$scope: no space bar would be left"); FnKeys.publish(null) }
            if ("action" in ids) { publish(scope, "action" to FnKeys.Edit(action = clipboard)); assertEquals(a, dump(scope), "$scope: no Enter would be left"); FnKeys.publish(null) }
        }
    }

    @Test fun theWayBackOfAPageIsKeptWhereThePageHasOne() {
        // the symbols page: the abc key is the only way back
        val s = stock(KeyOverrides.PAGE_SYMBOLS)
        val back = s.sortedKeys.first { it.code == KeyCode.SYMBOL_ALPHA }
        val a = dump(KeyOverrides.PAGE_SYMBOLS)
        publish(KeyOverrides.PAGE_SYMBOLS, "symbol_alpha" to FnKeys.Edit(action = clipboard))
        assertEquals(a, dump(KeyOverrides.PAGE_SYMBOLS), "the symbols page keeps its way back")
        FnKeys.publish(null)
        // a label on it is fine
        publish(KeyOverrides.PAGE_SYMBOLS, "symbol_alpha" to FnKeys.Edit(text = "BACK"))
        assertEquals("BACK", kb(KeyOverrides.PAGE_SYMBOLS).at(back.x, back.y).label); assertEquals(KeyCode.SYMBOL_ALPHA, kb(KeyOverrides.PAGE_SYMBOLS).at(back.x, back.y).code)
        FnKeys.publish(null)
        // the phone page: the switch key is its only way to the other phone page
        val ph = dump(KeyOverrides.PAGE_PHONE)
        publish(KeyOverrides.PAGE_PHONE, "symbol_alpha" to FnKeys.Edit(action = clipboard))
        assertEquals(ph, dump(KeyOverrides.PAGE_PHONE))
        FnKeys.publish(null)
        // the number pad has two: the letters key and the symbols key; one can go when the other stays
        val np = stock(KeyOverrides.PAGE_NUMPAD); val alpha = np.byCode(KeyCode.ALPHA)
        publish(KeyOverrides.PAGE_NUMPAD, "alpha" to FnKeys.Edit(action = clipboard))
        assertEquals(KeyCode.CLIPBOARD, kb(KeyOverrides.PAGE_NUMPAD).at(alpha.x, alpha.y).code)
    }

    @Test fun theNumberPageHasNoWayBackAndIsNotBlamedForIt() {
        val s = stock(KeyOverrides.PAGE_NUMBER)
        assertTrue(s.sortedKeys.none { it.code == KeyCode.ALPHA || it.code == KeyCode.SYMBOL_ALPHA || it.code == KeyCode.SYMBOL })
        val e = s.byCode(Constants.CODE_ENTER)
        publish(KeyOverrides.PAGE_NUMBER, "action" to FnKeys.Edit(text = "GO"))
        val k = kb(KeyOverrides.PAGE_NUMBER).at(e.x, e.y)
        assertEquals(Constants.CODE_ENTER, k.code); assertEquals("GO", k.label); assertEquals(e.width, k.width)
    }

    @Test fun aPageEditDoesNotTouchOtherPages() {
        val phone = dump(KeyOverrides.PAGE_PHONE); val number = dump(KeyOverrides.PAGE_NUMBER); val phoneSymbols = dump(KeyOverrides.PAGE_PHONE_SYMBOLS)
        val e = stock(KeyOverrides.PAGE_NUMPAD).byCode(Constants.CODE_SPACE)
        publish(KeyOverrides.PAGE_NUMPAD, "space" to FnKeys.Edit(text = "SP"))
        val k = kb(KeyOverrides.PAGE_NUMPAD).at(e.x, e.y)
        assertEquals(Constants.CODE_SPACE, k.code); assertEquals("SP", k.label)
        assertEquals(phone, dump(KeyOverrides.PAGE_PHONE)); assertEquals(number, dump(KeyOverrides.PAGE_NUMBER)); assertEquals(phoneSymbols, dump(KeyOverrides.PAGE_PHONE_SYMBOLS))
    }

    @Test fun aSecondBackspaceKeyLetsTheFirstBeChangedOnTheSymbolsPage() {
        val s = stock(KeyOverrides.PAGE_SYMBOLS); val d = s.byCode(KeyCode.DELETE); val sh = s.byCode(KeyCode.SHIFT)
        publish(KeyOverrides.PAGE_SYMBOLS, "shift" to FnKeys.Edit(action = "delete"), "delete" to FnKeys.Edit(action = clipboard))
        val k = kb(KeyOverrides.PAGE_SYMBOLS)
        assertEquals(KeyCode.DELETE, k.at(sh.x, sh.y).code); assertEquals(KeyCode.CLIPBOARD, k.at(d.x, d.y).code)
    }

    @Test fun theLettersPageEditsAndThePageEditsAreIndependent() {
        val l = FnKeys.Store(mapOf("shift" to FnKeys.Edit(text = "UP")))
        val withPage = FnKeys.withOn(l, KeyOverrides.PAGE_NUMPAD, "space", FnKeys.Edit(text = "SP"))
        assertEquals("UP", withPage.edit("shift")?.text); assertNull(withPage.editOn(KeyOverrides.PAGE_SYMBOLS, "shift"))
        assertEquals("SP", withPage.editOn(KeyOverrides.PAGE_NUMPAD, "space")?.text)
        // the cells (learned data) are only for the letter pages
        assertTrue(FnKeys.cellsOf(FnKeys.Store(emptyMap(), mapOf(KeyOverrides.PAGE_SYMBOLS to mapOf("shift" to FnKeys.Edit(action = "delete"), "delete" to FnKeys.Edit(action = "shift"))))).isEmpty())
    }

    @Test fun theModelsTilesOfAPageCarryTheirFunctionKeys() {
        val ps = PopupMenusModel.pages(latinIME)
        if (ps.isEmpty()) return
        for (p in ps) {
            val fns = p.rows.flatten().mapNotNull { it.fn }
            assertTrue(fns.isNotEmpty(), "${p.name} has function key tiles")
            // an edit that would take away what the page needs is refused with the reason, the one that does not is allowed
            val present = PopupMenusModel.presentFn(p)
            if ("delete" in present) assertEquals(setOf(FnKeys.Need.BACKSPACE), PopupMenusModel.fnRefusal(p, FnKeys.withOn(FnKeys.EMPTY, p.fnScope, "delete", FnKeys.Edit(action = clipboard))), p.name)
            if ("shift" in present && "delete" in present) assertTrue(PopupMenusModel.fnRefusal(p, FnKeys.withOn(FnKeys.withOn(FnKeys.EMPTY, p.fnScope, "shift", FnKeys.Edit(action = "delete")), p.fnScope, "delete", FnKeys.Edit(action = "shift"))).isEmpty())
        }
    }
}
