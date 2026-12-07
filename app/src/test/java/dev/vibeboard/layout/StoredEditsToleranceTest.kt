// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** stored long-press menu edits, key letters and function keys: what a stored value does that the person did not mean. */
class StoredEditsToleranceTest {
    @AfterTest fun clean() { PopupEdits.publish(null) }

    /** Only a hint is chosen for a key: the menu order is not the person's, so a later change of the default menu order (Popup key order, a language) must still show. */
    @Test fun aHintOnlyEditDoesNotPinTheMenuOrder() {
        val before = listOf("a1", "a2", "a3")
        val edit = PopupEdits.diff(before, before, hint = "a2")!!   // the person only picked "a2" as the hint
        val after = listOf("a3", "a2", "a1")                        // the default order changes under it
        assertEquals(after, PopupEdits.apply(after, edit), "a hint-only edit pinned the old order ${PopupEdits.apply(after, edit)}")
    }

    /** one broken entry in the stored text must not lose the valid edits next to it */
    @Test fun oneBrokenKeyDoesNotLoseTheOthers() {
        val raw = "{\"v\":1,\"l\":{\"qwerty\":{\"a\":{\"o\":[\"x\",\"y\"],\"a\":[\"x\"]},\"b\":{\"o\":[[1]]}}}}"
        assertTrue(PopupEdits.parse(raw).edit("qwerty", "a") != null, "the valid edit of key a was dropped with the broken one of key b")
    }

    @Test fun fnOneBrokenKeyDoesNotLoseTheOthers() {
        val raw = "{\"v\":1,\"k\":{\"delete\":{\"t\":\"D\"},\"emoji\":{\"t\":[1]}}}"
        assertTrue(FnKeys.parse(raw).edit("delete") != null, "the valid edit of Backspace was dropped with the broken one of emoji")
    }
}
