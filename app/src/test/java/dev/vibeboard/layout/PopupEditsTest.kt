// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import helium314.keyboard.keyboard.internal.KeySpecParser
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The long-press menu edits ([PopupEdits]): applying, resetting, storing, and what the stored form does with entries it does not know. */
class PopupEditsTest {
    @AfterTest fun clean() = PopupEdits.publish(null)

    private val default = listOf("3", "è", "é", "ê", "ë")

    @Test fun anEditAddsRemovesAndReorders() {
        // the person: adds "€" and "ee" at the end, removes "è", moves "é" to the front
        val wanted = listOf("é", "3", "ê", "ë", "€", "ee")
        val edit = PopupEdits.diff(default, wanted)!!
        assertEquals(setOf("€", "ee"), edit.added)
        assertEquals(setOf("è"), edit.removed)
        assertEquals(wanted, PopupEdits.apply(default, edit))
    }

    @Test fun noChangeIsNoEdit() {
        assertNull(PopupEdits.diff(default, default))
        assertNull(PopupEdits.diff(default, default + default)) // the same entries twice are one
        assertNotNull(PopupEdits.diff(default, default.reversed())) // a reorder alone is an edit
        assertEquals(default.reversed(), PopupEdits.apply(default, PopupEdits.diff(default, default.reversed())!!))
    }

    @Test fun anEmptyMenuIsAnEdit() {
        val edit = PopupEdits.diff(default, emptyList())!!
        assertEquals(emptyList(), PopupEdits.apply(default, edit))
        assertEquals(default.toSet(), edit.removed)
    }

    @Test fun aSettingThatChangesTheDefaultMenuIsFollowed() {
        val edit = PopupEdits.diff(default, listOf("é", "3", "ê", "ë", "€"))!!
        // the number row is turned on: the digit is no longer part of the default menu, so it goes (the person did not add it); the person's own entry stays
        assertEquals(listOf("é", "ê", "ë", "€"), PopupEdits.apply(listOf("è", "é", "ê", "ë"), edit))
        // an update adds "ē" to the default menu: it appears after its predecessor; "è" stays removed
        assertEquals(listOf("é", "3", "ê", "ë", "ē", "€"), PopupEdits.apply(listOf("3", "è", "é", "ê", "ë", "ē"), edit))
        // a new entry before everything comes first
        assertEquals(listOf("ā", "é", "3", "ê", "ë", "€"), PopupEdits.apply(listOf("ā", "3", "è", "é", "ê", "ë"), edit))
    }

    @Test fun anEntryTheDefaultGainsLaterIsNotDoubled() {
        val edit = PopupEdits.diff(default, default + "€")!!
        assertEquals(default + "€", PopupEdits.apply(default + "€", edit)) // the default now has it too
    }

    @Test fun resetRemovesTheEditOfTheKeyAndTheLayout() {
        var s = PopupEdits.with(PopupEdits.EMPTY, "qwerty", "e", PopupEdits.diff(default, default.reversed()))
        s = PopupEdits.with(s, "qwerty", "a", PopupEdits.diff(listOf("à"), listOf("à", "@")))
        s = PopupEdits.with(s, "azerty", "e", PopupEdits.diff(default, listOf("€")))
        assertEquals(setOf("qwerty", "azerty"), s.layouts.keys)
        assertNull(PopupEdits.with(s, "qwerty", "e", null).edit("qwerty", "e")) // reset of one key
        assertNotNull(PopupEdits.with(s, "qwerty", "e", null).edit("qwerty", "a"))
        assertNull(PopupEdits.with(PopupEdits.with(s, "qwerty", "e", null), "qwerty", "a", null).layouts["qwerty"]) // the last key of a layout takes the layout with it
        val noQwerty = PopupEdits.withoutLayout(s, "qwerty") // reset of all keys of a layout
        assertEquals(setOf("azerty"), noQwerty.layouts.keys)
        assertNotNull(noQwerty.edit("azerty", "e")) // edits are per layout
        assertNull(PopupEdits.render(PopupEdits.withoutLayout(noQwerty, "azerty"))) // nothing left: nothing is stored
    }

    @Test fun storedFormRoundTrips() {
        var s = PopupEdits.with(PopupEdits.EMPTY, "swiftkey", "e", PopupEdits.diff(default, listOf("é", "3", "€", "ee", "a|b", "\\", "!x")))
        s = PopupEdits.with(s, "swiftkey", ",", PopupEdits.diff(listOf("!", "?"), listOf("?", "!")))
        val raw = PopupEdits.render(s)!!
        val back = PopupEdits.parse(raw)
        assertEquals(s.layouts, back.layouts)
        assertEquals(raw, PopupEdits.render(back)) // stable
    }

    @Test fun brokenStoredFormIsNoEdits() {
        for (bad in listOf(null, "", "  ", "{", "[]", "{\"l\":5}", "{\"l\":{\"qwerty\":[]}}", "{\"l\":{\"qwerty\":{\"e\":{\"o\":5}}}}", "garbage")) assertTrue(PopupEdits.parse(bad).isEmpty(), "value: $bad")
        // a key whose entry list is missing is skipped, the others are kept
        val p = PopupEdits.parse("{\"v\":1,\"l\":{\"qwerty\":{\"e\":{},\"a\":{\"o\":[\"@\"]}}}}")
        assertNull(p.edit("qwerty", "e")); assertEquals(listOf("@"), p.edit("qwerty", "a")!!.order)
    }

    @Test fun oversizeStoredMenusAreCut() {
        val raw = "{\"v\":1,\"l\":{\"qwerty\":{\"e\":{\"o\":[" + (1..100).joinToString(",") { "\"x$it\"" } + "]}}}}"
        assertEquals(PopupEdits.MAX_ENTRIES, PopupEdits.parse(raw).edit("qwerty", "e")!!.order.size)
    }

    @Test fun anEntryIsTypedExactlyAsWritten() {
        for (text in listOf("€", "ee", "a|b", "\\", "!icon/shift", "!", "\\|", "0x41", "ab,cd", "\$\$\$", "%", "é\u0301", "😀", "x y")) {
            val spec = PopupEdits.literal(text)
            assertEquals(text, KeySpecParser.getLabel(spec), "label of $text")
            assertNull(KeySpecParser.getIconName(spec), "icon of $text")
            val cps = text.codePointCount(0, text.length)
            val code = KeySpecParser.getCode(spec)
            if (cps == 1) assertEquals(text.codePointAt(0), code, "code of $text") else assertEquals(KeyCode.MULTIPLE_CODE_POINTS, code, "code of $text")
            assertEquals(text, PopupEdits.shown(spec))
        }
        assertEquals("ee", PopupEdits.literal("ee"))
        assertEquals("a\\|b", PopupEdits.literal("a|b"))
        assertEquals("\\!icon/x", PopupEdits.literal("!icon/x"))
    }

    @Test fun whatMayBeAnEntry() {
        assertTrue(PopupEdits.valid("€")); assertTrue(PopupEdits.valid("ee")); assertTrue(PopupEdits.valid("x".repeat(PopupEdits.MAX_ENTRY_CHARS)))
        assertFalse(PopupEdits.valid("")); assertFalse(PopupEdits.valid("x".repeat(PopupEdits.MAX_ENTRY_CHARS + 1))); assertFalse(PopupEdits.valid("a\nb"))
    }

    @Test fun anIconEntryIsShownByItsName() {
        assertEquals("[shift_key]", PopupEdits.shown("!icon/shift_key|!code/key_shift"))
    }

    @Test fun theKeyboardSeesTheEditsOfTheStoredValueOnly() {
        val s = PopupEdits.with(PopupEdits.EMPTY, "swiftkey", "e", PopupEdits.diff(default, listOf("€")))
        assertNull(PopupEdits.editOf("swiftkey", "e"))
        val stamp0 = PopupEdits.stamp()
        PopupEdits.publish(PopupEdits.render(s))
        assertNotEquals(stamp0, PopupEdits.stamp()) // the keyboard cache is keyed by this
        assertEquals(listOf("€"), PopupEdits.editedMenu(PopupEdits.editOf("swiftkey", "e")!!, default.toTypedArray()).toList())
        assertNull(PopupEdits.editOf("qwerty", "e")) // another layout: no edit
        assertNull(PopupEdits.editOf("swiftkey", "a"))
        PopupEdits.withPlain { assertNull(PopupEdits.editOf("swiftkey", "e")); assertTrue(PopupEdits.isPlain()) } // asked for the defaults
        assertFalse(PopupEdits.isPlain())
        PopupEdits.publish(null)
        assertEquals(0, PopupEdits.stamp())
        assertNull(PopupEdits.editOf("swiftkey", "e"))
    }
}
