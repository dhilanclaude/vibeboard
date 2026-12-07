// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.fixmsg

/** The text of an editor as read now: [text] (the whole field, or the region the keyboard chose), the selection in it, and where [text] starts in the field ([base]). */
class FieldSnapshot(val text: String, val selStart: Int, val selEnd: Int, val base: Int = 0)

/**
 * What the fix action needs from the app's text field. Offsets are in the coordinates of the snapshot [read] returned (the editor adds the base itself).
 * The Android implementation sits on the input connection; tests use a fake that can misbehave.
 */
interface FieldEditor {
    /** the field's text now, null if the editor does not answer or the text cannot be read completely */
    fun read(): FieldSnapshot?
    fun finishComposing()
    fun beginBatch()
    fun endBatch()
    /** replaces [start] until [end] by [text]; false if the editor refused */
    fun replace(start: Int, end: Int, text: String): Boolean
    /**
     * A correction the user should see was made: [newText] now starts at [offset] (in the coordinates of the text after all the replacements), [oldText] was there.
     * Called once per applied change after the edit was verified; the Android editor passes it on as InputConnection.commitCorrection, which makes a text field flash the word.
     * It changes no text.
     */
    fun correction(offset: Int, oldText: String, newText: String) {}
    fun select(start: Int, end: Int): Boolean
}

/** One replacement in the coordinates of the text before it is applied: ascending, never overlapping. [flash]: tell the editor about the correction when it is applied (see [FieldEditor.correction]). */
class Replacement(val start: Int, val end: Int, val text: String, val flash: Boolean = false)

/**
 * A change that was applied, remembered in memory only: where it was in the text as it was ([origStart], [origEnd], [typed]) and where it is in the text as it was after Apply
 * ([newStart], [newEnd], [proposed]). The list is ordered by position; [id] is its index. Undoing single changes (the review of the applied changes) uses it.
 */
class AppliedChange(val id: Int, val group: Int, val typed: String, val proposed: String, val origStart: Int, val origEnd: Int, val newStart: Int, val newEnd: Int)

object FixField {
    const val MAX_CHARS = 2000

    /** the text with [reps] applied */
    fun applyTo(text: String, reps: List<Replacement>): String {
        val b = StringBuilder(text.length + 16)
        var at = 0
        for (r in reps.sortedBy { it.start }) { b.append(text, at, r.start); b.append(r.text); at = r.end }
        b.append(text, at, text.length)
        return b.toString()
    }

    /** the proposals as replacements (the text of a split or a join is the proposal's); each is announced to the editor as a correction when applied */
    fun replacements(accepted: List<Proposal>): List<Replacement> = accepted.sortedBy { it.start }.map { Replacement(it.start, it.end, it.proposed, flash = true) }

    /** the applied changes with their coordinates before and after */
    fun appliedList(text: String, accepted: List<Proposal>): List<AppliedChange> {
        val out = ArrayList<AppliedChange>()
        var shift = 0
        for ((i, p) in accepted.sortedBy { it.start }.withIndex()) {
            out.add(AppliedChange(i, p.group, text.substring(p.start, p.end), p.proposed, p.start, p.end, p.start + shift, p.start + shift + p.proposed.length))
            shift += p.proposed.length - (p.end - p.start)
        }
        return out
    }

    enum class Outcome { APPLIED, CHANGED_BEFORE, REFUSED, VERIFY_FAILED_RESTORED, VERIFY_FAILED_NOT_RESTORED, UNREADABLE }

    /**
     * Applies [reps] to the field. Steps: the composing text is committed; the field is read again and must still be exactly [before] (else [Outcome.CHANGED_BEFORE],
     * nothing touched); one batch edit replaces from the END of the text to the start (so earlier offsets stay valid); the selection is put back (shifted by the length
     * differences before it); the field is read again and must be exactly the expected text. If anything differs, the original ranges are written back (and as a last
     * resort the whole text) and the field is read again: [Outcome.VERIFY_FAILED_RESTORED] when it holds the original text again, else [Outcome.VERIFY_FAILED_NOT_RESTORED].
     */
    fun apply(editor: FieldEditor, before: FieldSnapshot, reps: List<Replacement>): Outcome {
        if (reps.isEmpty()) return Outcome.APPLIED
        editor.finishComposing()
        val now = editor.read() ?: return Outcome.UNREADABLE
        if (now.text != before.text || now.base != before.base) return Outcome.CHANGED_BEFORE
        val sorted = reps.sortedBy { it.start }
        val expected = applyTo(before.text, sorted)
        var ok = true
        editor.beginBatch()
        try {
            for (r in sorted.asReversed()) { if (!editor.replace(r.start, r.end, r.text)) { ok = false; break } }
            if (ok) {
                fun mapPos(p: Int): Int { var d = 0; for (r in sorted) { if (r.end <= p) d += r.text.length - (r.end - r.start) else break }; return p + d }
                editor.select(mapPos(before.selStart), mapPos(before.selEnd))
            }
        } finally { editor.endBatch() }
        val after = editor.read()
        if (ok && after != null && after.text == expected) {
            // the edit is verified: every correction is announced, with its place in the new text (earlier replacements move the later ones)
            var shift = 0
            for (r in sorted) {
                if (r.flash) editor.correction(r.start + shift, before.text.substring(r.start, r.end), r.text)
                shift += r.text.length - (r.end - r.start)
            }
            return Outcome.APPLIED
        }
        return restore(editor, before, sorted, after)
    }

    private fun restore(editor: FieldEditor, before: FieldSnapshot, sorted: List<Replacement>, after: FieldSnapshot?): Outcome {
        // 1. the original ranges, if the field is what the replacements alone would make
        var shift = 0
        val newPos = ArrayList<IntArray>()
        for (r in sorted) { newPos.add(intArrayOf(r.start + shift, r.start + shift + r.text.length)); shift += r.text.length - (r.end - r.start) }
        val expected = applyTo(before.text, sorted)
        editor.beginBatch()
        try {
            if (after != null && after.text == expected) {
                for (i in sorted.indices.reversed()) editor.replace(newPos[i][0], newPos[i][1], before.text.substring(sorted[i].start, sorted[i].end))
            } else if (after != null) {
                editor.replace(0, after.text.length, before.text)     // the field is in a state we did not make: write the whole original text back
            } else {
                editor.replace(0, before.text.length, before.text)
            }
            editor.select(before.selStart, before.selEnd)
        } finally { editor.endBatch() }
        val again = editor.read()
        return if (again != null && again.text == before.text) Outcome.VERIFY_FAILED_RESTORED else Outcome.VERIFY_FAILED_NOT_RESTORED
    }

    /** where change [c] is in the text now, when the changes in [reverted] have been put back (positions after them shift by the length differences) */
    fun currentStart(applied: List<AppliedChange>, c: AppliedChange, reverted: Set<Int>): Int {
        var d = 0
        for (o in applied) if (o.id in reverted && o.newStart < c.newStart) d += (o.origEnd - o.origStart) - o.proposed.length
        return c.newStart + d
    }

    /**
     * The ids (of [applied], not in [reverted]) whose proposed text is still exactly where it was put: the positions are only safe for these. A change whose place now holds
     * something else (the text was edited before it, or over it) is not in the set.
     */
    fun matching(now: FieldSnapshot, applied: List<AppliedChange>, reverted: Set<Int> = emptySet()): Set<Int> {
        val out = HashSet<Int>()
        for (c in applied) {
            if (c.id in reverted) continue
            val s = currentStart(applied, c, reverted)
            if (s >= 0 && s + c.proposed.length <= now.text.length && now.text.regionMatches(s, c.proposed, 0, c.proposed.length)) out.add(c.id)
        }
        return out
    }

    /**
     * Undo: puts the typed text back for [which] (indices of [applied]; all of them for Undo all). The field is read first and every change to be undone must still hold its
     * proposed text at the place where it was put (text edited elsewhere after the fixes, after the change, is fine; text edited before it, or over it, is not): else
     * [Outcome.CHANGED_BEFORE] and nothing is touched. Then one batch from the end to the start, read again, verify (the safety of [apply]). [reverted]: ids put back earlier.
     */
    fun undo(editor: FieldEditor, applied: List<AppliedChange>, which: Set<Int>, reverted: Set<Int> = emptySet()): Outcome {
        val ids = which.filter { it !in reverted }
        if (ids.isEmpty()) return Outcome.APPLIED
        editor.finishComposing()
        val now = editor.read() ?: return Outcome.UNREADABLE
        val ok = matching(now, applied, reverted)
        if (!ids.all { it in ok }) return Outcome.CHANGED_BEFORE
        val reps = ArrayList<Replacement>()
        for (c in applied.sortedBy { it.newStart }) {
            if (c.id !in ids) continue
            val s = currentStart(applied, c, reverted)
            reps.add(Replacement(s, s + c.proposed.length, c.typed))
        }
        return apply(editor, now, reps)
    }

    /**
     * Undo all: puts back every change that still holds its proposed text where it was put. A change the person edited over (it is struck through in the review) stays as they left it,
     * and does not stop the others. Returns the outcome and the ids that were put back ([Outcome.CHANGED_BEFORE] and none when no change holds any more).
     */
    fun undoAll(editor: FieldEditor, applied: List<AppliedChange>, reverted: Set<Int> = emptySet()): Pair<Outcome, Set<Int>> {
        editor.finishComposing()
        val now = editor.read() ?: return Pair(Outcome.UNREADABLE, emptySet())
        val ids = matching(now, applied, reverted)
        if (ids.isEmpty()) return Pair(Outcome.CHANGED_BEFORE, emptySet())
        return Pair(undo(editor, applied, ids, reverted), ids)
    }

    /**
     * The part of the field the action works on: the selection if there is one, else the whole text if it is at most [max] characters, else the paragraph around the
     * cursor (or a window of [max] characters around it when the paragraph is longer). Returns start and end, or null when there is nothing to work on or the selection is too long.
     */
    private fun continuesWord(c: Char) = c.isLetterOrDigit() || "'’".indexOf(c) >= 0

    /** Whether the region [a] until [b] of [text] cuts a word at its start (first element) or at its end (second): the word goes on just outside the region, so the piece inside is a fragment. */
    fun cutEdges(text: String, a: Int, b: Int): BooleanArray {
        val s = a > 0 && a < text.length && continuesWord(text[a - 1]) && continuesWord(text[a])
        val e = b > 0 && b < text.length && continuesWord(text[b - 1]) && continuesWord(text[b])
        return booleanArrayOf(s, e)
    }

    fun region(text: String, selStart: Int, selEnd: Int, max: Int = MAX_CHARS): IntArray? {
        val a = minOf(selStart, selEnd).coerceIn(0, text.length); val b = maxOf(selStart, selEnd).coerceIn(0, text.length)
        if (b > a) return if (b - a > max) null else intArrayOf(a, b)
        if (text.isBlank()) return null
        if (text.length <= max) return intArrayOf(0, text.length)
        var s = a; while (s > 0 && text[s - 1] != '\n') s--
        var e = a; while (e < text.length && text[e] != '\n') e++
        if (e - s <= max) return if (text.substring(s, e).isBlank()) null else intArrayOf(s, e)
        s = maxOf(s, a - max / 2); e = minOf(e, s + max)
        if (s > 0 && text[s - 1] != ' ') { val sp = text.indexOf(' ', s); if (sp in s until e) s = sp + 1 }
        if (e < text.length && text[e] != ' ') { val sp = text.lastIndexOf(' ', e); if (sp > s) e = sp }
        return intArrayOf(s, e)
    }
}
