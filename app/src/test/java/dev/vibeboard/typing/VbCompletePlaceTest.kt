// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import kotlin.test.Test
import kotlin.test.assertEquals

/** The pure slot placement of completions ([VbComplete.place]): indexes 2 and 3 only. */
class VbCompletePlaceTest {
    private fun info(w: String, kind: Int) =
        SuggestedWordInfo(w, "", 100, kind, Dictionary.DICTIONARY_USER_TYPED, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
    private fun list(vararg w: String) = w.mapIndexed { i, s -> info(s, if (i == 0) SuggestedWordInfo.KIND_TYPED else SuggestedWordInfo.KIND_CORRECTION) }.toMutableList()
    private fun words(l: List<SuggestedWordInfo>) = l.map { it.word }

    @Test fun noCorrectionTwoSlots() {
        val l = list("tomo", "tomo", "tomb", "tom", "tome")
        assertEquals(listOf("tomorrow", "tomography"), VbComplete.place(l, listOf("tomorrow", "tomography", "tomatoes"), true, false))
        assertEquals(listOf("tomo", "tomo", "tomorrow", "tomography", "tome"), words(l))
        assertEquals(SuggestedWordInfo.KIND_COMPLETION, l[2].kind)
    }

    @Test fun noCorrectionOneSlotKeepsIndex2() {
        val l = list("tomo", "tomo", "tomb", "tom", "tome")
        VbComplete.place(l, listOf("tomorrow", "tomography"), false, false)
        assertEquals(listOf("tomo", "tomo", "tomb", "tomorrow", "tome"), words(l))
    }

    @Test fun oneSlotLeavesTheLeftWordAndTakesTheNextBest() {
        val l = list("tomo", "tomo", "tomb", "tom", "tome")
        assertEquals(listOf("tomorrow"), VbComplete.place(l, listOf("tomb", "tomorrow"), false, false))
        assertEquals(listOf("tomo", "tomo", "tomb", "tomorrow", "tome"), words(l))
    }

    @Test fun aGuardedDecoderAlternativeKeepsTheRightSlot() {
        val l = list("tomo", "tomo", "tomb", "tom", "tome")
        assertEquals(emptyList(), VbComplete.place(l, listOf("tomorrow"), false, false, setOf("tom")))
        assertEquals(listOf("tomo", "tomo", "tomb", "tom", "tome"), words(l))
        assertEquals(listOf("tomorrow"), VbComplete.place(l, listOf("tomorrow"), false, false, setOf("tomb")), "the guard is for the word at index 3 only")
        assertEquals(listOf("tomo", "tomo", "tomb", "tomorrow", "tome"), words(l))
    }

    @Test fun correctionPendingKeepsTheTypedStringAtIndex2() {
        for (two in listOf(true, false)) {
            val l = list("tpmo", "tomo", "tpmo", "tomb", "tom")
            assertEquals(listOf("tomorrow"), VbComplete.place(l, listOf("tomorrow", "tomography"), two, true))
            assertEquals(listOf("tpmo", "tomo", "tpmo", "tomorrow", "tom"), words(l))
        }
    }

    @Test fun indexesZeroAndOneAreNeverChanged() {
        val l = list("tomo", "tomography", "tomb", "tom")
        // the center word is never placed, the typed string neither
        assertEquals(listOf("tomorrow"), VbComplete.place(l, listOf("TOMO", "tomography", "tomorrow"), true, false))
        assertEquals(listOf("tomo", "tomography", "tomorrow", "tom"), words(l))
    }

    @Test fun duplicatesElsewhereAreRemovedIgnoringCase() {
        val l = list("tomo", "tomo", "Tomorrow", "tomb", "tom", "tomorrow")
        VbComplete.place(l, listOf("tomorrow", "tomography"), true, false)
        assertEquals(listOf("tomo", "tomo", "tomorrow", "tomography"), words(l))
        val m = list("tomo", "tomo", "tomb", "tom", "tomorrow")
        VbComplete.place(m, listOf("tomorrow"), true, false)
        assertEquals(listOf("tomo", "tomo", "tomorrow", "tom"), words(m))
    }

    @Test fun shortListsGetNoGapsAndNoPadding() {
        val a = list("tomo")
        assertEquals(emptyList(), VbComplete.place(a, listOf("tomorrow"), true, false)); assertEquals(listOf("tomo"), words(a))
        val b = list("tomo", "tomo")
        assertEquals(listOf("tomorrow", "tomography"), VbComplete.place(b, listOf("tomorrow", "tomography"), true, false))
        assertEquals(listOf("tomo", "tomo", "tomorrow", "tomography"), words(b))
        val c = list("tomo", "tomo")
        assertEquals(listOf("tomorrow"), VbComplete.place(c, listOf("tomorrow"), false, false))   // nothing at the left yet: the first free place
        assertEquals(listOf("tomo", "tomo", "tomorrow"), words(c))
        val d = list("tomo", "tomo", "tomb")
        assertEquals(listOf("tomorrow"), VbComplete.place(d, listOf("tomorrow"), false, false))
        assertEquals(listOf("tomo", "tomo", "tomb", "tomorrow"), words(d))
        val e = list("tomo", "tomo", "tomb")
        assertEquals(listOf("tomorrow", "tomography"), VbComplete.place(e, listOf("tomorrow", "tomography"), true, false))
        assertEquals(listOf("tomo", "tomo", "tomorrow", "tomography"), words(e))
    }

    @Test fun noWordsNoChange() {
        val l = list("tomo", "tomo", "tomb", "tom")
        assertEquals(emptyList(), VbComplete.place(l, emptyList(), true, false))
        assertEquals(listOf("tomo", "tomo", "tomb", "tom"), words(l))
    }
}
