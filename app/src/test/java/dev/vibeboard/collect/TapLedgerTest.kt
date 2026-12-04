// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The tap ledger (docs/engine-decoder.md, "The tap ledger"): every touch ends in exactly one count, lost touches are told from swipes, and a word's window is read back. Synthetic only. */
class TapLedgerTest {
    private val counts = LinkedHashMap<String, Int>()
    private var now = 1_000L
    private var composing = 0

    @BeforeTest fun setUp() {
        TapLedger.resetForTest()
        counts.clear(); now = 1_000L; composing = 0
        TapLedger.sink = { n -> counts[n] = (counts[n] ?: 0) + 1 }
        TapLedger.clock = { now }
        TapLedger.position = { composing }
        TapLedger.allowed = { true }
    }
    @AfterTest fun tearDown() { TapLedger.resetForTest(); Keep.resetForTest() }

    private fun c(n: String) = counts[n] ?: 0
    private val a = 'a'.code; private val e = 'e'.code; private val space = ' '.code
    private val DELETE = -7

    /** a touch on [key] that the input logic answers with [out] (null: nothing) and ends with [reason] when it did not */
    private fun touch(id: Int, key: Int, out: Int?, reason: Int = TapLedger.UNEXPLAINED, second: Boolean = false, text: Boolean = false) {
        TapLedger.down(id, second); TapLedger.downKey(id, key)
        val prev = TapLedger.enter(id)
        if (out != null) TapLedger.output(out, text)
        TapLedger.leave(prev)
        TapLedger.end(id, reason)
    }

    @Test fun everyTouchEndsInExactlyOneCount() {
        touch(0, a, a)                                  // a letter
        touch(0, DELETE, DELETE)                        // a function key
        touch(0, space, 0, text = true)                 // a text
        touch(1, a, null, TapLedger.NOISE, second = true)
        touch(0, e, null, TapLedger.LONGPRESS)
        touch(0, e, null, TapLedger.SWIPE_WORD)
        touch(0, space, null, TapLedger.SWIPE_KEY)
        assertEquals(7, c("ledger.down")); assertEquals(1, c("ledger.down.second"))
        assertEquals(2, c("ledger.out.char")); assertEquals(1, c("ledger.out.func"))
        val none = TapLedger.REASONS.sumOf { c("ledger.none.$it") }
        assertEquals(4, none)
        assertEquals(c("ledger.down"), c("ledger.out.char") + c("ledger.out.func") + none + c("ledger.unclosed"), "the ledger closes")
        assertEquals(2, c("ledger.lost"), "swipes are no loss: noise and the long press are")
        assertEquals(1, c("ledger.none.noise")); assertEquals(1, c("ledger.none.longpress")); assertEquals(1, c("ledger.none.swipe_word")); assertEquals(1, c("ledger.none.swipe_key"))
    }

    @Test fun anEndIsCountedOnceAndAnUnendedTouchIsCounted() {
        TapLedger.down(0, false); TapLedger.downKey(0, a)
        TapLedger.end(0, TapLedger.GUARD)
        TapLedger.end(0, TapLedger.GUARD)   // a phantom release and the real one: the second finds it closed
        assertEquals(1, c("ledger.none.guard_longpress"))
        TapLedger.down(1, false)
        TapLedger.down(1, false)            // the first never ended
        assertEquals(1, c("ledger.unclosed"))
    }

    @Test fun outputIsAttributedToTheFingerBeingHandled() {
        TapLedger.down(0, false); TapLedger.downKey(0, a)
        TapLedger.down(1, true); TapLedger.downKey(1, e)
        val p = TapLedger.enter(1); TapLedger.output(e, false); TapLedger.leave(p)   // the second finger's event
        TapLedger.end(1, TapLedger.UNEXPLAINED)
        TapLedger.end(0, TapLedger.DISABLED)                                       // the first finger got nothing
        assertEquals(1, c("ledger.out.char")); assertEquals(1, c("ledger.none.disabled")); assertEquals(1, c("ledger.lost"))
    }

    @Test fun outputWithNoFingerIsNobodys() {
        TapLedger.down(0, false); TapLedger.downKey(0, a)
        TapLedger.output(a, false)   // no event of a finger is being handled
        TapLedger.end(0, TapLedger.UNEXPLAINED)
        assertEquals(0, c("ledger.out.char")); assertEquals(1, c("ledger.none.unexplained"))
    }

    @Test fun cancelEndsEveryOpenTouchAsCancelled() {
        TapLedger.down(0, false); TapLedger.downKey(0, a)
        TapLedger.down(1, true); TapLedger.downKey(1, e)
        TapLedger.cancelAll()
        assertEquals(2, c("ledger.none.cancel")); assertEquals(2, c("ledger.lost"))
        TapLedger.cancelAll()
        assertEquals(2, c("ledger.none.cancel"), "nothing open: nothing more")
    }

    @Test fun reasonsComeFromWhatTheTrackerWasIn() {
        fun r(gesture: Boolean = false, keySwipe: Boolean = false, popup: Boolean = false, slide: Boolean = false, noise: Boolean = false, disabled: Boolean = false, guard: Boolean = false, noKey: Boolean = false, keyDisabled: Boolean = false) =
            TapLedger.reasonOf(gesture, keySwipe, popup, slide, noise, disabled, guard, noKey, keyDisabled)
        assertEquals(TapLedger.UNEXPLAINED, r())
        assertEquals(TapLedger.SWIPE_WORD, r(gesture = true, popup = true))
        assertEquals(TapLedger.SWIPE_KEY, r(keySwipe = true))
        assertEquals(TapLedger.LONGPRESS, r(popup = true)); assertEquals(TapLedger.SLIDE, r(popup = true, slide = true))
        assertEquals(TapLedger.NOISE, r(noise = true, disabled = true)); assertEquals(TapLedger.DISABLED, r(disabled = true))
        assertEquals(TapLedger.GUARD, r(guard = true)); assertEquals(TapLedger.NO_KEY, r(noKey = true)); assertEquals(TapLedger.KEY_DISABLED, r(keyDisabled = true))
        assertFalse(TapLedger.isLoss(TapLedger.SWIPE_WORD)); assertFalse(TapLedger.isLoss(TapLedger.SWIPE_KEY)); assertTrue(TapLedger.isLoss(TapLedger.CANCEL))
        assertEquals(TapLedger.REASONS.size, TapLedger.KEY_DISABLED + 1)
    }

    @Test fun theFirstTapOfAFieldIsFollowed() {
        TapLedger.fieldStarted()
        touch(0, a, null, TapLedger.UNEXPLAINED)
        touch(0, e, e)
        assertEquals(1, c("ledger.first.down")); assertEquals(1, c("ledger.first.lost"))
        TapLedger.fieldStarted()
        touch(0, a, a)
        assertEquals(2, c("ledger.first.down")); assertEquals(1, c("ledger.first.lost"))
    }

    @Test fun viewCountsStandApart() {
        TapLedger.viewDown(); TapLedger.viewDown(); TapLedger.viewNoKeyboard(); TapLedger.viewPopupOtherFinger()
        assertEquals(2, c("ledger.view.down")); assertEquals(1, c("ledger.view.no_keyboard")); assertEquals(1, c("ledger.view.popup_other_finger"))
    }

    @Test fun everyCounterNameIsOnTheShareAllowlist() {
        for (n in TapLedger.COUNTER_NAMES) assertTrue(ShareAllowlist.counterAllowed(n), "not on the allowlist: $n")
        assertTrue(TapLedger.COUNTER_NAMES.all { it.length <= 80 })
    }

    // ---- the lost-touch ring and a word's window

    @Test fun aLostTouchOnALetterIsRememberedWithItsPositionAndNothingElseIsKept() {
        composing = 2; now = 1_100L
        touch(0, 'r'.code, null, TapLedger.NOISE)
        composing = 3; now = 1_200L
        touch(0, space, null, TapLedger.NO_KEY)            // not a letter key: not remembered
        touch(0, DELETE, null, TapLedger.DISABLED)          // a function key: not remembered
        now = 1_300L
        touch(0, 'q'.code, null, TapLedger.SWIPE_WORD)       // a swipe is no loss
        val l = TapLedger.lostBetween(1_000L, 2_000L)
        assertEquals(1, l.size)
        assertEquals(2, l[0].pos); assertEquals('r'.code, l[0].key); assertEquals(TapLedger.NOISE, l[0].reason); assertEquals(1_100L, l[0].atMs)
        assertEquals(0, TapLedger.lostBetween(1_100L, 2_000L).size, "the window is open at its start")
        assertEquals(1, TapLedger.lostBetween(1_099L, 1_100L).size, "and closed at its end")
    }

    @Test fun nothingIsRememberedFromAPrivateField() {
        TapLedger.allowed = { false }
        touch(0, 'r'.code, null, TapLedger.NOISE)
        assertEquals(1, c("ledger.lost"), "counted as a number")
        assertEquals(0, TapLedger.lostBetween(0L, 10_000L).size, "but not remembered")
    }

    @Test fun theRingIsBounded() {
        for (i in 1..(TapLedger.LOST_RING + 10)) { now = 1_000L + i; touch(0, a, null, TapLedger.NOISE) }
        val l = TapLedger.lostBetween(0L, 100_000L)
        assertEquals(TapLedger.LOST_RING, l.size)
        assertEquals(1_000L + 11, l.first().atMs, "the oldest went"); assertEquals(1_000L + TapLedger.LOST_RING + 10, l.last().atMs)
    }

    @Test fun theWindowStartsAtTheLastCharacterThatIsNoLetter() {
        now = 500L; val p = TapLedger.enter(0); TapLedger.down(0, false); TapLedger.output(space, false); TapLedger.leave(p); TapLedger.end(0, 0)
        assertEquals(500L, TapLedger.windowStartMs())
        now = 600L; TapLedger.down(0, false); val q = TapLedger.enter(0); TapLedger.output(a, false); TapLedger.leave(q); TapLedger.end(0, 0)
        assertEquals(500L, TapLedger.windowStartMs(), "a letter does not move it")
        now = 700L; TapLedger.down(0, false); val r = TapLedger.enter(0); TapLedger.output(DELETE, false); TapLedger.leave(r); TapLedger.end(0, 0)
        assertEquals(500L, TapLedger.windowStartMs(), "nor does a function key")
        now = 800L; TapLedger.down(0, false); val s = TapLedger.enter(0); TapLedger.output('.'.code, false); TapLedger.leave(s); TapLedger.end(0, 0)
        assertEquals(800L, TapLedger.windowStartMs())
    }

    @Test fun missingLetterIndexAndLetter() {
        assertEquals(Pair(1, 'h'.code), TapLedger.missingLetter("te", "the"), "t, then the missing h: index 1")
        assertEquals(Pair(1, 'a'.code), TapLedger.missingLetter("cts", "cats"))
        assertEquals(Pair(0, 't'.code), TapLedger.missingLetter("he", "the"), "the first letter")
        assertEquals(Pair(3, 'e'.code), TapLedger.missingLetter("thes", "thees"), "a doubled letter has two readings: the first index that differs")
        assertEquals(Pair(2, 'e'.code), TapLedger.missingLetter("Th", "THe"), "case is ignored, the end of the word")
        assertNull(TapLedger.missingLetter("cat", "cat")); assertNull(TapLedger.missingLetter("cat", "cart ")); assertNull(TapLedger.missingLetter("cat", "cut")); assertNull(TapLedger.missingLetter("cat", "chart"))
        assertNull(TapLedger.missingLetter("ct", "c't"), "an apostrophe is not a letter")
    }

    @Test fun summarizeTellsPositionLetterAndReason() {
        fun l(pos: Int, key: Char, reason: Int, at: Long = 1_100L) = TapLedger.Lost(at, pos, key.code, reason)
        // the word "cats" typed "cts": the missing letter is "a" at index 1
        val miss = TapLedger.missingLetter("cts", "cats")
        assertEquals(listOf(0, -1, -1, 0), TapLedger.summarize(emptyList(), null).toList(), "no lost touch, not a missing-letter fix")
        assertEquals(listOf(0, 0, 0, 0), TapLedger.summarize(emptyList(), miss).toList(), "a missing letter and nothing lost: the finger's")
        assertEquals(listOf(1, 1, 1, TapLedger.NOISE + 1), TapLedger.summarize(listOf(l(1, 'a', TapLedger.NOISE)), miss).toList(), "that letter at that position")
        assertEquals(listOf(1, 2, 0, TapLedger.GUARD + 1), TapLedger.summarize(listOf(l(2, 'x', TapLedger.GUARD)), miss).toList(), "one position off, another letter")
        assertEquals(listOf(1, 2, 1, TapLedger.LONGPRESS + 1), TapLedger.summarize(listOf(l(0, 'a', TapLedger.LONGPRESS)), miss).toList(), "that letter, one position off")
        assertEquals(listOf(1, 0, 1, TapLedger.GUARD + 1), TapLedger.summarize(listOf(l(5, 'a', TapLedger.GUARD)), miss).toList(), "that letter, far from the position: the letter alone")
        assertEquals(listOf(3, 1, 1, TapLedger.NO_KEY + 1), TapLedger.summarize(listOf(l(1, 'q', TapLedger.NOISE), l(1, 'a', TapLedger.NO_KEY), l(5, 'z', TapLedger.GUARD), l(7, 'z', TapLedger.GUARD)), miss).toList(), "four lost: capped at 3, the best match wins the reason")
        assertEquals(listOf(3, -1, -1, TapLedger.GUARD + 1), TapLedger.summarize(List(5) { l(1, 'a', TapLedger.GUARD) }, null).toList(), "the count is capped at 3; not a missing-letter fix: no position")
    }

    @Test fun countWordCountsTheBaseRateAndTheFixes() {
        TapLedger.countWord(false, false, null)                                    // no window known: nothing
        assertEquals(0, c("ledger.words"))
        TapLedger.countWord(false, false, intArrayOf(0, -1, -1, 0))                // a kept word, nothing lost
        TapLedger.countWord(false, false, intArrayOf(1, -1, -1, 2))                // a kept word with a lost touch
        TapLedger.countWord(true, true, intArrayOf(1, 1, 1, 2))                    // a missing letter, lost touch at its position and letter
        TapLedger.countWord(true, true, intArrayOf(0, 0, 0, 0))                    // a missing letter, none lost
        TapLedger.countWord(true, true, intArrayOf(1, 0, 0, 3))                    // a missing letter, one lost elsewhere
        TapLedger.countWord(true, false, intArrayOf(1, -1, -1, 3))                 // another kind of fix with a lost touch
        assertEquals(6, c("ledger.words")); assertEquals(4, c("ledger.words.lost_in_word"))
        assertEquals(3, c("ledger.fix.missing")); assertEquals(2, c("ledger.fix.missing.lost_in_word")); assertEquals(1, c("ledger.fix.missing.lost_near")); assertEquals(1, c("ledger.fix.missing.lost_same_letter"))
        assertEquals(1, c("ledger.fix.other")); assertEquals(1, c("ledger.fix.other.lost_in_word"))
    }
}
