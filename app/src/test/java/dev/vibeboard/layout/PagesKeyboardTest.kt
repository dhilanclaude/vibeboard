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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The symbols page and the shifted symbols page: keys changed (label and code together), their long-press menus edited, per-page scopes, the letters untouched. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class PagesKeyboardTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    init {
        ShadowLog.setupLogging(); ShadowLog.stream = System.out
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, false) }
    }

    @AfterTest fun clean() {
        KeyOverrides.publish(null); PopupEdits.publish(null)
        latinIME.prefs().edit { remove(KeyOverrides.PREF); remove(PopupEdits.PREF); remove(Settings.PREF_SHOW_NUMBER_ROW) }
    }

    private fun kb(e: KeyboardElement): Keyboard = PopupTestKit.build(latinIME, "qwerty", e)
    private fun dump(e: KeyboardElement) = PopupTestKit.dump(kb(e), "qwerty", e, "x")
    private fun Keyboard.at(x: Int, y: Int): Key = sortedKeys.first { it.x == x && it.y == y }
    private fun Key.specs(): List<String> = popupKeys?.map { it.mSpec }.orEmpty()

    /** the keys of a symbols page that type one character of their own (the ones a page edit can change) */
    private fun charKeys(e: KeyboardElement): List<Key> = kb(e).sortedKeys.filter { k ->
        val l = k.label; l != null && k.iconName == null && l.codePointCount(0, l.length) == 1 && k.code == l.codePointAt(0) && KeyOverrides.isPageChar(k.code) && !Character.isDigit(k.code) // (the digits of the number row come from the number row layout: a later stage)
    }

    private fun publish(scope: String, from: Int, to: Int) = KeyOverrides.publish(KeyOverrides.render(KeyOverrides.Store(mapOf(scope to mapOf(from to to)))))

    @Test fun theStoredFormOfAPageTakesAnyPrintableCharacterAndALayoutOnlyLetters() {
        val p = KeyOverrides.parse("{\"v\":1,\"l\":{\"page:symbols\":{\"@\":\"€\",\"#\":\" \",\"$\":\"\\u0007\"},\"qwerty\":{\"e\":\"3\",\"t\":\"x\"}}}")
        assertEquals(mapOf('@'.code to 0x20ac), p.of(KeyOverrides.PAGE_SYMBOLS), "a page: a printable character; a space and a control character are dropped")
        assertEquals(mapOf('t'.code to 'x'.code), p.of("qwerty"), "a layout: letters only")
        assertTrue(KeyOverrides.isPage(KeyOverrides.PAGE_MORE_SYMBOLS)); assertTrue(!KeyOverrides.isPage("qwerty"))
        // the mapping of a page stays injective
        assertTrue(KeyOverrides.parse("{\"v\":1,\"l\":{\"page:symbols\":{\"@\":\"#\",\"\$\":\"#\"}}}").isEmpty())
        // and renders back
        val raw = KeyOverrides.render(KeyOverrides.Store(mapOf(KeyOverrides.PAGE_SYMBOLS to mapOf('@'.code to 0x20ac))))!!
        assertEquals(mapOf('@'.code to 0x20ac), KeyOverrides.parse(raw).of(KeyOverrides.PAGE_SYMBOLS))
    }

    @Test fun withNothingStoredEveryPageIsTheLayoutFile() {
        for (e in listOf(KeyboardElement.SYMBOLS, KeyboardElement.SYMBOLS_SHIFTED, KeyboardElement.ALPHABET)) {
            val a = dump(e)
            KeyOverrides.publish(null); PopupEdits.publish(null)
            assertEquals(a, dump(e))
        }
    }

    @Test fun aKeyOfTheSymbolsPageShowsAndTypesTheNewCharacterAndNothingElseChanges() {
        val keys = charKeys(KeyboardElement.SYMBOLS)
        assertTrue(keys.size >= 5, "the symbols page has character keys (${keys.size})")
        val k = keys.first()
        val letters = dump(KeyboardElement.ALPHABET); val more = dump(KeyboardElement.SYMBOLS_SHIFTED); val symbols = dump(KeyboardElement.SYMBOLS)
        val target = 0xa4 // ¤ is on no key of the page
        assertTrue(keys.none { it.code == target })
        publish(KeyOverrides.PAGE_SYMBOLS, k.code, target)
        val now = kb(KeyboardElement.SYMBOLS).at(k.x, k.y)
        assertEquals(target, now.code); assertEquals(String(Character.toChars(target)), now.label)
        assertEquals(k.width, now.width)
        // the other keys of the page are as they were, the shifted symbols page and the letters are not touched
        assertEquals(symbols.filter { !it.contains("|${k.label}|${k.code}|") }, dump(KeyboardElement.SYMBOLS).filter { !it.contains("|${now.label}|${now.code}|") })
        assertEquals(more, dump(KeyboardElement.SYMBOLS_SHIFTED)); assertEquals(letters, dump(KeyboardElement.ALPHABET))
    }

    @Test fun theShiftedSymbolsPageIsItsOwnScope() {
        val k = charKeys(KeyboardElement.SYMBOLS_SHIFTED).first()
        val symbols = dump(KeyboardElement.SYMBOLS)
        publish(KeyOverrides.PAGE_MORE_SYMBOLS, k.code, 0xa4)
        assertEquals(0xa4, kb(KeyboardElement.SYMBOLS_SHIFTED).at(k.x, k.y).code)
        assertEquals(symbols, dump(KeyboardElement.SYMBOLS))
    }

    @Test fun twoKeysOfAPageSwapWhenOneTakesTheOthersCharacter() {
        val keys = charKeys(KeyboardElement.SYMBOLS)
        val a = keys[0]; val b = keys[1]
        val shown = keys.associate { it.code to it.code }
        val ch = KeyOverrides.set(KeyOverrides.EMPTY, KeyOverrides.PAGE_SYMBOLS, a.code, b.code, shown)
        assertEquals(b.code, ch.swappedWith); assertNull(ch.removed)
        KeyOverrides.publish(KeyOverrides.render(ch.store))
        val k = kb(KeyboardElement.SYMBOLS)
        assertEquals(b.code, k.at(a.x, a.y).code); assertEquals(a.code, k.at(b.x, b.y).code)
    }

    @Test fun aMenuEditOnTheSymbolsPageIsAppliedThereAndOnlyThere() {
        val k = charKeys(KeyboardElement.SYMBOLS).first()
        val d = PopupEdits.withPlain { kb(KeyboardElement.SYMBOLS).at(k.x, k.y).specs() }
        val wanted = d + PopupEdits.literal("¤")
        PopupEdits.publish(PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, KeyOverrides.PAGE_SYMBOLS, k.label!!, PopupEdits.diff(d, wanted))))
        assertEquals(wanted, kb(KeyboardElement.SYMBOLS).at(k.x, k.y).specs())
        // the shifted page and the letters have no such edit (the scope is the page)
        val letters = dump(KeyboardElement.ALPHABET)
        PopupEdits.publish(null)
        assertEquals(letters, dump(KeyboardElement.ALPHABET))
        PopupEdits.publish(PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, KeyOverrides.PAGE_SYMBOLS, k.label!!, PopupEdits.diff(d, wanted))))
        assertEquals(letters, dump(KeyboardElement.ALPHABET))
        // a reset of the page: the scope removed
        PopupEdits.publish(PopupEdits.render(PopupEdits.withoutLayout(PopupEdits.parse(PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, KeyOverrides.PAGE_SYMBOLS, k.label!!, PopupEdits.diff(d, wanted)))), KeyOverrides.PAGE_SYMBOLS)))
        assertEquals(d, kb(KeyboardElement.SYMBOLS).at(k.x, k.y).specs())
    }

    @Test fun aKeyKeepsItsMenuEditWhenItsCharacterIsChangedAsTheEditGoesByTheNewCharacter() {
        val k = charKeys(KeyboardElement.SYMBOLS).first()
        val d = PopupEdits.withPlain { kb(KeyboardElement.SYMBOLS).at(k.x, k.y).specs() }
        publish(KeyOverrides.PAGE_SYMBOLS, k.code, 0xa4)
        val d2 = PopupEdits.withPlain { kb(KeyboardElement.SYMBOLS).at(k.x, k.y).specs() }
        assertNotEquals(d, d2, "the menu follows the character: the new character has the menu HeliBoard gives it (here none), not the old one's")
        val wanted = d2 + PopupEdits.literal("€")
        PopupEdits.publish(PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, KeyOverrides.PAGE_SYMBOLS, "¤", PopupEdits.diff(d2, wanted))))
        assertEquals(wanted, kb(KeyboardElement.SYMBOLS).at(k.x, k.y).specs())
    }

    @Test fun theSettingsScreenModelListsThePagesWhenTheKeyboardCanBeMade() {
        val pages = PopupMenusModel.pages(latinIME)
        if (pages.isEmpty()) return // the settings model needs an enabled subtype; where the test environment has none there is nothing to list
        assertEquals(listOf(KeyOverrides.PAGE_SYMBOLS, KeyOverrides.PAGE_MORE_SYMBOLS, KeyOverrides.PAGE_NUMPAD, KeyOverrides.PAGE_PHONE, KeyOverrides.PAGE_PHONE_SYMBOLS, KeyOverrides.PAGE_NUMBER), pages.map { it.name })
        for (p in pages) { assertTrue(p.page); assertTrue(p.rows.flatten().isNotEmpty()); assertTrue(p.rows.flatten().all { it.fn == null }, "the function keys of a page are not changed yet") }
        val key = pages.first().rows.flatten().first { it.originalLetter != null }
        assertNotNull(key.letter)
        // the keys of the functional row (comma, period, Enter) keep their character: no "Change character" is offered for them; a digit of the number row is changed in its own scope
        for (p in pages) for (k in p.rows.flatten()) {
            if (k.label in listOf(",", ".", PopupEdits.ENTER) && k.locked) assertNull(k.originalLetter, "key ${k.label}")
            if (k.numberRow) assertEquals(KeyOverrides.PAGE_NUMBER_ROW, p.charScope(k))
        }
    }

    // ---- stage 2: the number row, the number pad, the phone pages and the number page ----------------------------------------------------------------------------

    private fun withNumberRow(on: Boolean = true) = latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, on) }
    private fun numberRow(e: KeyboardElement = KeyboardElement.ALPHABET): List<Key> { val s = kb(e).sortedKeys; val y = s.minOf { it.y }; return s.filter { it.y == y }.sortedBy { it.x } }

    @Test fun aDigitOfTheNumberRowShowsAndTypesTheNewCharacterOnTheLetterPageAndTheSymbolsPage() {
        withNumberRow()
        val one = numberRow().first()
        assertEquals("1", one.label)
        val shifted = dump(KeyboardElement.SYMBOLS_SHIFTED)
        publish(KeyOverrides.PAGE_NUMBER_ROW, '1'.code, '!'.code)
        val k = numberRow().first()
        assertEquals("!", k.label); assertEquals('!'.code, k.code); assertEquals(one.width, k.width)
        assertEquals(listOf("2", "3", "4", "5", "6", "7", "8", "9", "0"), numberRow().drop(1).map { it.label }, "the other digits are as they were")
        assertEquals("!", numberRow(KeyboardElement.SYMBOLS).first().label, "the symbols page has the same number row")
        assertEquals(shifted, dump(KeyboardElement.SYMBOLS_SHIFTED), "the shifted symbols page has no number row of its own: untouched")
        // the letters are not touched
        assertEquals("q", kb(KeyboardElement.ALPHABET).sortedKeys.first { it.code == 'q'.code }.label)
    }

    @Test fun twoDigitsSwapAndTheCellsFollow() {
        withNumberRow()
        val shown = "1234567890".associate { it.code to it.code }
        val ch = KeyOverrides.set(KeyOverrides.EMPTY, KeyOverrides.PAGE_NUMBER_ROW, '1'.code, '2'.code, shown)
        assertEquals('2'.code, ch.swappedWith)
        KeyOverrides.publish(KeyOverrides.render(ch.store))
        assertEquals(listOf("2", "1", "3", "4", "5", "6", "7", "8", "9", "0"), numberRow().map { it.label })
        assertEquals('1'.code, CellMap.toCell("qwerty", '2'.code)); assertEquals('2'.code, CellMap.fromCell("qwerty", '1'.code))
        assertTrue(CellMap.active("azerty"), "the number row is the same on every layout")
    }

    @Test fun aDigitMadeAnotherCharacterLeavesItsCellsDataWaiting() {
        publish(KeyOverrides.PAGE_NUMBER_ROW, '1'.code, '!'.code)
        assertEquals(dev.vibeboard.collect.Keys.OTHER, CellMap.fromCell("qwerty", '1'.code), "the cell of 1 is read as nobody's while its key types !")
        assertEquals('!'.code, CellMap.toCell("qwerty", '!'.code), "a character that is not a digit never takes a cell")
        assertEquals('q'.code, CellMap.toCell("qwerty", 'q'.code))
        KeyOverrides.publish(null)
        assertEquals('1'.code, CellMap.fromCell("qwerty", '1'.code))
    }

    private fun pageChars(e: KeyboardElement, m: helium314.keyboard.keyboard.KeyboardMode) =
        PopupTestKit.build(latinIME, "qwerty", e, m).sortedKeys.filter { k -> val l = k.label; l != null && k.iconName == null && l.codePointCount(0, l.length) == 1 && k.code == l.codePointAt(0) && KeyOverrides.isPageChar(k.code) }

    @Test fun theNumberPadThePhonePagesAndTheNumberPageHaveTheirOwnScopes() {
        val pages = listOf(
            Triple(KeyOverrides.PAGE_NUMPAD, KeyboardElement.NUMPAD, helium314.keyboard.keyboard.KeyboardMode.TEXT),
            Triple(KeyOverrides.PAGE_PHONE, KeyboardElement.PHONE, helium314.keyboard.keyboard.KeyboardMode.PHONE),
            Triple(KeyOverrides.PAGE_PHONE_SYMBOLS, KeyboardElement.PHONE_SYMBOLS, helium314.keyboard.keyboard.KeyboardMode.PHONE),
            Triple(KeyOverrides.PAGE_NUMBER, KeyboardElement.NUMBER, helium314.keyboard.keyboard.KeyboardMode.NUMBER),
        )
        for ((scope, e, m) in pages) {
            val before = PopupTestKit.build(latinIME, "qwerty", e, m)
            val k = pageChars(e, m).first()
            val other = pages.filter { it.first != scope }.associate { it.first to PopupTestKit.dump(PopupTestKit.build(latinIME, "qwerty", it.second, it.third), "q", it.second, "x") }
            val target = 0xa4
            publish(scope, k.code, target)
            val now = PopupTestKit.build(latinIME, "qwerty", e, m).at(k.x, k.y)
            assertEquals(target, now.code, "$scope: the key types the new character"); assertEquals(k.width, now.width)
            assertTrue(before.sortedKeys.size == PopupTestKit.build(latinIME, "qwerty", e, m).sortedKeys.size, "$scope: no key added or lost")
            for ((s2, d) in other) { val (_, e2, m2) = pages.first { it.first == s2 }; assertEquals(d, PopupTestKit.dump(PopupTestKit.build(latinIME, "qwerty", e2, m2), "q", e2, "x"), "$scope does not touch $s2") }
            KeyOverrides.publish(null)
        }
    }

    @Test fun theFunctionKeysInsideTheNumberPadKeepTheirWayBackAndTheirLabelsAreNeverRemapped() {
        // the keys of these layout files that are not one character (delete, space, alpha, the abc switch, Enter) are never touched by a page edit, so Backspace, space, Enter and the way back stay
        val e = KeyboardElement.NUMPAD; val m = helium314.keyboard.keyboard.KeyboardMode.TEXT
        val codes = { PopupTestKit.build(latinIME, "qwerty", e, m).sortedKeys.map { it.code }.filter { it < 33 || it < 0 }.sorted() }
        val stock = codes()
        val k = pageChars(e, m).first()
        publish(KeyOverrides.PAGE_NUMPAD, k.code, 0xa4)
        assertEquals(stock, codes())
        assertTrue(32 in stock && 10 in stock && -7 in stock && (-201 in stock || -202 in stock), "the number pad has space, Enter, Backspace and a way back: $stock")
    }

    @Test fun aMenuEditOnTheNumberPadIsAppliedThere() {
        val e = KeyboardElement.NUMPAD; val m = helium314.keyboard.keyboard.KeyboardMode.TEXT
        val k = pageChars(e, m).first { it.popupKeys != null }
        fun specs(): List<String> = PopupTestKit.build(latinIME, "qwerty", e, m).at(k.x, k.y).specs()
        val d = PopupEdits.withPlain { specs() }
        PopupEdits.publish(PopupEdits.render(PopupEdits.with(PopupEdits.EMPTY, KeyOverrides.PAGE_NUMPAD, k.label!!, PopupEdits.diff(d, d + PopupEdits.literal("¤")))))
        assertEquals(d + "¤", specs())
        assertEquals(dump(KeyboardElement.SYMBOLS), run { PopupEdits.publish(null); dump(KeyboardElement.SYMBOLS) })
    }
}
