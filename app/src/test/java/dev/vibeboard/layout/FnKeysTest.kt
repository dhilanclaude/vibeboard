// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Function keys": the stored form, the invariants (a way to the symbols, Enter, Backspace, a space bar) and what an edit may do. */
@RunWith(RobolectricTestRunner::class)
class FnKeysTest {
    private val all = FnKeys.IDS_LETTERS // the function keys of a letter page
    private val clipboard = SpecialKeys.all().first { it.id == "clipboard" }.spec
    private val symbols = SpecialKeys.all().first { it.id == "symbols" }.spec
    private val enter = SpecialKeys.all().first { it.id == "enter" }.spec
    private val space = SpecialKeys.all().first { it.id == "space" }.spec
    private val delete = SpecialKeys.all().first { it.id == "delete" }.spec

    private fun store(vararg e: Pair<String, FnKeys.Edit>) = FnKeys.Store(mapOf(*e))

    @Test fun theStoredFormRoundTripsAndEveryDefaultIsDropped() {
        val s = store("delete" to FnKeys.Edit(action = "shift", text = "X"), "space" to FnKeys.Edit(icon = "emoji_normal_key"), "period" to FnKeys.Edit(action = clipboard))
        val raw = FnKeys.render(s)!!
        val back = FnKeys.parse(raw)
        assertEquals(s.keys, back.keys)
        assertEquals(raw, FnKeys.render(back))
        assertNull(FnKeys.render(FnKeys.EMPTY))
        assertTrue(FnKeys.with(s, "delete", FnKeys.Edit()).keys.keys == setOf("space", "period"), "an edit with nothing set is removed")
        assertTrue(FnKeys.with(s, "delete", null).keys.keys == setOf("space", "period"), "null resets the key")
    }

    @Test fun theParserIsTolerant() {
        assertTrue(FnKeys.parse(null).isEmpty()); assertTrue(FnKeys.parse("").isEmpty()); assertTrue(FnKeys.parse("not json").isEmpty())
        assertTrue(FnKeys.parse("{\"v\":1,\"k\":{\"nokey\":{\"t\":\"x\"}}}").isEmpty(), "an unknown key is dropped")
        assertTrue(FnKeys.parse("{\"v\":1,\"k\":{\"shift\":{\"a\":\"!icon/x|\"}}}").isEmpty(), "an action with no code is dropped")
        assertTrue(FnKeys.parse("{\"v\":1,\"k\":{\"shift\":{\"t\":\"a|b\"}}}").isEmpty(), "a text with the key syntax in it is dropped")
        assertTrue(FnKeys.parse("{\"v\":1,\"k\":{\"shift\":{\"t\":\"abcdefghij\"}}}").isEmpty(), "a text longer than the key can show is dropped")
        assertEquals("X", FnKeys.parse("{\"v\":1,\"k\":{\"shift\":{\"t\":\"X\",\"i\":\"shift_key\"}}}").edit("shift")?.text)
        assertNull(FnKeys.parse("{\"v\":1,\"k\":{\"shift\":{\"t\":\"X\",\"i\":\"shift_key\"}}}").edit("shift")?.icon, "text wins over an icon")
    }

    @Test fun anUnchangedKeyboardMeetsEveryNeed() {
        assertTrue(FnKeys.violations(all, FnKeys.EMPTY).isEmpty())
    }

    @Test fun theCodesOfActions() {
        assertEquals(KeyCode.SHIFT, FnKeys.codeOf("shift")); assertEquals(KeyCode.DELETE, FnKeys.codeOf("delete")); assertEquals(10, FnKeys.codeOf("action")); assertEquals(32, FnKeys.codeOf("space"))
        assertEquals(KeyCode.SYMBOL, FnKeys.codeOf(symbols)); assertEquals(KeyCode.CLIPBOARD, FnKeys.codeOf(clipboard)); assertEquals(10, FnKeys.codeOf(enter)); assertEquals(32, FnKeys.codeOf(space))
    }

    @Test fun swappingFunctionKeysKeepsEveryNeed() {
        val s = store("delete" to FnKeys.Edit(action = "shift"), "shift" to FnKeys.Edit(action = "delete"))
        assertTrue(FnKeys.violations(all, s).isEmpty())
        assertTrue(FnKeys.introduced(all, s).isEmpty())
    }

    @Test fun takingAwayTheOnlyKeyOfANeedIsRefusedAndNamed() {
        assertEquals(setOf(FnKeys.Need.BACKSPACE), FnKeys.introduced(all, store("delete" to FnKeys.Edit(action = clipboard))))
        assertEquals(setOf(FnKeys.Need.ENTER), FnKeys.introduced(all, store("action" to FnKeys.Edit(action = clipboard))))
        assertEquals(setOf(FnKeys.Need.SPACE), FnKeys.introduced(all, store("space" to FnKeys.Edit(action = clipboard))))
        assertEquals(setOf(FnKeys.Need.SYMBOLS), FnKeys.introduced(all, store("symbol_alpha" to FnKeys.Edit(action = clipboard))))
        // two at once
        assertEquals(setOf(FnKeys.Need.ENTER, FnKeys.Need.SPACE), FnKeys.introduced(all, store("action" to FnKeys.Edit(action = "shift"), "space" to FnKeys.Edit(action = "shift"))))
    }

    @Test fun aSecondKeyForTheNeedMakesTheChangeAllowed() {
        // Enter on the period key as well: the Enter key can then do something else
        val s = store("period" to FnKeys.Edit(action = "action"), "action" to FnKeys.Edit(action = clipboard))
        assertTrue(FnKeys.introduced(all, s).isEmpty())
        // the same for the way to the symbols: the symbols page entry on the comma key
        assertTrue(FnKeys.introduced(all, store("comma" to FnKeys.Edit(action = symbols), "symbol_alpha" to FnKeys.Edit(action = clipboard))).isEmpty())
        // and a Backspace entry and a space entry of the special-key list count like the keys
        assertTrue(FnKeys.introduced(all, store("period" to FnKeys.Edit(action = delete), "delete" to FnKeys.Edit(action = clipboard))).isEmpty())
        assertTrue(FnKeys.introduced(all, store("period" to FnKeys.Edit(action = space), "space" to FnKeys.Edit(action = clipboard))).isEmpty())
    }

    @Test fun aLayoutThatLacksANeedItselfIsNotBlamedForIt() {
        // a letter page without a language key and without an emoji key: nothing there to change; and a page whose functional row has no symbols key keeps lacking it, an edit adds no blame
        val present = listOf("shift", "delete", "comma", "space", "period", "action") // no symbols key
        assertEquals(setOf(FnKeys.Need.SYMBOLS), FnKeys.violations(present, FnKeys.EMPTY))
        assertTrue(FnKeys.introduced(present, store("shift" to FnKeys.Edit(text = "S"))).isEmpty())
    }

    @Test fun theTextOfAKeyIsShortAndPlain() {
        assertTrue(FnKeys.validText("A")); assertTrue(FnKeys.validText("abc123")); assertTrue(FnKeys.validText("⌫"))
        assertTrue(!FnKeys.validText("")); assertTrue(!FnKeys.validText("abcdefg")); assertTrue(!FnKeys.validText("a|b")); assertTrue(!FnKeys.validText("a!b")); assertTrue(!FnKeys.validText("a b")); assertTrue(!FnKeys.validText("a,b"))
    }
}
