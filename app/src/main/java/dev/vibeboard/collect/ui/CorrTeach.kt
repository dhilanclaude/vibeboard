// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import dev.vibeboard.collect.CorrEntries
import dev.vibeboard.collect.CorrLogStore
import dev.vibeboard.collect.CorrMark
import dev.vibeboard.collect.CorrReview
import dev.vibeboard.collect.TaughtOutcome
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.personal.VbPersonal
import dev.vibeboard.typing.CorrectionRules
import dev.vibeboard.typing.LearnedCorrections

/**
 * The four teaching actions of the review screen and their undo. Each one changes what the correctors use (dev.vibeboard.typing.LearnedCorrections:
 * block list, protected strings, taught pairs; the personal words on request), appends the entry's new mark to the correction log's own file, attaches
 * the corrected outcome to the entry's word event in the numbers-only export (VbCollect.teachEvent) and counts the action (review.*, numbers only).
 * Call on a background thread (VbCollect.corrLogTask). Returns the new mark, or null if nothing could be done.
 */
object CorrTeach {
    /** for tests: the clock of the marks and where they go */
    @Volatile @JvmField var nowForTest: Long? = null

    private fun now() = CorrEntries.minute(nowForTest ?: System.currentTimeMillis())

    private fun save(store: CorrLogStore?, i: CorrReview.Item, m: CorrMark, counter: String): CorrMark? {
        val ok = try { store?.append(m.toJson().toByteArray(Charsets.UTF_8)) ?: false } catch (_: Throwable) { false }
        if (!ok) return null
        VbCollect.teachEvent(i.row.ref, CorrReview.taughtOutcome(i.row, m))
        VbCollect.countOutsideField(counter)
        return m
    }

    private fun base(i: CorrReview.Item) = i.mark ?: CorrMark(i.row.key, start = i.row.startOfSentence)

    /** takes back what the current label did to the correctors (a taught pair, a protected string and the personal word it added) */
    private fun undoLabelEffects(i: CorrReview.Item, m: CorrMark) {
        when (m.label) {
            TaughtOutcome.SHOULD -> m.final?.let { LearnedCorrections.untaught(i.row.typed, it, m.start, m.added) }
            TaughtOutcome.KEEP -> {
                LearnedCorrections.unprotect(i.row.typed)
                if (m.personal) VbPersonal.removeWord(i.row.typed)
            }
        }
    }

    /** (a) "This correction was wrong, never make it": blocks typed -> committed for every corrector */
    fun wrong(store: CorrLogStore?, i: CorrReview.Item): CorrMark? {
        val out = i.row.committed ?: return null
        if (!i.row.corrected) return null
        LearnedCorrections.block(i.row.typed, out)
        return save(store, i, base(i).copy(wrong = true, time = now()), "review.wrong")
    }

    fun undoWrong(store: CorrLogStore?, i: CorrReview.Item): CorrMark? {
        val m = i.mark ?: return null
        i.row.committed?.let { LearnedCorrections.unblock(i.row.typed, it) }
        return save(store, i, m.copy(wrong = false, time = now()), "review.undo_wrong")
    }

    /** (b) "It should have been [word]": a learned pair typed -> word, automatic at once in the entry's position; [word] becomes the entry's final word */
    fun should(store: CorrLogStore?, i: CorrReview.Item, word: String): CorrMark? {
        val w = word.trim()
        if (!CorrectionRules.isWordish(w) || CorrEntries.norm(w) == CorrEntries.norm(i.row.typed)) return null
        val m = base(i)
        undoLabelEffects(i, m)
        val start = i.row.startOfSentence
        val added = LearnedCorrections.teach(i.row.typed, w, start)
        if (added < 0) return null
        return save(store, i, m.copy(label = TaughtOutcome.SHOULD, final = w, start = start, added = added, personal = false, time = now()), "review.should")
    }

    /** (c) "Keep this word as typed": no corrector changes the typed string any more; [addToWords] it also becomes a known personal word */
    fun keep(store: CorrLogStore?, i: CorrReview.Item, addToWords: Boolean): CorrMark? {
        val m = base(i)
        undoLabelEffects(i, m)
        LearnedCorrections.protect(i.row.typed)
        var added = false
        if (addToWords) {
            val done = java.util.concurrent.CountDownLatch(1)
            VbPersonal.addWord(i.row.typed) { added = it; done.countDown() }
            try { done.await(3, java.util.concurrent.TimeUnit.SECONDS) } catch (_: InterruptedException) {}
            if (added) VbCollect.countOutsideField("review.keep_added_word")
        }
        return save(store, i, m.copy(label = TaughtOutcome.KEEP, final = i.row.typed, added = 0.0, personal = added, time = now()), "review.keep")
    }

    /** (d) "The final text was right": confirms the logged final word as the label */
    fun right(store: CorrLogStore?, i: CorrReview.Item): CorrMark? {
        val kept = i.row.kept ?: return null
        val m = base(i)
        undoLabelEffects(i, m)
        return save(store, i, m.copy(label = TaughtOutcome.RIGHT, final = kept, added = 0.0, personal = false, time = now()), "review.right")
    }

    /** takes back (b), (c) or (d) */
    fun undoLabel(store: CorrLogStore?, i: CorrReview.Item): CorrMark? {
        val m = i.mark ?: return null
        if (m.label == TaughtOutcome.NONE) return null
        undoLabelEffects(i, m)
        return save(store, i, m.copy(label = TaughtOutcome.NONE, final = null, added = 0.0, personal = false, time = now()), "review.undo_label")
    }
}
