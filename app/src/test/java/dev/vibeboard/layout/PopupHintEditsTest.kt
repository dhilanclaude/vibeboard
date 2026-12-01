// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Hint shown on the key" in the stored long-press menu edit ([PopupEdits.Edit.hint], stored as "h"). */
class PopupHintEditsTest {
    @AfterTest fun clean() = PopupEdits.publish(null)

    private val default = listOf("3", "è", "é", "ê", "ë")

    @Test fun aHintChoiceAloneIsAnEditAndLeavesTheMenuAsItIs() {
        val e = PopupEdits.diff(default, default, "é")
        assertNotNull(e)
        assertEquals("é", e.hint)
        assertEquals(default, PopupEdits.apply(default, e))
        assertEquals("é", PopupEdits.hintChoice(e, default.toTypedArray()))
        assertNull(PopupEdits.diff(default, default, null)) // Default and an unchanged menu: nothing to store
    }

    @Test fun noneIsAChoiceAlsoForAnEmptyMenu() {
        val e = PopupEdits.diff(default, default, PopupEdits.HINT_NONE)!!
        assertEquals(PopupEdits.HINT_NONE, PopupEdits.hintChoice(e, default.toTypedArray()))
        val empty = PopupEdits.diff(default, emptyList(), PopupEdits.HINT_NONE)!!
        assertEquals(PopupEdits.HINT_NONE, PopupEdits.hintChoice(empty, emptyArray()))
    }

    @Test fun aHintThatIsNotInTheMenuIsNoChoice() {
        assertNull(PopupEdits.diff(default, default, "x")) // not an entry: Default
        assertNull(PopupEdits.diff(default, default - "é", "é")!!.hint) // the menu loses it as the hint is chosen: dropped
    }

    @Test fun aChosenHintWhoseEntryLeavesTheMenuFallsBackToDefault() {
        val e = PopupEdits.Edit(listOf("3", "è"), emptySet(), setOf("é", "ê", "ë"), "é") // stored before the entry was removed
        assertEquals(listOf("3", "è"), PopupEdits.apply(default, e))
        assertNull(PopupEdits.hintChoice(e, arrayOf("3", "è")))
        // a default entry that goes away with a setting (the digit when the number row is on) takes the choice with it
        val d = PopupEdits.diff(default, default, "3")!!
        assertNull(PopupEdits.hintChoice(d, PopupEdits.apply(listOf("è", "é", "ê", "ë"), d).toTypedArray()))
    }

    @Test fun resetClearsTheHint() {
        var s = PopupEdits.with(PopupEdits.EMPTY, "qwerty", "e", PopupEdits.diff(default, default, "é"))
        s = PopupEdits.with(s, "qwerty", "a", PopupEdits.diff(listOf("à"), listOf("à"), PopupEdits.HINT_NONE))
        assertNull(PopupEdits.with(s, "qwerty", "e", null).edit("qwerty", "e")) // reset of the key
        assertEquals(PopupEdits.HINT_NONE, PopupEdits.with(s, "qwerty", "e", null).edit("qwerty", "a")!!.hint)
        assertTrue(PopupEdits.withoutLayout(s, "qwerty").isEmpty()) // reset of the layout
    }

    @Test fun storedFormRoundTripsTheHint() {
        var s = PopupEdits.with(PopupEdits.EMPTY, "qwerty", "e", PopupEdits.diff(default, listOf("é", "€") + default.drop(1), "€"))
        s = PopupEdits.with(s, "qwerty", "a", PopupEdits.diff(listOf("à"), listOf("à"), PopupEdits.HINT_NONE))
        s = PopupEdits.with(s, "qwerty", "o", PopupEdits.diff(listOf("ò"), listOf("ò", "œ")))
        val raw = PopupEdits.render(s)!!
        val back = PopupEdits.parse(raw)
        assertEquals(s.layouts, back.layouts)
        assertEquals("€", back.edit("qwerty", "e")!!.hint)
        assertEquals("", back.edit("qwerty", "a")!!.hint)
        assertNull(back.edit("qwerty", "o")!!.hint)
        assertEquals(raw, PopupEdits.render(back))
        assertTrue(!raw.contains("\"h\":null") && raw.split("\"h\"").size == 3, raw) // only the two keys with a choice have the field
    }

    @Test fun dataOfVersionOneWithoutTheFieldMeansDefault() {
        val v1 = "{\"v\":1,\"l\":{\"qwerty\":{\"e\":{\"o\":[\"é\",\"€\"],\"a\":[\"€\"],\"r\":[\"è\"]}}}}"
        val e = PopupEdits.parse(v1).edit("qwerty", "e")!!
        assertNull(e.hint)
        assertEquals(listOf("é", "€"), e.order)
        assertEquals(v1, PopupEdits.render(PopupEdits.parse(v1))) // rewriting it adds nothing
        // an older build reads data with the field: it ignores what it does not know (the parser of this build with the field removed)
        val newer = "{\"v\":1,\"l\":{\"qwerty\":{\"e\":{\"o\":[\"é\"],\"h\":\"é\"}}}}"
        assertEquals(listOf("é"), PopupEdits.parse(newer).edit("qwerty", "e")!!.order)
    }

    @Test fun aBrokenHintFieldIsDefault() {
        for (bad in listOf("5", "null", "[\"é\"]", "{}", "true")) {
            val e = PopupEdits.parse("{\"v\":1,\"l\":{\"qwerty\":{\"e\":{\"o\":[\"é\"],\"h\":$bad}}}}").edit("qwerty", "e")
            assertNotNull(e, bad); assertNull(e.hint, bad)
        }
    }
}
