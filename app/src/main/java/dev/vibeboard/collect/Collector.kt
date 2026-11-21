// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

/** Which of the data sets are being gathered (mirrors the vb_collect_* preferences). */
class CollectConfig {
    @Volatile var touch = true
    @Volatile var tuning = true
    @Volatile var tapSample = true
}

enum class CommitSource {
    /** the composing word was committed by a separator, an autocorrection or the end of input */
    TYPED,
    /** a suggestion was picked from the strip while the typed letters were composing */
    PICK,
    /** a suggestion was picked with nothing composing (next-word prediction) */
    PREDICTION,
}

/**
 * Word lifecycle: buffers the taps of each word, and turns them into statistics once the word is final. Contains no
 * Android code; the hooks in HeliBoard translate its events into these calls (all on the main thread).
 *
 * Events: [startField], [endField], [keyboardHidden], [userMovedCursor], [onIdleCheck]; taps: [onTap], [eventDone];
 * composing: [letterTyped], [backspaceComposing], [composingCleared], [composingRestarted], [onCommit],
 * [autocorrectUndone], [committedTextDeleted]; and counters via [countOnly].
 *
 * A word is final when two further words have been committed, the field is left, the keyboard is hidden, the user moves
 * the cursor, or 30 s pass without activity. Words typed in excluded fields are only counted by privacy class.
 */
class Collector(
    val store: StatsStore,
    val tuning: TuningLog,
    val config: CollectConfig,
    private val now: () -> Long,
    private val epochDay: () -> Long,
) {
    /** The original taps of a committed word that was re-opened for editing (autocorrect revert, recorrection). */
    private class Orig(
        val taps: List<Tap>, val word: String, val source: CommitSource, val autocorrected: Boolean, val undone: Boolean,
        val tuningId: Long, val outcome: TuningOutcome?,
    )

    private class Replacement(val deleted: Tap, val new: Tap, val index: Int)

    /** The composing word. entries has one element per composing character (null: not from a tap). */
    private class Buf {
        val entries = ArrayList<Tap?>()
        var positionsKnown = true // entries correspond 1:1 to the composing characters
        var tainted = false // some character did not come from a tap and there are no original taps to rely on
        val deleted = ArrayList<Pair<Tap, Int>>()
        val replacements = ArrayList<Replacement>()
        var orig: Orig? = null
        var typedLetters = 0
    }

    private class Pending(
        val entries: List<Tap?>, val positionsKnown: Boolean, val word: String, val source: CommitSource,
        val autocorrected: Boolean, val orig: Orig?, val replacements: List<Replacement>, val day: Long,
        val tuningId: Long, val outcome: TuningOutcome?,
    ) {
        var later = 0
        var dirty = false
        val taps: List<Tap> get() = entries.filterNotNull()
    }

    var fieldClass = FieldClass.NORMAL; private set
    /** false in excluded fields: every event is ignored (and only words are counted by privacy class) */
    val active get() = fieldClass.collected
    val collectingTaps get() = active && config.touch

    private val linker = TapLinker()
    private var inbox: Tap? = null
    private var buf: Buf? = null
    private val pending = ArrayList<Pending>()
    private var lastActivity = 0L
    private var currentTuningId = 0L
    private var currentOutcomeDraft: TuningOutcome? = null

    val pendingWords get() = pending.size

    private fun week() = IsoWeek.of(epochDay())

    // ---- field lifecycle

    fun startField(cls: FieldClass) {
        flush()
        fieldClass = cls
        linker.reset(); inbox = null; buf = null
    }

    fun endField() { flush(); inbox = null }
    fun keyboardHidden() { flush() }
    fun userMovedCursor() { flush() }

    /** Called by a timer: finalises everything after 30 s without activity. */
    fun onIdleCheck() {
        if (now() - lastActivity >= IDLE_MS && (pending.isNotEmpty() || buf != null)) flush()
    }

    /** Finalises all pending words and drops the composing buffer. */
    fun flush() {
        discardBuf()
        while (pending.isNotEmpty()) finalize(pending.removeAt(0))
        inbox = null
    }

    // ---- taps

    /** A key press on the alphabet layout. [Tap.upMs] must be set (or left unset if unknown). */
    fun onTap(tap: Tap) {
        if (!collectingTaps) return
        lastActivity = now()
        linker.link(tap)
        val w = week()
        store.addTapObservation(tap, w)
        inbox = tap
        when {
            Keys.isLetter(tap.code) -> store.count(w, Counter.CHARS)
            tap.code == Keys.OTHER -> store.count(w, Counter.OTHER_KEY_TAPS)
            else -> {
                store.addSpecialTap(tap, w)
                if (tap.code == Keys.BACKSPACE) store.count(w, Counter.BACKSPACES)
            }
        }
    }

    /** Called when the keyboard has finished handling one key event, so a tap cannot be matched with a later event. */
    fun eventDone() { inbox = null }

    /** Counts something that is not a tap record (popup long-press, key repeat, swipe, tap outside the alphabet layout). */
    fun countOnly(name: String) {
        if (!collectingTaps) return
        store.count(week(), name)
    }

    // ---- composing text

    /** A character was added to the composing word. */
    fun letterTyped(code: Int) {
        if (!collectingTaps) return
        lastActivity = now()
        val b = buf ?: Buf().also { buf = it }
        val t = inbox?.takeIf { it.code == Keys.fold(code) }
        inbox = null
        if (b.orig != null && !b.positionsKnown) {
            // re-opened word without usable positions: only keep new taps, nothing else is tracked
            if (t != null) { b.entries.add(t); b.typedLetters++ }
            return
        }
        if (t == null) b.tainted = true
        val index = b.entries.size
        b.entries.add(t)
        b.typedLetters++
        if (t != null && b.positionsKnown) {
            val di = b.deleted.indexOfLast { d -> d.second == index && b.replacements.none { it.deleted === d.first } }
            if (di >= 0) b.replacements.add(Replacement(b.deleted[di].first, t, index))
        }
    }

    /** The last character of the composing word was deleted. */
    fun backspaceComposing() {
        if (!collectingTaps) return
        lastActivity = now()
        val b = buf ?: return
        if (b.entries.isEmpty()) return
        val index = b.entries.size - 1
        val t = b.entries.removeAt(index)
        if (t != null && b.positionsKnown) b.deleted.add(t to index)
        if (b.entries.isEmpty() && b.orig == null) buf = null
    }

    /** The composing word was cleared without a commit (reset, cancelled). */
    fun composingCleared() { discardBuf() }

    /**
     * HeliBoard re-opened [word] (text that is already in the field) as the composing word: backspacing into it or
     * touching it. If it is one of the pending words, its original taps are kept for fix-retype labelling.
     */
    fun composingRestarted(word: CharSequence) {
        if (!collectingTaps) return
        lastActivity = now()
        val letters = Aligner.letters(word)
        buf?.let { b ->
            // after an autocorrection revert the typed word is already open for editing: keep it
            if (b.orig != null && b.positionsKnown && b.entries.mapNotNull { it?.code }.filter { Keys.isLetter(it) }.toIntArray().contentEquals(letters)) return
        }
        discardBuf()
        val i = pending.indexOfLast { !it.dirty && Aligner.letters(it.word).contentEquals(letters) }
        if (i < 0) { buf = Buf().also { it.tainted = true; it.positionsKnown = false }; return }
        val p = pending.removeAt(i)
        val b = Buf()
        // the composing text is the committed text; the entries are the typed taps only if they are that text
        val known = p.orig == null && p.positionsKnown && !p.autocorrected && p.source == CommitSource.TYPED
        b.positionsKnown = known
        if (known) b.entries.addAll(p.entries)
        b.orig = Orig(p.taps, p.word, p.source, p.autocorrected, false, p.tuningId, p.outcome)
        buf = b
        // a pending word that had been re-opened before keeps its own original labelling chance
        p.orig?.let { finalizeOrig(it) }
    }

    /** HeliBoard reverted the last autocorrection: the typed word is composing again. */
    fun autocorrectUndone() {
        if (!collectingTaps) return
        lastActivity = now()
        val w = week()
        store.count(w, Counter.AC_UNDONE)
        discardBuf()
        val i = pending.indexOfLast { it.autocorrected }
        if (i < 0 || i != pending.size - 1) { buf = Buf().also { it.tainted = true; it.positionsKnown = false }; return }
        val p = pending.removeAt(i)
        if (p.orig != null) { finalize(p); buf = Buf().also { it.tainted = true; it.positionsKnown = false }; return }
        val b = Buf()
        b.entries.addAll(p.entries) // the text is what was typed again
        b.typedLetters = p.entries.size
        b.orig = Orig(p.taps, p.word, p.source, true, true, p.tuningId, p.outcome)
        buf = b
    }

    /**
     * Text of an already committed word was deleted character by character without re-opening it as composing text:
     * its labels can no longer be trusted. Call for deletions of letters outside the composing word only.
     */
    fun committedTextDeleted() {
        if (!collectingTaps || buf != null) return
        pending.lastOrNull()?.dirty = true
    }

    // ---- commits

    /** Index of the suggestions event of the word currently shown (0 none); taken by the next [onCommit]. */
    fun setCurrentSuggestionEvent(eventId: Long) { currentTuningId = eventId }

    /**
     * A word was committed. [finalText] is the word now in the field (without the separator). [pickSlot] is the strip slot of
     * a picked suggestion. [outcome] describes the word boundary for the tuning log (null: no log entry).
     */
    fun onCommit(finalText: CharSequence, source: CommitSource, autocorrected: Boolean, pickSlot: Int = -1, outcome: TuningOutcome? = null) {
        if (!active) {
            store.count(week(), Counter.skipped(fieldClass))
            return
        }
        lastActivity = now()
        val w = week()
        val b = buf; buf = null
        val tid = currentTuningId; currentTuningId = 0
        val oc = outcome
        if (autocorrected) store.count(w, Counter.AC_FIRED)
        if (source == CommitSource.PICK && config.touch) {
            if (pickSlot >= 0) store.count(w, Counter.pickSlot(pickSlot))
            store.count(w, Counter.pickLetters(b?.typedLetters ?: 0))
        } else if (source == CommitSource.PREDICTION && config.touch) store.count(w, Counter.PICK_PREDICTION)

        advanceWindow() // older pending words see one more committed word
        val hasWord = b != null && (b.entries.isNotEmpty() || b.orig != null) && config.touch
        if (!hasWord) {
            b?.orig?.let { finalizeOrig(it) }
            endTuning(tid, oc, false, false)
            return
        }
        if (b!!.tainted && b.orig == null) {
            store.count(w, Counter.WORDS_UNTRACKED)
            endTuning(tid, oc, false, false)
            return
        }
        pending.add(Pending(ArrayList(b.entries), b.positionsKnown, finalText.toString(), source, autocorrected, b.orig,
            ArrayList(b.replacements), epochDay(), tid, oc))
    }

    private fun advanceWindow() {
        for (p in pending) p.later++
        while (pending.isNotEmpty() && pending[0].later >= 2) finalize(pending.removeAt(0))
    }

    // ---- finalising

    private fun discardBuf() {
        val b = buf ?: return
        buf = null
        b.orig?.let { finalizeOrig(it) }
    }

    private fun endTuning(id: Long, outcome: TuningOutcome?, undone: Boolean, fixedLater: Boolean) {
        if (id == 0L) return
        if (outcome == null || !config.tuning) tuning.discard(id)
        else tuning.finish(id, outcome.copy(undone = undone, fixedLater = fixedLater))
    }

    /** An original word whose re-opened buffer was dropped: label as it was originally (or not at all if it was undone). */
    private fun finalizeOrig(o: Orig) {
        val w = week()
        if (!config.touch) { endTuning(o.tuningId, o.outcome, o.undone, false); return }
        // a reverted autocorrection is evidence in itself: the typed letters are what the user meant
        val r = if (o.undone) Labeller.undone(o.taps) else labelOriginal(o)
        store.addWord(r, w, config.tapSample)
        endTuning(o.tuningId, o.outcome, o.undone, false)
    }

    private fun labelOriginal(o: Orig): LabelResult = when (o.source) {
        CommitSource.PICK -> Labeller.picked(o.taps, o.word)
        else -> Labeller.typed(o.taps, o.word, o.autocorrected)
    }

    private fun finalize(p: Pending) {
        val w = IsoWeek.of(p.day)
        val sample = config.tapSample
        if (!config.touch) {
            p.orig?.let { endTuning(it.tuningId, it.outcome, it.undone, false) }
            endTuning(p.tuningId, p.outcome, false, false)
            return
        }
        if (p.dirty) {
            store.count(w, Counter.WORDS_EDITED)
            p.orig?.let { endTuning(it.tuningId, it.outcome, it.undone, false) }
            endTuning(p.tuningId, p.outcome, false, false)
            return
        }
        val o = p.orig
        var fixed = false
        val r: LabelResult
        if (o == null) {
            r = labelOriginalOf(p)
        } else {
            val wl = Aligner.letters(p.word)
            val origTyped = IntArray(o.taps.size) { o.taps[it].code }
            val origWord = Aligner.letters(o.word)
            r = when {
                o.undone && wl.contentEquals(origTyped) -> Labeller.undone(o.taps)
                wl.contentEquals(origWord) -> labelOriginal(o)
                else -> { fixed = true; Labeller.fixRetype(o.taps, p.word) }
            }
            if (fixed && o.autocorrected) store.count(w, Counter.AC_FIXED_RETYPE)
            endTuning(o.tuningId, o.outcome, o.undone, fixed)
        }
        store.addWord(r, w, sample)
        addMidWordFixes(p, w, sample)
        endTuning(p.tuningId, p.outcome, false, false)
    }

    private fun labelOriginalOf(p: Pending) = when (p.source) {
        CommitSource.PICK -> Labeller.picked(p.taps, p.word)
        else -> Labeller.typed(p.taps, p.word, p.autocorrected)
    }

    /** Gold (c): backspaced letter replaced by a different neighbouring key, confirmed by the final word. */
    private fun addMidWordFixes(p: Pending, week: Int, sample: Boolean) {
        if (p.replacements.isEmpty() || !p.positionsKnown) return
        val cps = p.word.codePoints().toArray()
        if (cps.size != p.entries.size) return // positions cannot be trusted
        val labels = ArrayList<TapLabel>()
        for (rep in p.replacements) {
            if (Keys.fold(cps[rep.index]) != rep.new.code) continue
            val pos = when { cps.size == 1 || rep.index == 0 -> PosClass.FIRST; rep.index == cps.size - 1 -> PosClass.LAST; else -> PosClass.INNER }
            Labeller.replacement(rep.deleted, rep.new.code, cps.size, pos)?.let { labels.add(it) }
        }
        if (labels.isEmpty()) return
        store.addLabelled(labels, Tier.GOLD, week, sample)
        store.count(week, Counter.MIDWORD_FIX, labels.size.toLong())
    }

    companion object { const val IDLE_MS = 30_000L }
}
