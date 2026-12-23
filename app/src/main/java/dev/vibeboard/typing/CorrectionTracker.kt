// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * Follows the words committed in the current field for a short while and tells what each one finally became (see [LearnedCorrections]).
 * RAM only; one field at a time; owned by the main thread.
 *
 * What it can observe reliably, from InputLogic's hooks:
 * - a commit of a typed word ([onCommit]): the typed string, the committed word, whether it was a pick from the strip, the word the keyboard was
 *   about to correct to (for a tap on the typed string before Space), the position (sentence start or not) and the text in front of it;
 * - a committed word re-opened by Backspace or a tap ([onResume]), with the text in front of it: it is one of ours only if that text is the same;
 * - the composing word finished in place by moving the cursor away ([onFinishComposing]);
 * - Backspace right after an automatic correction ([onRevert]): the typed string comes back.
 *
 * A word's occurrence ends ([finish]) when it is older than [WINDOW_MS] and not open, when more than [MAX_ENTRIES] newer words came, or when the
 * field ends. Its final word is the last one committed at its place after a re-opening; then [sink] gets one [Outcome].
 */
class CorrectionTracker(private val sink: (Outcome) -> Unit, private val now: () -> Long,
                        /** which path each hook took, for numbers-only counters (no text) */ private val note: (String) -> Unit = {}) {
    enum class Origin { TYPED, AUTO, PICK, COMPLETION }

    /**
     * One finished occurrence: [typed] was typed at [pos] (CorrectionModel.START / MID) and ended as [outcome]. [create]: the user changed it to
     * [outcome] themselves (a pick instead of the typed string, or re-opening and editing, picking or retyping it) and [outcome] is a small edit of it.
     * [undoOf]: the user restored the typed string over this automatic correction.
     */
    class Outcome(val typed: String, val outcome: String, val pos: Int, val create: Boolean, val undoOf: String?,
                  /** how the change was seen: "pick", "reopen", "retype" or "revert" (numbers-only counters) */ val via: String = "")

    private class Entry(
        val typed: String, val committed: String, val origin: Origin, val pos: Int, val time: Long,
        /** the text in front of the word, at most [CONTEXT] characters; [full]: there was more text before it */
        val context: String, val full: Boolean,
        /** the keyboard was going to correct the typed string to this, and the user tapped the typed string instead */
        val restoredFrom: String?,
    ) {
        /** the word at this place after a re-opening ("" deleted), null if never re-opened */
        var final: String? = null
            set(v) { field = v; if (origin == Origin.AUTO && v != null && CorrectionRules.norm(v) == CorrectionRules.norm(typed)) undone = true }
        /** the user put the typed string back over the automatic correction: whatever the word becomes after that is the user's own choice, the same correction too */
        var undone = false
        /** the re-opened word was finished in place (cursor moved away) */
        var closed = false
        var via = ""
        val current get() = final ?: committed
    }

    private val entries = ArrayList<Entry>() // oldest first
    private var open: Entry? = null
    /** a word was re-opened that is not one of ours: its next commit is not a new typed word */
    private var openUntracked = false

    val size get() = entries.size

    fun onCommit(typed: String, committed: String, pick: Boolean, wouldCorrectTo: String?, pos: Int, textBefore: (Int) -> CharSequence?,
                 textAfter: (Int) -> CharSequence? = { null }) {
        expire()
        val o = open
        if (o != null || openUntracked) {
            open = null
            val untracked = openUntracked
            openUntracked = false
            if (o != null) {
                val before = textBefore(typed.length + CONTEXT + 1)
                if (before != null && atPlace(o, before, typed)) { o.final = committed; o.closed = false; o.via = "reopen"; note("commit_reopened"); return }
                note("commit_elsewhere")
            } else if (untracked) { note("commit_untracked"); return }
        }
        if (!CorrectionRules.isWordish(typed) || committed.isEmpty()) return
        val before = textBefore(typed.length + CONTEXT + 1)?.toString() ?: return
        if (!before.endsWith(typed)) { note("commit_noplace"); return } // the cursor is not at the end of the word: its place cannot be told
        val ctx = before.dropLast(typed.length)
        // Retyped without a re-opening (the word was deleted with Backspace faster than the keyboard re-opens it, or selected and typed over): the latest
        // word stood exactly here and is no longer right after the cursor
        entries.lastOrNull()?.let { last ->
            if (last.current.isNotEmpty() && contextMatches(last, ctx)) {
                val after = textAfter(last.current.length + 1)?.toString()
                if (after != null && !after.trimStart().startsWith(last.current)) { last.final = committed; last.via = "retype"; note("commit_retyped"); return }
            }
        }
        val full = ctx.length > CONTEXT
        val same = CorrectionRules.norm(committed) == CorrectionRules.norm(typed)
        val origin = when {
            same -> Origin.TYPED
            pick -> if (CorrectionRules.isCompletion(typed, committed)) Origin.COMPLETION else Origin.PICK
            dev.vibeboard.typing.VbComplete.isMiddle(typed, committed) -> Origin.COMPLETION   // Space accepted the middle completion (vb_complete_space): not a correction
            else -> Origin.AUTO
        }
        val restored = if (pick && same && wouldCorrectTo != null && CorrectionRules.norm(wouldCorrectTo) != CorrectionRules.norm(typed)) wouldCorrectTo else null
        note("commit_new")
        entries.add(Entry(typed, committed, origin, pos, now(), if (full) ctx.takeLast(CONTEXT) else ctx, full, restored))
        while (entries.size > MAX_ENTRIES) finish(entries.removeAt(0))
    }

    /** whether a word composed with [before] in front of the cursor sits where [e] was: [before] = e's context + the part of [typed] before the cursor */
    private fun atPlace(e: Entry, before: CharSequence, typed: String): Boolean {
        val s = before.toString()
        for (j in typed.length downTo 0) {
            if (!s.endsWith(typed.substring(0, j))) continue
            if (contextMatches(e, s.substring(0, s.length - j))) return true
        }
        return false
    }

    private fun contextMatches(e: Entry, textBeforeWord: String) =
        if (e.full) textBeforeWord.length > e.context.length && textBeforeWord.endsWith(e.context) else textBeforeWord == e.context

    /** [word] (text in the field) was re-opened as the composing word; [textBeforeWord]: the text in front of it (null: unknown) */
    fun onResume(word: String, textBeforeWord: CharSequence?) {
        expire()
        val before = textBeforeWord?.toString()
        val e = if (before == null) null else entries.lastOrNull { it.current == word && contextMatches(it, before) }
        if (e != null && e === open) { note("resume_again"); return } // the same word re-opened again (the keyboard can resume a word twice): it stays open
        // Backspace right after an undo ([onRevert]) went into the word before it was re-opened: what is left of it is still our word
        open?.let { if (e == null && before != null && !it.closed && word.isNotEmpty() && it.current.startsWith(word) && contextMatches(it, before)) { note("resume_part"); return } }
        // another word is re-opened while ours was open and not finished in place: Backspace went on through it, so it was deleted
        open?.let { if (!it.closed) it.final = "" }
        open = null
        openUntracked = false
        if (e != null) { open = e; note("resume_ours") } else { openUntracked = true; note(if (before == null) "resume_nocontext" else "resume_other") }
    }

    /** the composing word was finished where it is (the cursor moved away): [word] is its text, empty if it had been deleted */
    fun onFinishComposing(word: String) {
        val o = open ?: return
        o.final = word; o.via = "reopen"
        o.closed = true
    }

    /** Backspace right after an automatic correction put [typed] back in place of [committed] */
    fun onRevert(typed: String, committed: String) {
        open = null; openUntracked = false
        val e = entries.lastOrNull() ?: return
        // the typed string stands at the cursor again and stays open: a Backspace into it is a change of this word
        if (e.current.isNotEmpty() && committed.startsWith(e.current)) { e.final = typed; e.via = "revert"; open = e; note("revert") }
    }

    /** the field ends: every occurrence is finished */
    fun endField() {
        open = null; openUntracked = false
        val all = ArrayList(entries)
        entries.clear()
        for (e in all) finish(e)
    }

    /** forget everything without learning (learning not allowed here) */
    fun reset() { entries.clear(); open = null; openUntracked = false }

    private fun expire() {
        val t = now()
        while (entries.isNotEmpty()) {
            val e = entries[0]
            if (e === open || t - e.time <= WINDOW_MS) break
            entries.removeAt(0)
            finish(e)
        }
    }

    private fun finish(e: Entry) {
        if (e === open) open = null
        val f = e.current
        if (f.isEmpty() || e.origin == Origin.COMPLETION) return // deleted, or a completion: says nothing
        val norm = CorrectionRules::norm
        val x = e.typed
        val changedByUser = e.origin == Origin.PICK || e.undone || (e.final != null && norm(e.final!!) != norm(e.committed))
        when {
            norm(f) == norm(x) -> {
                // what was typed stays: against every pair of x, strongly against a correction the user undid
                val undone = e.restoredFrom ?: e.committed.takeIf { norm(it) != norm(x) }
                sink(Outcome(x, x, e.pos, false, undone))
            }
            changedByUser -> if (CorrectionRules.isSmallEdit(x, f)) sink(Outcome(x, f, e.pos, true, null, if (e.origin == Origin.PICK) "pick" else e.via)) // otherwise a rephrase: says nothing
            else -> sink(Outcome(x, f, e.pos, false, null)) // an automatic correction that was kept
        }
    }

    companion object {
        const val WINDOW_MS = 120_000L
        const val MAX_ENTRIES = 16
        const val CONTEXT = 24
    }
}
