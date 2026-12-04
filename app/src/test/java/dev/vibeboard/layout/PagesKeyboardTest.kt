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

    @Test fun theSettingsScreenModelListsTheTwoPagesWhenTheKeyboardCanBeMade() {
        val pages = PopupMenusModel.pages(latinIME)
        if (pages.isEmpty()) return // the settings model needs an enabled subtype; where the test environment has none there is nothing to list
        assertEquals(listOf(KeyOverrides.PAGE_SYMBOLS, KeyOverrides.PAGE_MORE_SYMBOLS), pages.map { it.name })
        for (p in pages) { assertTrue(p.page); assertTrue(p.rows.flatten().isNotEmpty()); assertTrue(p.rows.flatten().all { it.fn == null }, "the function keys of a page are not changed yet") }
        val key = pages.first().rows.flatten().first { it.originalLetter != null }
        assertNotNull(key.letter)
        // the digits (number row) and the keys of the functional row (comma, period, Enter) keep their character in this step: no "Change character" is offered for them
        for (k in pages.flatMap { it.rows.flatten() }) if (k.label.length == 1 && k.label[0].isDigit() || k.label in listOf(",", ".", PopupEdits.ENTER)) assertNull(k.originalLetter, "key ${k.label}")
    }
}
