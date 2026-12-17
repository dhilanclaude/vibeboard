// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

/** Which of the data sets are being gathered (mirrors the vb_collect_* preferences). */
class CollectConfig {
    @Volatile var touch = true
    @Volatile var tuning = true
    /** the setting itself (with the quiet switch [tuning] is false but a word still gets a number so that the model gets its context request, see VbCollect.onSuggestions) */
    @Volatile var tuningPref = true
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

/** A Backspace tap of the composing word that may have been a missed letter: it deleted the letter typed by [deleted], which stood at [pos] (docs/engine-decoder.md, "A Backspace tap read as a missed letter"). */
class BkspCand(val pos: Int, val deleted: Tap, val bksp: Tap)

/**
 * What the missed-letter reading said about the decision of a word (memory only, never stored): the typed string [typed] (lower case), the qualifying
 * Backspace taps given ([considered]) and searched ([inReach]), the best reading with a Backspace tap as a letter [hyp] (null: none) and its [lead] over the
 * typed string (nats), whether it [wins] the decision, and whether it was [live] (the setting on) or only in shadow. Counted at the commit ([Collector.onCommit]).
 */
class BkspNote(val typed: String, val hyp: String?, val wins: Boolean, val live: Boolean, val considered: Int = 1, val inReach: Int = 1, val lead: Double = Double.NEGATIVE_INFINITY)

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
        /** the key-target shadow: the taps are the whole composing state of each tap ([keyClean]) and what the hook captured at the commit */
        val keyClean: Boolean = false, val keyCtx: Any? = null,
        /** the scorecard: which corrector changed the word ([CorrKind]) */
        val corrKind: Int = CorrKind.NONE,
        /** the missed-letter reading of the word (memory only), see [BkspNote] */
        val bksp: BkspNote? = null,
        /** its rows of the Backspace log ([BkspLog]), whose outcome is filled in when the word is final */
        val bkspRows: List<IntArray>? = null,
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
        /** a re-opened word whose text was changed: it must not be labeled as it was committed */
        var edited = false
        /** Backspace presses that deleted a letter of this word (memory only; docs/engine-decoder.md, "A Backspace tap read as a missed letter") */
        val bksp = ArrayList<BkspEv>()
        /** the last change of the word was a deletion */
        var lastWasBksp = false
    }

    /** One Backspace press that deleted the letter of [deleted] at [index]; [tap]: the Backspace tap once it is known; [single]: one press, no repeat, not one of a run of deletions */
    private class BkspEv(val deleted: Tap, val index: Int) { var tap: Tap? = null; var single = true }

    private class Pending(
        val entries: List<Tap?>, val positionsKnown: Boolean, val word: String, val source: CommitSource,
        val autocorrected: Boolean, val orig: Orig?, val replacements: List<Replacement>, val day: Long,
        val tuningId: Long, val outcome: TuningOutcome?,
        /** a word without tracked taps whose tuning-log event is kept open for the same window (late language-model results attach to it) */
        val tuningOnly: Boolean = false,
        /** the Space tap that committed the word, if one did (it can turn out to have been aimed at a letter of the word) */
        val sep: Tap? = null,
        /** see [Orig.keyClean] */
        val keyClean: Boolean = false, val keyCtx: Any? = null,
        /** see [Orig.corrKind] */
        val corrKind: Int = CorrKind.NONE,
    ) {
        var later = 0
        var dirty = false
        /** letters of the word that are still in the field (-1: not known yet, all of them) */
        var lettersLeft = -1
        /** the missed-letter reading of the word at its commit (memory only), see [BkspNote] */
        var bksp: BkspNote? = null
        /** the word's rows of the Backspace log ([BkspLog]) */
        var bkspRows: List<IntArray>? = null
        val taps: List<Tap> get() = entries.filterNotNull()
    }

    var fieldClass = FieldClass.NORMAL; private set
    /** the always-incognito switch was turned on in the open field (see [setSuspended]) */
    @Volatile var suspended = false; private set
    /** false in excluded fields and while incognito is on: nothing is kept (only words are counted by privacy class, outside private fields) */
    val active get() = fieldClass.collected && !suspended
    val collectingTaps get() = active && config.touch
    /** the typing machinery runs in the field ([FieldClass.machinery]): the composing word's taps are followed in memory for it, also where nothing is kept */
    val seeing get() = fieldClass.machinery
    val seeingTaps get() = seeing && config.touch
    /** nothing may be kept from the open field, yet the machinery may run there ([Keep]): private fields, and every field while incognito is on, and a password field (where the machinery does not run either) */
    val keepsNothing get() = !active && (seeing || suspended || fieldClass == FieldClass.PASSWORD)
    /**
     * THE helper of the per-field "learn key positions here" switch ([FieldLearn]): the field's taps teach the touch model although nothing else is kept from it (a field
     * that is not collected from, with the switch of its class on). Everything below that learns from taps in such a field asks this one property; the statistics are written
     * touch-only ([StatsStore.addWord] and the others with `touchOnly`), through [Keep.allowedTouch] and, for individual taps, [Keep.allowedSamples] (never in a password field).
     */
    val learnsTaps get() = config.touch && !active && FieldLearn.positionsHere()
    /** [learnsTaps] in a field where the machinery runs (private fields): its taps are labeled through the composing word, in memory, as in any field; no password field */
    private val learnsByWord get() = learnsTaps && seeing
    /** the touch hooks hand taps to the collector in this field: [seeingTaps] (the machinery follows them) or [learnsTaps] (a field with no composing word: they teach the touch model only) */
    val tapsWanted get() = seeingTaps || learnsTaps

    private val linker = TapLinker()
    /** the near-edge log (see [NearEdge]); the edge setting active now comes from the engine */
    private val nearEdge = NearEdge(store) { dev.vibeboard.engine.HitEngine.spaceMode.index }
    /** what the key prior did, as counters (see [PriorWatch]) */
    private val priorWatch = PriorWatch { w, name -> store.count(w, name) }
    /** the key-target shadow (see [KeyTargetTally]); null: off (tests, and before the runtime sets it) */
    @Volatile var keyTargets: KeyTargetHook? = null
    /** bumped by [reset]: counts of a word that was in flight when the data was erased (or incognito switched on) are dropped */
    @Volatile private var generation = 0
    private var inbox: Tap? = null
    private var buf: Buf? = null
        set(v) { field = v; publish() }
    private val pending = ArrayList<Pending>()
    private var lastActivity = 0L
    private var currentTuningId = 0L
    /** the most recent commit: what it was, and the pending word it produced (null if none, e.g. an untracked word) */
    private var lastCommit: Pending? = null
    private var lastCommitAuto = false
    /** the scorecard: which corrector made the last commit's correction ([CorrKind]) */
    private var lastCommitKind = CorrKind.NONE
    /** the scorecard's arm of the open field ([Arm]); set by the runtime when a field starts */
    @Volatile var arm = 0
    /** what the Backspace being handled did so far ([BsKind]; -1: no Backspace open); counted at [eventDone] */
    private var bsOpen = -1
    /** letters of a composing word whose text is still being deleted (held backspace): they do not belong to the pending words */
    private var composingLettersLeft = 0
    /** the missed-letter reading of the decision about to be committed (set by the live decoder; read and cleared at the commit; memory only) */
    @Volatile var bkspNote: BkspNote? = null
    /** the missed-letter reading: letters the current Backspace press deleted, and whether a press (not a repeat) is open */
    private var bkspPressDeleted = 0
    private var bkspPressOpen = false

    val pendingWords get() = pending.size

    private fun week() = IsoWeek.of(epochDay())

    // ---- field lifecycle

    fun startField(cls: FieldClass) {
        leaveField()
        fieldClass = cls
        if (cls != FieldClass.NORMAL) FieldLearn.set(false, false) // closed until the runtime sets the switches of the field's class (Keep.setField, right after this)
        publish()
        linker.reset(); inbox = null; buf = null
    }

    fun endField() { leaveField(); inbox = null }

    /** the open field ends: its pending words become statistics, or, in a field where nothing is kept, everything held for it is dropped */
    private fun leaveField() { if (keepsNothing && !learnsTaps) reset() else flush() }

    /**
     * Incognito was switched on (or off) in the open field: from this moment on nothing is collected, and what is held in memory for the open
     * word and the pending ones is dropped without becoming statistics (the user declared the field private; the words typed before the switch
     * are not labeled afterwards). Switched off: the taps followed while it was on are dropped too, so they never become a collected word.
     * Main thread, like the taps.
     */
    fun setSuspended(on: Boolean) {
        if (on == suspended) return
        suspended = on
        reset()
        publish()
    }

    /** The word being composed stays: the input method still holds it and commits it when the input ends. */
    fun keyboardHidden() { finalizePending() }
    fun userMovedCursor() { finalizePending() }

    /**
     * Called by a timer: finalizes the pending words after 30 s without activity. Returns the milliseconds after which to
     * call again (there was activity since, words are still waiting), or 0 if there is nothing left to wait for.
     */
    fun onIdleCheck(): Long {
        if (pending.isEmpty()) return 0
        val left = IDLE_MS - (now() - lastActivity)
        if (left > 0) return left + 100
        finalizePending()
        return 0
    }

    private fun finalizePending() {
        while (pending.isNotEmpty()) finalize(pending.removeAt(0))
        lastCommit = null
    }

    /** Finalizes all pending words and drops the composing buffer. */
    fun flush() {
        closeBackspace()
        discardBuf()
        nearEdge.flush()
        priorWatch.flush()
        finalizePending()
        inbox = null
    }

    /** Forgets everything in memory without turning it into statistics (the user erased the data). */
    fun reset() {
        swipeBatch.clear()
        generation++
        buf = null; pending.clear(); inbox = null; lastCommit = null; currentTuningId = 0; nearEdge.clear(); priorWatch.clear(); bsOpen = -1
        linker.reset()
    }

    // ---- taps

    /** A key press on the alphabet layout. [Tap.upMs] must be set (or left unset if unknown). */
    fun onTap(tap: Tap) {
        if (!seeingTaps) {
            // a field with no composing word (password, e-mail, address ...): when its positions switch is on the tap teaches the touch model by the key it registered on, in
            // aggregates only; it is not followed, linked, posture-read, sampled, logged or counted
            if (learnsTaps && !tap.assistive) store.addKeyTapped(tap, week())
            return
        }
        if (tap.assistive) { countAssistiveTap(tap); return }   // taps of explore by touch (TalkBack) are exactly centered: counted, never followed, linked, labeled or learned from
        // Backspace sent at the touch-down (vb_backspace_on_press): its tap comes at the release, after the deletion it belongs to
        if (tap.code == Keys.BACKSPACE) buf?.bksp?.lastOrNull()?.let { if (it.tap == null && tap.downMs >= it.deleted.downMs) { it.tap = tap; publish() } }
        val t0 = Cpu.begin()
        if (!collectingTaps) { // a private field: the tap is followed for the composing word only, nothing is counted (the posture moves in memory only)
            linker.link(tap); postureTap(tap, null, 0); inbox = tap; Cpu.end(Cpu.Stage.TAP_LINK, t0)
            if (learnsByWord) { // positions switch on: its histograms now, a key that is no letter by itself; letters get their cell when their word is labeled ([onCommit])
                val w = week()
                store.addTapObservation(tap, w, true)
                if (!Keys.isAlignable(tap.code) && tap.code != Keys.OTHER) {
                    if (!tap.engineGained) store.addSpecialTap(tap, w, config.tapSample, true)
                    else if (config.tapSample) store.addSpaceSampleOnly(tap, w, true)
                }
            }
            return
        }
        closeBackspace()   // the scorecard: a Backspace still waiting for the keyboard to re-open a word is decided by the next key
        lastActivity = now()
        linker.link(tap)
        Cpu.end(Cpu.Stage.TAP_LINK, t0)
        val w = week()
        postureTap(tap, store, w)   // the posture posterior at this tap (docs/engine-decoder.md, "Posture")
        val quiet = Quiet.on   // measuring-only work below is skipped with "Only what typing needs"
        val t1 = Cpu.begin()
        if (!quiet) {
            store.addTapObservation(tap, w)
            nearEdge.onTap(tap, w)
            priorWatch.onTap(tap, w)
            NumRowShadow.onTap(tap, store, w)   // "Let the keyboard choose": the number row decided the other way too, only while the chooser looks
            PunctShadow.onTap(tap, store, w)   // shadow counters of the comma and period odds (numbers only; docs section 135): a few comparisons here, the rest on its own thread
            MarkShadow.onTap(tap, store, w)   // counters of the mark guard (numbers only; docs "The mark guard")
        }
        inbox = tap
        Cpu.end(Cpu.Stage.TAP_COLLECT, t1)
        val t2 = Cpu.begin()
        when {
            Keys.isAlignable(tap.code) -> { store.count(w, Counter.CHARS); if (!quiet) store.count(w, Scorecard.name(arm, "taps")) }
            tap.code == Keys.OTHER -> store.count(w, Counter.OTHER_KEY_TAPS)
            else -> {
                if (!tap.engineGained) store.addSpecialTap(tap, w, config.tapSample)
                else if (config.tapSample) store.addSpaceSampleOnly(tap, w) // a Space the stock edge would have called a letter: a row of the Space sample, no cell
                if (tap.code == Keys.BACKSPACE) store.count(w, Counter.BACKSPACES)
            }
        }
        Cpu.end(Cpu.Stage.TOUCH_LEARN, t2)
    }

    /** a tap made with explore by touch: only the counters (numbers) count it; no tap observation, no link to the word, no posture, no shadow, no sample row */
    private fun countAssistiveTap(tap: Tap) {
        if (!collectingTaps) return
        val w = week()
        store.count(w, "touch.assistive_taps")
        when {
            Keys.isAlignable(tap.code) -> store.count(w, Counter.CHARS)
            tap.code == Keys.OTHER -> store.count(w, Counter.OTHER_KEY_TAPS)
            tap.code == Keys.BACKSPACE -> store.count(w, Counter.BACKSPACES)
        }
    }

    /** the posture posterior: needed for the text while the posture setting (or its test override) is on, else measuring only, and not computed at all with the quiet switch */
    private fun postureTap(tap: Tap, st: StatsStore?, w: Int) {
        val live = VbPosture.live || VbPosture.forced != null || VbPosture.forcedUnknown
        if (!live && Quiet.on) return
        val t = Cpu.begin()
        VbPosture.onTap(tap, st, w)
        Cpu.end(if (live) Cpu.Stage.POSTURE else Cpu.Stage.POSTURE_SHADOW, t)
    }

    /** Called when the keyboard has finished handling one key event, so a tap cannot be matched with a later event. */
    fun eventDone() {
        // HeliBoard re-opens the word before the cursor a moment after a Backspace deleted the space after it (a posted message): a Backspace that so far only
        // deleted committed text, or nothing seen, waits for that until the next key
        if (bsOpen != BsKind.NONE && bsOpen != BsKind.COMMITTED) closeBackspace()
        inbox = null; publish()
    }

    // ---- the scorecard (see [Scorecard]): same gating as the taps

    /** counts [metric] for the arm of the open field */
    fun countArm(metric: String, by: Long = 1) {
        if (!collectingTaps || by <= 0 || Quiet.on) return
        store.count(week(), Scorecard.name(arm, metric), by)
    }

    /**
     * A Backspace press starts ([repeat]: a key repeat of a held Backspace). What it did is collected from the hooks it calls ([bsSaw]) and counted
     * when the keyboard has finished with it: `bs.<letter|reopen|word|restore|committed|other>`, and `bs.held` for every repeat.
     */
    fun backspaceKey(repeat: Boolean) {
        if (seeingTaps) {
            // the missed-letter reading: a held Backspace is never a missed letter; a new press may delete one letter
            if (repeat) { buf?.bksp?.lastOrNull()?.single = false; bkspPressOpen = false } else { bkspPressDeleted = 0; bkspPressOpen = true }
        }
        if (!collectingTaps) return
        closeBackspace()
        if (repeat) { countArm("bs.held"); return }
        bsOpen = BsKind.NONE
    }

    private fun bsSaw(kind: Int) { if (bsOpen >= 0 && kind > bsOpen) bsOpen = kind }

    private fun closeBackspace() {
        val k = bsOpen
        if (k < 0) return
        bsOpen = -1
        countArm("bs." + BsKind.name(k))
    }

    /** labeled taps of a final word: letter taps with a label, and of those the ones where the key that registered was not the one aimed at (a wrong letter shown) */
    private fun countLabels(labels: List<TapLabel>) {
        var n = 0L; var wrong = 0L
        for (l in labels) {
            if (!Keys.isAlignable(l.tap.code)) continue
            n++
            if (l.target != l.tap.code) wrong++
        }
        countArm("taps_labelled", n); countArm("taps_wrong", wrong)
    }

    /** Counts something that is not a tap record (popup long-press, key repeat, swipe, tap outside the alphabet layout). */
    /** kept swipes not yet stored, per (profile, week): in memory only, written once they number [dev.vibeboard.swipe.SwipeFitStore.BATCH] (now 1: at once) */
    private val swipeBatch = HashMap<SwipeSumKey, DoubleArray>()

    /** The sums of one kept swipe on the keyboard [g] (same gating as the taps); stored once [dev.vibeboard.swipe.SwipeFitStore.BATCH] have come together (now at once). */
    fun swipeKept(g: KeyGeometry, sums: DoubleArray) {
        if (!collectingTaps) return
        val k = SwipeSumKey(store.profileId(g), week())
        val b = swipeBatch.getOrPut(k) { DoubleArray(sums.size) }
        for (i in sums.indices) b[i] += sums[i]
        if (b[dev.vibeboard.engine.swipe.SwipeSums.N] >= dev.vibeboard.swipe.SwipeFitStore.BATCH) { store.addSwipeSums(k.profile, k.week, b); swipeBatch.remove(k) }
    }

    /** One swiped word's row of numbers ([dev.vibeboard.swipe.SwipeLog]), same gating as the taps. */
    fun swipeLogRow(row: IntArray) {
        if (!collectingTaps) return
        store.addSwipeLog(row)
    }

    /** tests: kept swipes waiting for their batch */
    fun swipeBatchSize(): Int = swipeBatch.values.sumOf { it[dev.vibeboard.engine.swipe.SwipeSums.N].toInt() }

    fun countOnly(name: String, by: Long = 1) {
        if (!collectingTaps || by <= 0) return
        store.count(week(), name, by)
    }

    /**
     * A health counter (HealthLog: crashes, load-guard trips, cold starts; a number about the app, never about a field or text), `health.NAME` of this week.
     * Needs only the collection switch (config.touch): it is not made from anything typed, so no field state matters. Names are the closed list of HealthLog.NAMES.
     */
    fun countHealth(name: String, by: Long = 1) {
        if (!config.touch || by <= 0 || name !in HealthLog.NAMES) return
        store.countHealth(week(), "health.$name", by)
    }

    /**
     * An exit counter (ExitLog: how an earlier process of this app ended, by versionCode; numbers only), `exit.REASON.vNNN...` in the week of the exit. Like a health
     * counter it is made from nothing typed (so no field state matters) and needs only the collection switch. The names are the closed shape of [ExitLog.isKey].
     */
    fun countExit(week: Int, key: String, by: Long = 1) {
        if (!config.touch || by <= 0 || !ExitLog.isKey(key)) return
        store.countHealth(week, key, by)
    }

    /** A count made outside any field (the review screen of the correction log): with collection switched on, whatever field was open last. */
    fun countOutsideField(name: String) {
        if (!config.touch) return
        store.count(week(), name)
    }

    // ---- composing text

    /** A character was added to the composing word. */
    fun letterTyped(code: Int) {
        if (!seeingTaps) return
        composingLettersLeft = 0
        lastActivity = now()
        val b = buf ?: Buf().also { buf = it }
        val t = inbox?.takeIf { it.code == Keys.fold(code) }
        inbox = null
        b.lastWasBksp = false
        if (b.orig != null) b.edited = true
        if (b.orig != null && !b.positionsKnown) {
            // re-opened word without usable positions: only keep new taps, nothing else is tracked
            if (t != null) { b.entries.add(t); b.typedLetters++ }
        publish()
            return
        }
        if (t == null && code != HYPHEN) b.tainted = true // a hyphen (long press, symbols page) is a visible word boundary, not a lost tap (section "Hyphens")
        val index = b.entries.size
        b.entries.add(t)
        b.typedLetters++
        if (t != null && b.positionsKnown) {
            val di = b.deleted.indexOfLast { d -> d.second == index && b.replacements.none { it.deleted === d.first } }
            if (di >= 0) b.replacements.add(Replacement(b.deleted[di].first, t, index))
        }
        publish()
    }

    /** The last character of the composing word was deleted. */
    fun backspaceComposing() {
        if (!seeingTaps) return
        bsSaw(BsKind.LETTER)
        lastActivity = now()
        val b = buf ?: return
        if (b.orig != null) b.edited = true
        if (b.entries.isEmpty()) return
        val index = b.entries.size - 1
        val t = b.entries.removeAt(index)
        if (t != null && b.positionsKnown) b.deleted.add(t to index)
        // a Backspace that may have been a missed letter: one press deleting one letter of a word typed here, not one of a run of deletions
        bkspPressDeleted++
        val run = b.lastWasBksp || bkspPressDeleted > 1
        if (run) b.bksp.lastOrNull()?.single = false
        if (t != null) {
            val ev = BkspEv(t, index)
            if (run || !b.positionsKnown || b.orig != null || !bkspPressOpen) ev.single = false
            inbox?.takeIf { it.code == Keys.BACKSPACE }?.let { ev.tap = it }   // Backspace sent at the release: its tap came first
            b.bksp.add(ev)
            if (b.bksp.size > 8) b.bksp.removeAt(0)
        }
        b.lastWasBksp = true
        if (b.entries.isEmpty() && b.orig == null) buf = null
        publish()
    }

    /** The composing word was cleared without a commit (reset, canceled). */
    fun composingCleared() { discardBuf() }

    /**
     * HeliBoard re-opened [word] (text that is already in the field) as the composing word: backspacing into it or
     * touching it. If it is one of the pending words, its original taps are kept for fix-retype labeling.
     */
    fun composingRestarted(word: CharSequence) {
        if (!seeingTaps) return
        bsSaw(BsKind.REOPEN)
        composingLettersLeft = 0
        lastActivity = now()
        val letters = Aligner.letters(word)
        buf?.let { b ->
            // after an autocorrection revert the typed word is already open for editing: keep it
            if (b.orig != null && b.positionsKnown && b.entries.mapNotNull { it?.code }.filter { Keys.isAlignable(it) }.toIntArray().contentEquals(letters)) return
            // the same re-opened word resumed again, unchanged (the editor's cursor report after the resume does this on a phone): keep its original
            // taps, or a restore that follows would be lost (the original would be finished as kept)
            if (b.orig != null && !b.edited && Aligner.letters(b.orig!!.word).contentEquals(letters)) return
        }
        discardBuf()
        val i = pending.indexOfLast { !it.dirty && !it.tuningOnly && Aligner.letters(it.word).contentEquals(letters) }
        if (i < 0) { buf = Buf().also { it.tainted = true; it.positionsKnown = false }; return }
        val p = pending.removeAt(i)
        val immediate = p === lastCommit // nothing happened since the word was committed: the user deleted its Space at once
        if (p === lastCommit) lastCommit = null
        val b = Buf()
        // the composing text is the committed text; the entries are the typed taps only if they are that text
        val known = p.orig == null && p.positionsKnown && !p.autocorrected && p.source == CommitSource.TYPED
        b.positionsKnown = known
        b.typedLetters = p.taps.size
        if (known) b.entries.addAll(p.entries)
        // the Space that ended the word was deleted right away: whatever letter is typed in its place replaces that tap
        if (known && immediate && p.sep != null) b.deleted.add(p.sep to p.entries.size)
        b.orig = Orig(p.taps, p.word, p.source, p.autocorrected, false, p.tuningId, p.outcome, p.keyClean, p.keyCtx, p.corrKind, p.bksp, p.bkspRows)
        buf = b
        // a pending word that had been re-opened before keeps its own original labeling chance
        p.orig?.let { finalizeOrig(it) }
    }

    /**
     * HeliBoard reverted the last commit (backspace right after an autocorrection; picked suggestions cannot be reverted): the
     * typed word is composing again. Only the very last commit can be reverted, so the word is
     * taken from the pending list only if it is that commit.
     */
    fun lastCommitReverted() {
        if (!seeingTaps) return
        bsSaw(BsKind.RESTORE)
        lastActivity = now()
        val w = week()
        if (lastCommitAuto) { store.count(w, Counter.AC_UNDONE); countArm("restored." + CorrKind.name(lastCommitKind)) }
        discardBuf()
        val p = lastCommit
        lastCommit = null
        if (p == null || pending.lastOrNull() !== p || p.orig != null || !p.positionsKnown || p.dirty) {
            // the word is not available with certain positions: whatever is typed next cannot be labeled
            if (p != null && pending.remove(p)) finalize(p)
            buf = Buf().also { it.tainted = true; it.positionsKnown = false }
            return
        }
        pending.remove(p)
        val b = Buf()
        b.entries.addAll(p.entries) // the text is what was typed again
        b.typedLetters = p.entries.size
        b.orig = Orig(p.taps, p.word, p.source, p.autocorrected, true, p.tuningId, p.outcome, p.keyClean, p.keyCtx, p.corrKind, p.bksp, p.bkspRows)
        buf = b
    }

    /**
     * Text of already committed words is being deleted without re-opening it as composing text (backspace, held backspace, word
     * deletion, selection): the words it belonged to can no longer be trusted. [letters] is how many letters the deleted text has
     * (the default: unknown, all words). The text goes from the end, so it belongs to the newest words first: those are marked,
     * older words stay valid (the one the cursor ends up in is resumed as composing text and keeps its taps).
     */
    fun committedTextDeleted(letters: Int = Int.MAX_VALUE) {
        if (collectingTaps) bsSaw(BsKind.COMMITTED)
        if (!collectingTaps || buf != null || letters <= 0) return
        val own = minOf(composingLettersLeft, letters)
        composingLettersLeft -= own
        var left = letters - own
        for (i in pending.indices.reversed()) {
            if (left <= 0) break
            val p = pending[i]
            if (p.lettersLeft < 0) p.lettersLeft = Aligner.letters(p.word).size
            if (p.lettersLeft == 0) continue // already deleted by earlier steps
            val take = minOf(left, p.lettersLeft)
            p.lettersLeft -= take; left -= take
            p.dirty = true
        }
    }

    /**
     * The composing word is deleted together with its text (word deletion, held backspace): a re-opened word is not what it was
     * when committed any more, so it must not be labeled as such.
     */
    fun composingDeleted(letters: Int = 0) {
        if (!seeingTaps) return
        bsSaw(BsKind.WORD)
        buf?.let { if (it.orig != null) it.edited = true }
        discardBuf(deleted = true)
        composingLettersLeft = letters
    }

    /**
     * The re-opened word was set back to the string that was typed for it ([typed]; dev.vibeboard.typing.WordMemory.continueTyped): its original taps
     * are the composing word's taps again when they spell it, so that the word, continued, is one token of taps.
     */
    fun resumedAsTyped(typed: CharSequence) {
        if (!seeingTaps) return
        val b = buf ?: return
        val o = b.orig ?: return
        val letters = Aligner.letters(typed)
        if (o.taps.isEmpty() || !o.taps.map { it.code }.toIntArray().contentEquals(letters)) return
        b.entries.clear(); b.entries.addAll(o.taps); b.positionsKnown = true; b.tainted = false; b.typedLetters = o.taps.size
        publish()
    }

    /** The token before the composing word, for the join over a stray Space (dev.vibeboard.shadow.StrayJoin): its letter taps, the Space tap that ended it, the text committed for it. */
    class PrevWord(val taps: List<Tap>, val sep: Tap, val word: String)

    /**
     * The newest pending word if the composing word may be its continuation over a stray Space: committed by a Space tap, nothing committed after it, its
     * taps known one per letter (a-z), not re-opened, not touched since. Null otherwise. The caller checks the editor's text at the commit.
     */
    fun previousForJoin(): PrevWord? {
        if (!seeingTaps) return null
        val p = pending.lastOrNull() ?: return null
        val sep = p.sep ?: return null
        if (p.dirty || p.tuningOnly || p.orig != null || !p.positionsKnown || p.later != 0 || p.entries.isEmpty()) return null
        if (p.entries.any { it == null || it.code !in 'a'.code..'z'.code }) return null
        return PrevWord(p.entries.map { it!! }, sep, p.word)
    }

    /** What the suggestion thread may read of the composing word's taps: an immutable snapshot, published by the key thread after each change (no locks). */
    /** [hyphenAt]: for each hyphen of the composing word, the number of letter taps before it (section "Hyphens"); empty: none */
    private class Published(val taps: List<Tap>?, val why: Int, val hyphenAt: IntArray = NO_HYPHENS, /** a word with characters that were not taps on the letter layer (apostrophe from the symbols page, popup letter): one entry per composing character, null where there is no tap (docs section 76); null otherwise */ val entries: List<Tap?>? = null,
                            /** Backspace taps of the word that may have been a missed letter ([composingBksp]) */ val bksp: List<BkspCand> = emptyList())
    private fun entriesCopy(b: Buf): List<Tap?>? = if (b.positionsKnown && b.orig == null) java.util.Collections.unmodifiableList(ArrayList(b.entries)) else null
    @Volatile private var published = Published(null, TapsWhy.NO_TAPS)

    private fun publish() {
        val b = buf
        published = when {
            !seeingTaps || b == null || b.entries.isEmpty() && b.orig == null -> Published(null, TapsWhy.NO_TAPS)
            // a re-opened word into which letters were typed, with every tap known ("hel" re-opened over a stray Space, then "lo"), is one token of
            // taps again: the decoder decides it as one word (docs/engine-decoder.md, section "Stray spaces"); unchanged, it stays the keyboard's
            b.orig != null && !(b.edited && b.positionsKnown && !b.tainted && b.entries.isNotEmpty() && b.entries.all { it != null }) -> Published(null, TapsWhy.RESUMED)
            b.tainted || !b.positionsKnown -> Published(null, TapsWhy.NON_TAP, entries = entriesCopy(b))
            else -> {
                val taps = ArrayList<Tap>(b.entries.size)
                var ok = true
                var hy: ArrayList<Int>? = null
                for (t in b.entries) {
                    // an untainted word has a null entry only for a hyphen (letterTyped); a hyphen tapped on the symbols page has its tap
                    if (t == null || t.code == HYPHEN) { (hy ?: ArrayList<Int>().also { hy = it }).add(taps.size); continue }
                    if (!Keys.isAlignable(t.code)) { ok = false; break }
                    taps.add(t)
                }
                if (ok) Published(java.util.Collections.unmodifiableList(taps), TapsWhy.OK, hy?.toIntArray() ?: NO_HYPHENS, bksp = bkspCands(b)) else Published(null, TapsWhy.NON_TAP, entries = entriesCopy(b))
            }
        }
    }

    /**
     * The letter taps of a composing word typed with hyphens ("non-tech": the taps of n o n t e c h), for the decision side by side (section "Hyphens"):
     * only when the taps spell the letters of [typed] and its hyphens sit where they were typed; null otherwise. [composingTapsWhy] keeps refusing such a
     * word (NON_TAP), so every other user of the taps sees what it saw before.
     */
    fun composingTapsParts(typed: CharSequence): List<Tap>? {
        val p = published
        val taps = p.taps ?: return null
        if (p.hyphenAt.isEmpty()) return null
        if (!taps.map { it.code }.toIntArray().contentEquals(Aligner.letters(typed))) return null
        val at = ArrayList<Int>(); var letters = 0
        for (c in typed) { if (c == '-') at.add(letters) else if (Character.isLetterOrDigit(c)) letters++ }
        return if (at.toIntArray().contentEquals(p.hyphenAt)) taps else null
    }

    /**
     * Read-only, from any thread (the suggestions of a word are computed on the keyboard's handler thread): the taps of the composing word [typed], in
     * order, number-row taps and bottom-row letter taps included, with [TapsWhy.OK]; otherwise null and why not (no taps, a re-opened word, a character
     * that is not a tap such as an apostrophe or popup letter, the taps do not spell [typed]: the snapshot is older or newer than the text).
     */
    fun composingTapsWhy(typed: CharSequence): Pair<List<Tap>?, Int> {
        val p = published
        val taps = p.taps ?: return null to p.why
        if (p.hyphenAt.isNotEmpty()) return null to TapsWhy.NON_TAP // a hyphenated word: see composingTapsParts
        if (!taps.map { it.code }.toIntArray().contentEquals(Aligner.letters(typed))) return null to TapsWhy.MISMATCH
        return taps to TapsWhy.OK
    }

    fun composingTaps(typed: CharSequence): List<Tap>? = composingTapsWhy(typed).first

    /**
     * The Backspace taps of the composing word [typed] that may have been a missed letter (docs/engine-decoder.md, "A Backspace tap read as a missed
     * letter"), oldest first: one press that deleted one letter (no repeat, not one of a run of deletions), its tap known, a letter left before the deleted
     * one, the word's taps before it unchanged and every tap after it typed after the Backspace. Empty when [composingTapsWhy] has no taps for [typed].
     */
    fun composingBksp(typed: CharSequence): List<BkspCand> {
        val p = published
        if (p.bksp.isEmpty() || composingTapsWhy(typed).first !== p.taps) return emptyList()
        return p.bksp
    }

    private fun bkspCands(b: Buf): List<BkspCand> {
        if (b.bksp.isEmpty() || b.orig != null || b.tainted || !b.positionsKnown) return emptyList()
        var out: ArrayList<BkspCand>? = null
        for (ev in b.bksp) {
            val bt = ev.tap ?: continue
            val code = ev.deleted.code
            if (!ev.single || ev.index < 1 || ev.index > b.entries.size || code !in 'a'.code..'z'.code) continue
            if (bt.geometry.profile != ev.deleted.geometry.profile) continue
            var ok = true
            for (j in 0 until b.entries.size) {
                val e = b.entries[j]
                if (e == null) { ok = false; break }
                if (if (j < ev.index) e.downMs >= ev.deleted.downMs else e.downMs <= bt.downMs) { ok = false; break }
            }
            if (ok) (out ?: ArrayList<BkspCand>().also { out = it }).add(BkspCand(ev.index, ev.deleted, bt))
        }
        return out ?: emptyList()
    }

    /**
     * The composing word [typed] whose taps are not all taps on the letter layer (an apostrophe from the symbols page or the period key's popup, a letter chosen in a long-press popup): one
     * entry per character, null where the character was not a tap of its own key. Null for any other word (no taps, a re-opened word, entries that do not match the text). The key prior
     * treats such characters as given ([dev.vibeboard.engine.KeyPriors.givenTaps]); every other reader of the taps still sees [TapsWhy.NON_TAP].
     */
    fun composingEntries(typed: CharSequence): List<Tap?>? {
        val e = published.entries ?: return null
        return if (e.size == Character.codePointCount(typed, 0, typed.length)) e else null
    }

    // ---- commits

    /** Index of the suggestions event of the word currently shown (0 none); taken by the next [onCommit]. */
    fun setCurrentSuggestionEvent(eventId: Long) { currentTuningId = eventId }

    /**
     * A word was committed. [finalText] is the word now in the field (without the separator); [typed] the composing text
     * before the commit (null if unknown). [pickSlot] is the strip slot of a picked suggestion. [outcome] describes the word
     * boundary for the tuning log (null: no log entry).
     */
    fun onCommit(finalText: CharSequence, source: CommitSource, autocorrected: Boolean, pickSlot: Int = -1, outcome: TuningOutcome? = null,
                 typed: CharSequence? = null, corrKind: Int = if (autocorrected) CorrKind.HB else CorrKind.NONE) {
        if (!active) {
            // a password field: not even a count (and the gate is closed there too, [Keep]); the other fields that keep nothing are counted by class, refused by the store where the gate is closed
            if (fieldClass != FieldClass.PASSWORD) store.count(week(), Counter.skipped(if (suspended) FieldClass.INCOGNITO else fieldClass))
            if (!learnsByWord) {
                // a private field: the word's taps were followed for the machinery only; they are dropped with the commit, no pending word is made
                buf = null; currentTuningId = 0; composingLettersLeft = 0; lastCommit = null; lastCommitAuto = false; lastCommitKind = CorrKind.NONE
                return
            }
            // the positions switch is on: the word is labeled like any other, for the touch cells only ([finalize] writes it touch-only: no counter, no log, no shadow)
        }
        lastActivity = now()
        val w = week()
        scoreCommit(finalText, source)
        val b = buf; buf = null
        val tid = if (active) currentTuningId else 0L; currentTuningId = 0
        val oc = outcome
        composingLettersLeft = 0
        // A re-opened autocorrected word that is committed as the string that had been typed is an undone autocorrection (tapping that
        // string in the strip, or Space, which commits it): not a new autocorrection, and it gets gold labels from the typed keys.
        val before = b?.orig
        val typedBefore = before?.taps?.filter { Keys.isAlignable(it.code) }?.map { it.code }?.toIntArray()
        val undoing = config.touch && before != null && !before.undone && before.autocorrected && typedBefore != null &&
            typedBefore.isNotEmpty() && typedBefore.contentEquals(Aligner.letters(finalText))
        val autoNow = autocorrected && !undoing
        val kindNow = if (autoNow) (if (corrKind == CorrKind.NONE) CorrKind.HB else corrKind) else CorrKind.NONE
        lastCommit = null; lastCommitAuto = autoNow; lastCommitKind = kindNow
        if (autoNow) { store.count(w, Counter.AC_FIRED); countArm("corr." + CorrKind.name(kindNow)) }
        if (undoing && before != null) countArm("restored." + CorrKind.name(if (before.corrKind == CorrKind.NONE) CorrKind.HB else before.corrKind))
        if (source == CommitSource.PICK && config.touch) {
            if (pickSlot >= 0) store.count(w, Counter.pickSlot(pickSlot))
            store.count(w, Counter.pickLetters(b?.typedLetters ?: 0))
        } else if (source == CommitSource.PREDICTION && config.touch) store.count(w, Counter.PICK_PREDICTION)

        advanceWindow() // older pending words see one more committed word
        val hasWord = b != null && (b.entries.isNotEmpty() || b.orig != null) && config.touch
        if (!hasWord) {
            b?.orig?.let { finalizeOrig(it) }
            holdTuning(tid, oc, finalText, source)
            return
        }
        // the taps must spell exactly the text that was composing, or the buffer lost track of it (cursor moved inside the
        // word, text changed behind our back): then no label can be trusted. Re-opened words without positions are labeled
        // from their original taps and are exempt.
        val spellsTyped = typed == null || (b!!.orig != null && !b.positionsKnown) ||
            b.entries.filterNotNull().filter { Keys.isAlignable(it.code) }.map { it.code }.toIntArray().contentEquals(Aligner.letters(typed))
        if ((b!!.tainted || !spellsTyped) && b.orig == null) {
            store.count(w, Counter.WORDS_UNTRACKED)
            holdTuning(tid, oc, finalText, source)
            return
        }
        var orig = b.orig
        if (undoing && orig != null) {
            store.count(w, Counter.AC_UNDONE)
            orig = Orig(orig.taps, orig.word, orig.source, true, true, orig.tuningId, orig.outcome, orig.keyClean, orig.keyCtx, orig.corrKind, orig.bksp, orig.bkspRows)
        }
        // Space right after the letters, where a letter tap was deleted: that letter tap was the Space the user meant
        val sep = inbox?.takeIf { it.code == Keys.SPACE }
        val reps = ArrayList<Replacement>(b.replacements)
        if (sep != null && b.positionsKnown && spellsTyped) {
            val at = b.entries.size
            b.deleted.lastOrNull { it.second == at && reps.none { r -> r.deleted === it.first } }?.let { reps.add(Replacement(it.first, sep, at)) }
        }
        // the key-target shadow: every letter's tap is there, so the taps before each one are the composing state it was typed in
        val keyClean = active && orig == null && b.positionsKnown && spellsTyped && !b.tainted && b.entries.isNotEmpty() && b.entries.all { it != null && Keys.isAlignable(it.code) }
        val kt = keyTargets
        val keyCtx = if (keyClean && kt != null && typed != null && !Quiet.on) (try { kt.capture(typed.toString()) } catch (_: Throwable) { null }) else null
        val p = Pending(ArrayList(b.entries), b.positionsKnown && spellsTyped, finalText.toString(), source, autoNow, orig,
            reps, epochDay(), tid, oc, sep = sep, keyClean = keyClean, keyCtx = keyCtx, corrKind = kindNow)
        val bn = bkspNote?.takeIf { typed != null && it.typed == typed.toString().lowercase() }
        bkspNote = null
        if (bn != null) { p.bksp = bn.takeIf { it.hyp != null }; bkspCommitted(bn) }
        // the Backspace log (schema 43): one row of numbers per qualifying Backspace tap of the word
        if (collectingTaps && b != null && !Quiet.on) {
            val cs = bkspCands(b)
            if (cs.isNotEmpty()) p.bkspRows = cs.takeLast(dev.vibeboard.engine.decode.BkspTap.MAX).map { c ->
                BkspLog.row(epochDay().toInt(), BuildMark.versionCode, store.profileId(c.bksp.geometry), c, b.entries.size, b.entries.getOrNull(c.pos), bn) }.onEach { store.addBkspLog(it) }
        }
        pending.add(p)
        lastCommit = p
    }

    /**
     * The scorecard's counts of a commit (collected fields only): `words` (a split by the missing-space repair counts its words), `pred.taken` for a picked
     * prediction, and for a commit made by a key (Space, punctuation) the time from that key's release to the commit, `commit_wait.<0..4>`
     * ([Scorecard.waitBucket]) and `commit_wait_ms` (the sum).
     */
    private fun scoreCommit(finalText: CharSequence, source: CommitSource) {
        if (!collectingTaps || Quiet.on) return
        val words = finalText.split(' ').count { it.isNotEmpty() }
        if (words > 0) countArm("words", words.toLong())
        if (source == CommitSource.PREDICTION) countArm("pred.taken")
        val key = inbox
        if (source == CommitSource.TYPED && key != null && !Keys.isAlignable(key.code) && key.code != Keys.BACKSPACE) {
            val at = if (key.upMs > 0) key.upMs else key.downMs
            val ms = now() - at
            if (at > 0 && ms in 0..10_000) { countArm("commit_wait." + Scorecard.waitBucket(ms)); countArm("commit_wait_ms", ms) }
        }
    }

    /** A word without tracked taps: its tuning-log event stays open like that of any other word, until its window closes. */
    private fun holdTuning(id: Long, outcome: TuningOutcome?, text: CharSequence, source: CommitSource) {
        if (id == 0L) return
        pending.add(Pending(emptyList(), false, text.toString(), source, false, null, emptyList(), epochDay(), id, outcome, tuningOnly = true))
    }

    private fun advanceWindow() {
        for (p in pending) p.later++
        while (pending.isNotEmpty() && pending[0].later >= 2) finalize(pending.removeAt(0))
    }

    // ---- finalizing

    private fun discardBuf(deleted: Boolean = false) {
        val b = buf ?: return
        buf = null
        val o = b.orig ?: return
        if (b.edited) {
            // a re-opened word whose text was changed and never committed again: what is in the field is not that word
            store.count(week(), Counter.WORDS_EDITED)
            countArm("words.edited")
            endTuning(o.tuningId, o.outcome, o.undone, false, how = if (deleted) CorrHow.DELETED else CorrHow.EDITED)
        } else finalizeOrig(o)
    }

    /**
     * [finalWord]: the word that finally stands in the text for this event, null if not known (compared in memory only). [how]: what the user did to the word
     * afterwards, for the debug correction log only ([CorrHow]; AUTO: derived from the flags).
     */
    private fun endTuning(id: Long, outcome: TuningOutcome?, undone: Boolean, fixedLater: Boolean, finalWord: String? = null, how: Int = CorrHow.AUTO) {
        if (id == 0L) return
        if (outcome == null || !config.tuning) tuning.discard(id)
        else tuning.finish(id, outcome.copy(undone = undone, fixedLater = fixedLater), finalWord, how)
    }

    /** correction log: how a re-opened word [o] came to be [p] (AUTO when it is unchanged or its autocorrection was undone: derived from the flags) */
    private fun laterHow(o: Orig, p: Pending): Int = when {
        Aligner.letters(p.word).let { it.contentEquals(Aligner.letters(o.word)) || (o.undone && it.contentEquals(Aligner.letters(origFinal(o)))) } -> CorrHow.AUTO
        p.source == CommitSource.PICK -> CorrHow.PICKED
        else -> CorrHow.RETYPED
    }

    /**
     * The missed-letter reading of a finished word (counters only, docs/engine-decoder.md "A Backspace tap read as a missed letter"): a word with a note that
     * came back and was changed by hand counts `bksp.fix_agreed` when the user's word is the reading's, `bksp.fix_other` otherwise; one restored to its typed
     * string after the reading won counts `bksp.restored`; one that never came back counts `bksp.kept`.
     */
    /**
     * The counters of a committed word whose decision had qualifying Backspace taps (numbers only): `bksp.qualified` (words), `bksp.considered` and
     * `bksp.in_reach` (taps), `bksp.lead.BUCKET` (the best reading's lead over the typed string, [dev.vibeboard.shadow.StrayJoin.leadBucket]),
     * `bksp.would_win` (shadow: the reading would have been committed) or `bksp.won` (setting on: it was).
     */
    private fun bkspCommitted(n: BkspNote) {
        countOnly("bksp.qualified"); countOnly("bksp.considered", n.considered.toLong()); countOnly("bksp.in_reach", n.inReach.toLong())
        if (n.hyp != null) countOnly("bksp.lead." + dev.vibeboard.shadow.StrayJoin.leadBucket(n.lead))
        if (n.wins) countOnly(if (n.live) "bksp.won" else "bksp.would_win")
    }

    private fun bkspSettled(o: Orig?, p: Pending, fixed: Boolean) {
        if (p.bksp != null) countOnly("bksp.kept")
        p.bkspRows?.forEach { it[BkspLog.OUTCOME] = 0 }
        if (o == null) return
        val agreed = o.bksp?.hyp?.let { Aligner.letters(p.word).contentEquals(Aligner.letters(it)) } == true
        val oc = when { fixed -> if (agreed) 1 else 2; o.undone -> 3; else -> 0 }
        if (o.bksp != null) countOnly(when (oc) { 1 -> "bksp.fix_agreed"; 2 -> "bksp.fix_other"; 3 -> "bksp.restored"; else -> "bksp.kept" })
        o.bkspRows?.forEach { it[BkspLog.OUTCOME] = oc }
    }

    /** An original word whose re-opened buffer was dropped: label as it was originally (or not at all if it was undone). */
    private fun finalizeOrig(o: Orig) {
        val w = week()
        if (!config.touch) { endTuning(o.tuningId, o.outcome, o.undone, false, origFinal(o)); return }
        if (o.taps.isEmpty()) { endTuning(o.tuningId, o.outcome, o.undone, false, origFinal(o)); return } // nothing was tapped: nothing to label
        // a reverted autocorrection is evidence in itself: the typed letters are what the user meant
        val r = if (o.undone) Labeller.undone(o.taps) else labelOriginal(o)
        store.addWord(r, w, config.tapSample, !active)
        countLabels(r.labels)
        keyTargetsFor(o.taps, o.keyClean, o.keyCtx, r.labels, null, r.tier, w)
        endTuning(o.tuningId, o.outcome, o.undone, false, origFinal(o))
    }

    /** The word that stands in the text when a re-opened word is dropped as it was: the typed string if its autocorrection had been reverted, else the committed word. */
    private fun origFinal(o: Orig): String =
        if (o.undone) o.taps.filter { Keys.isAlignable(it.code) }.joinToString("") { String(Character.toChars(it.code)) } else o.word

    private fun labelOriginal(o: Orig): LabelResult = when (o.source) {
        CommitSource.PICK -> Labeller.picked(o.taps, o.word)
        else -> Labeller.typed(o.taps, o.word, o.autocorrected)
    }

    private fun finalize(p: Pending) {
        if (p.tuningOnly) { endTuning(p.tuningId, p.outcome, false, false, p.word); return }
        val w = IsoWeek.of(p.day)
        val sample = config.tapSample
        if (!config.touch) {
            p.orig?.let { endTuning(it.tuningId, it.outcome, it.undone, false, p.word, laterHow(it, p)) }
            endTuning(p.tuningId, p.outcome, false, false, p.word)
            return
        }
        if (p.dirty) {
            store.count(w, Counter.WORDS_EDITED)
            countArm("words.edited")
            val how = if (p.lettersLeft == 0) CorrHow.DELETED else CorrHow.EDITED
            p.orig?.let { endTuning(it.tuningId, it.outcome, it.undone, false, how = how) }
            endTuning(p.tuningId, p.outcome, false, false, how = how)
            return
        }
        val o = p.orig
        if (o != null && o.taps.isEmpty() && p.taps.isEmpty()) { // a word that came back without taps (a pick that was resumed again)
            endTuning(o.tuningId, o.outcome, o.undone, false, p.word, laterHow(o, p))
            endTuning(p.tuningId, p.outcome, false, false, p.word)
            return
        }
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
            if (fixed) countArm(if (o.autocorrected) "fix.later_corrected" else "fix.later_typed")
            endTuning(o.tuningId, o.outcome, o.undone, fixed, p.word, if (fixed) laterHow(o, p) else CorrHow.AUTO)
        }
        bkspSettled(o, p, fixed)
        store.addWord(r, w, sample, !active)
        countLabels(r.labels)
        if (o == null) keyTargetsFor(p.taps, p.keyClean, p.keyCtx, r.labels, null, r.tier, w) else keyTargetsFor(o.taps, o.keyClean, o.keyCtx, r.labels, null, r.tier, w)
        addMidWordFixes(p, w, sample, o?.taps, r.labels.map { it.tap })
        endTuning(p.tuningId, p.outcome, false, false, p.word)
    }

    private fun labelOriginalOf(p: Pending) = when (p.source) {
        CommitSource.PICK -> Labeller.picked(p.taps, p.word)
        else -> Labeller.typed(p.taps, p.word, p.autocorrected)
    }

    /** Gold (c): backspaced letter replaced by a different neighboring key, confirmed by the final word. */
    private fun addMidWordFixes(p: Pending, week: Int, sample: Boolean, alreadyLabelled: List<Tap>?, labelledByWord: List<Tap>) {
        if (p.replacements.isEmpty() || !p.positionsKnown) return
        val cps = p.word.codePoints().toArray()
        if (cps.size != p.entries.size) return // positions cannot be trusted
        val labels = ArrayList<TapLabel>()
        /** the key-target shadow: per label, the taps of the word before the replaced tap if they are the state it was typed in (-1: not known) */
        val states = ArrayList<Int>()
        for (rep in p.replacements) {
            if (rep.new.code == Keys.SPACE) { // a letter tap replaced by the Space that ends the word, which is still in the text
                if (rep.index == cps.size && labelledByWord.none { it === rep.deleted }) Labeller.replacement(rep.deleted, Keys.SPACE, cps.size, PosClass.INNER)?.let { labels.add(it); states.add(-1) }
                continue
            }
            if (alreadyLabelled != null && alreadyLabelled.any { it === rep.deleted }) continue // labeled by the retype alignment of the original taps
            if (rep.index >= cps.size || Keys.fold(cps[rep.index]) != rep.new.code) continue
            val pos = when { cps.size == 1 || rep.index == 0 -> PosClass.FIRST; rep.index == cps.size - 1 -> PosClass.LAST; else -> PosClass.INNER }
            Labeller.replacement(rep.deleted, rep.new.code, cps.size, pos)?.let { labels.add(it); states.add(intactBefore(p.taps, rep.index, rep.deleted)) }
        }
        if (labels.isEmpty()) return
        store.addLabelled(labels, Tier.GOLD, week, sample, !active)
        countLabels(labels)
        countArm("fix.midword", labels.size.toLong())
        if (p.keyClean) keyTargetsFor(p.taps, true, p.keyCtx, labels, states.toIntArray(), Tier.GOLD, week)
        store.count(week, Counter.MIDWORD_FIX, labels.size.toLong())
    }

    /**
     * [index] if the first [index] taps of the word are the composing state [deleted] was typed in, else -1: they are if all of them went down before it
     * (a tap among them that is newer was typed after [deleted] was deleted together with what followed it, so the state then was another).
     */
    private fun intactBefore(taps: List<Tap>, index: Int, deleted: Tap): Int {
        if (index > taps.size) return -1
        for (j in 0 until index) if (taps[j].downMs >= deleted.downMs) return -1
        return index
    }

    /** Hands a labeled word to the key-target shadow ([states]: per label, how many of [taps] came before its tap; null: its position in [taps]). Main thread, constant work. */
    private fun keyTargetsFor(taps: List<Tap>, clean: Boolean, ctx: Any?, labels: List<TapLabel>, states: IntArray?, tier: Tier?, week: Int) {
        val h = keyTargets ?: return
        if (!clean || tier == null || labels.isEmpty() || taps.isEmpty()) return
        val st = states ?: IntArray(labels.size) { k -> val t = labels[k].tap; taps.indexOfFirst { it === t } }
        val gen = generation
        try { h.evaluate(KeyTargetJob(taps, labels, st, tier, ctx) { name, n -> if (gen == generation) store.count(week, name, n) }) } catch (_: Throwable) {}
    }

    companion object { const val IDLE_MS = 30_000L }
}

/** a hyphen in the composing word (section "Hyphens" of docs/engine-decoder.md) */
private const val HYPHEN = 0x2D
private val NO_HYPHENS = IntArray(0)
