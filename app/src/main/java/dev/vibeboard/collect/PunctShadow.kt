// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.OffsetTable
import dev.vibeboard.engine.decode.PunctuationPrior
import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.engine.decode.TapFieldParams
import dev.vibeboard.engine.decode.TapMode
import java.util.concurrent.ArrayBlockingQueue

/**
 * Shadow counters of "Comma and period odds from the language model" (`vb_punct_model`, off by default; docs/engine-decoder.md section 135): numbers only, no text, behind [Keep] like every
 * counter of a field that is collected from (a password, no-learning or incognito field is never counted). At every tap where the model's word-end odds are there (the answer the cascade already
 * got for the word just typed: read, never asked for) and the rule could change the decision, the key the rule would decide is computed silently and compared with the key decided: with the switch
 * OFF the keyboard decided without the odds and the rule is the shadow (`punct_shadow.off.*`), with it ON the keyboard decided with them and the shadow is the decision without (`punct_shadow.on.*`).
 * Which side was right is estimated from what the person did next: the key that was committed is "undone" when a Backspace deletes it within the next [WINDOW] key presses.
 *
 * Counters `punct_shadow.STATE.WHAT` (STATE `off` or `on`: the switch when the touch was decided):
 * - `taps.comma`, `taps.period`, `taps.space`: touches committed as that key (in a field that counts, with comma and period by touch on); `no_odds`: of those, the ones with no odds (no answer yet or in time,
 *   a one-letter word, the first tap of a word);
 * - `evaluated`: touches with odds on which the rule could matter: committed or printed as a comma, period or space, printed on the row just above the space bar's, or within one key of the comma or the period;
 * - `agree`: the rule and the decision give the same key; `agree.KEY.resolved` / `agree.KEY.undone` (KEY comma, period, space: the committed key): of those agreements, the ones whose window ended / in which the committed key was undone (the matched baseline);
 * - `dis`: they differ; `dis.KIND` by what the rule says against what the base decided (without the odds): `mark_for_space` (rule: comma or period, base: space), `space_for_mark`, `comma_for_period`, `period_for_comma`,
 *   `mark_for_other` (rule: comma, period or space, base: another key), `other_for_mark`, `other`; each with `.resolved` and `.undone` (the committed key is the base's with the switch off, the rule's with it on);
 * - `expired` (a window that a pause of more than [EXPIRE_MS] ended before [WINDOW] presses: not counted as resolved), `dropped` (the queue was full), `failed` (the shadow could not be computed).
 *
 * The main thread only copies the tap's numbers into a bounded queue; one low-priority thread builds the decision function, decides and counts. A touch's window is followed on the main thread (a few
 * comparisons per tap). The switch [on] is no setting: it is on while collection runs (nothing is stored but counters), "Only what typing needs" ([Quiet]) turns it off with the other measurements.
 */
object PunctShadow {
    const val PREFIX = "punct_shadow."
    /** tests may turn the counters off; the app never does (the counters are numbers only) */
    @Volatile @JvmField var on = true
    /** touches waiting at most; more are dropped (counted) */
    const val QUEUE = 32
    /** the key presses after the committed key in which a Backspace that deletes it counts as undoing it */
    const val WINDOW = 3
    /** a press later than this after the committed key is no part of its window */
    const val EXPIRE_MS = 5000L
    /** a letter printed within this many key pitches of the comma or the period is evaluated too (the lead of a mark reaches its neighbors) */
    const val NEAR = 1.0

    val KINDS: List<String> = listOf("mark_for_space", "space_for_mark", "comma_for_period", "period_for_comma", "mark_for_other", "other_for_mark", "other")
    val KEYS: List<String> = listOf("comma", "period", "space")

    /** whether the model's word-end odds are wanted for the counters: the cascade hands them over also with the switch off */
    @JvmStatic fun wanted(): Boolean = on && KeyPriors.punctByTouch

    private fun isMarkOrSpace(c: Int) = c == Keys.COMMA || c == Keys.PERIOD || c == Keys.SPACE
    private fun isMark(c: Int) = c == Keys.COMMA || c == Keys.PERIOD

    /** what the rule [rule] says against what the base decided [base] (key codes as [Keys]); null: the same key */
    @JvmStatic fun kindOf(rule: Int, base: Int): String? = when {
        rule == base -> null
        isMark(rule) && base == Keys.SPACE -> "mark_for_space"
        rule == Keys.SPACE && isMark(base) -> "space_for_mark"
        rule == Keys.COMMA && base == Keys.PERIOD -> "comma_for_period"
        rule == Keys.PERIOD && base == Keys.COMMA -> "period_for_comma"
        isMarkOrSpace(rule) && !isMarkOrSpace(base) -> "mark_for_other"
        !isMarkOrSpace(rule) && isMarkOrSpace(base) -> "other_for_mark"
        else -> "other"
    }

    // ---- the window after a committed key

    const val OPEN = 0; const val UNDONE = 1; const val KEPT = 2; const val EXPIRED = 3

    /**
     * Which side of a disagreement the person's own text backs ("Let the keyboard choose", dev.vibeboard.auto; numbers only): 1 the key that was committed (the setting in effect) stood for the window,
     * 2 it was deleted at once and the key typed next is the other side's, 3 it was deleted and something else followed (neither), 0 nothing to count (a window that expired, or one still open).
     * A kept key counts for the side that committed it: that leans toward the setting in effect, which is conservative.
     */
    @JvmStatic fun scoreOf(outcome: Int, next: Int, alt: Int): Int = when (outcome) { KEPT -> 1; UNDONE -> if (next >= 0 && next == alt) 2 else 3; else -> 0 }

    /**
     * What happened to one committed key in the key presses after it. [verdict] is set by the evaluation (null until then): `agree`, a kind of [KINDS], or "" (nothing to count: an agreement on a letter).
     * The window counts the net text after the key ([depth]: characters typed since, less Backspaces that deleted them), so a Backspace undoes the key only when it deletes the key itself.
     */
    class Watch(val committed: Int, val downMs: Long, val live: Boolean, val ticket: Int, val store: StatsStore, val week: Int, val epoch: Int) {
        var depth = 0; var presses = 0
        /** the key the other side decided for this touch (a [Keys] code; -1 not known) and the key typed after a deletion of the committed one (-1 none yet) */
        @Volatile var alt = -1
        @Volatile var next = -1
        /** the committed key was deleted at once: the next key press (not counted in the window's own outcome, which is settled already) says which side was right */
        @Volatile var awaitingNext = false
        @Volatile var outcome = OPEN
        @Volatile var verdict: String? = null
        var tallied = false
        var scored = false
    }

    /** one key press of the person ([code] as [Keys], [downMs] its touch-down time) after [w]'s key: moves its window on (shift, symbols and other keys that type nothing are no key press of the window) */
    @JvmStatic fun advance(w: Watch, code: Int, downMs: Long) {
        if (w.outcome == UNDONE && w.awaitingNext) {   // the key after the deletion decides which side was right
            when (code) { Keys.SHIFT, Keys.SYMBOLS, Keys.OTHER -> return }
            if (downMs - w.downMs <= EXPIRE_MS) w.next = code
            w.awaitingNext = false
            return
        }
        if (w.outcome != OPEN) return
        if (downMs - w.downMs > EXPIRE_MS) { w.outcome = EXPIRED; return }
        when (code) {
            Keys.SHIFT, Keys.SYMBOLS, Keys.OTHER -> return
            Keys.BACKSPACE -> { if (w.depth == 0) { w.outcome = UNDONE; w.awaitingNext = true; return }; w.depth-- }
            else -> w.depth++
        }
        w.presses++
        if (w.presses >= WINDOW) w.outcome = KEPT
    }

    private val open = ArrayList<Watch>()
    @Volatile private var epoch = 0

    /** adds [by] to [name] of [w]'s store if the field it came from may still be kept from and nothing was erased since */
    private fun count(w: Watch, name: String, by: Long = 1) {
        if (w.epoch != epoch || !Keep.allowed(w.ticket)) return
        w.store.count(w.week, name, by)
    }

    /** counts the end of [w]'s window once both the window and its evaluation are done (any thread) */
    private fun settle(w: Watch) {
        synchronized(w) {
            val v = w.verdict
            if (w.tallied || w.outcome == OPEN || v == null) return
            w.tallied = true
            if (v.isEmpty()) return
            val pre = PREFIX + (if (w.live) "on." else "off.")
            if (w.outcome == EXPIRED) { count(w, pre + "expired"); return }
            val name = pre + (if (v == "agree") "agree." + Keys.name(w.committed) else "dis.$v")
            count(w, "$name.resolved")
            if (w.outcome == UNDONE) count(w, "$name.undone")
        }
    }

    /**
     * The two sides scored against the person's own text for a disagreement (numbers only): a kept key counts for the side that committed it; a key deleted at once counts for the other side if the key typed
     * next is the other side's, else for neither. Counted once, when the verdict and the outcome (and for a deletion the next key) are in.
     */
    private fun scoreSettle(w: Watch) {
        synchronized(w) {
            val v = w.verdict
            if (w.scored || v == null || v.isEmpty() || v == "agree" || w.outcome == OPEN || w.awaitingNext) return
            if (w.outcome == UNDONE && w.next < 0 && w.awaitingNext) return
            w.scored = true
            val sc = scoreOf(w.outcome, w.next, w.alt)
            if (sc == 0) return
            val pre = PREFIX + (if (w.live) "on." else "off.")
            count(w, pre + "score." + arrayOf("", "cur_right", "alt_right", "neither")[sc])
            try { if (w.epoch == epoch && Keep.allowed(w.ticket)) dev.vibeboard.auto.AutoSettings.onDuel(dev.vibeboard.auto.AutoSettings.K_PUNCT, w.live, sc) } catch (_: Throwable) {}
        }
    }

    // ---- the touch

    /** a touch as the background thread needs it (copied on the main thread) */
    class Job(val snap: KeyPriors.Snapshot, val table: OffsetTable?, val x: Double, val y: Double, val printed: Int, val committed: Int, val odds: DoubleArray, val live: Boolean,
              val params: TapFieldParams, val watch: Watch)

    private val queue = ArrayBlockingQueue<Job>(QUEUE)
    private var worker: Thread? = null
    /** tests: evaluate on the calling thread */
    @Volatile @JvmField var inlineForTest = false
    /** tests: the worker takes nothing from the queue while this is set (to fill it) */
    @Volatile @JvmField var holdWorkerForTest = false

    /**
     * Main thread, from [Collector.onTap] in a field that is collected from: moves the windows of the earlier keys on, counts the key, and queues the touch for the evaluation if the model's odds were there and the
     * rule could matter. Nothing is waited for.
     */
    @JvmStatic fun onTap(tap: Tap, store: StatsStore, week: Int) {
        if (!on || !Keep.allowed()) return   // nothing is kept from a private field (the collector does not even call this there)
        try {
            val done = ArrayList<Watch>(0)
            synchronized(open) {
                val it = open.iterator()
                while (it.hasNext()) {
                    val w = it.next(); val was = w.awaitingNext
                    advance(w, tap.code, tap.downMs)
                    if (was && !w.awaitingNext) { it.remove(); done.add(w) }   // the key after a deletion came: its score
                    else if (w.outcome != OPEN) { done.add(w); if (!w.awaitingNext) it.remove() }   // settled; one that awaits the key after a deletion stays in the list for it
                }
            }
            for (w in done) { settle(w); scoreSettle(w) }
            if (!KeyPriors.punctByTouch || !KeyPriors.enabled || KeyPriors.mode == TapMode.OFF || KeyPriors.oldRule || tap.fromFunction) return
            val code = tap.code
            val s = tap.priorSnap as? KeyPriors.Snapshot
            val ready = s != null && (tap.priorState == KeyPriors.READY_SAME || tap.priorState == KeyPriors.READY_CHANGED)
            val odds = if (ready) (s!!.endOdds ?: tap.punctEnd) else null
            val live = if (odds == null) KeyPriors.punctModel else s!!.endOdds != null
            val pre = PREFIX + (if (live) "on." else "off.")
            if (isMarkOrSpace(code)) { store.count(week, pre + "taps." + Keys.name(code)); if (odds == null) store.count(week, pre + "no_odds") }
            if (odds == null || s == null) return
            val g = tap.geometry
            if (!isMarkOrSpace(code) && !isMarkOrSpace(tap.stockCode) && !nearMarks(tap, g)) return
            val acro = (tap.acroInfo and 4) != 0
            val x = Math.floor(tap.x.toDouble()); val y = Math.floor(tap.y.toDouble())
            val printed = if (tap.stockCode != Tap.NO_CODE) tap.stockCode else s.geometry.printedKey(x, y).code
            val w = Watch(code, tap.downMs, live, Keep.ticket(), store, week, epoch)
            synchronized(open) { if (open.size >= 8) open.removeAt(0); open.add(w) }
            val j = Job(s, VbPosture.decidingTable(s.signature, s.offsets), x, y, printed, code, odds, live, KeyPriors.fieldParams(KeyPriors.mode, KeyPriors.touchTail, acro), w)
            if (inlineForTest) { process(j); return }
            if (!queue.offer(j)) { w.verdict = ""; store.count(week, pre + "dropped"); return }
            startWorker()
        } catch (_: Throwable) {}
    }

    /**
     * A letter touch the rule could still change: printed on the row just above the space bar's row (the bar's top edge and the marks' lead reach it), or within [NEAR] key pitches of the comma or the period.
     * The same test for both states, so that "the rule turns a space into a letter" is counted with the switch on as it is with it off.
     */
    private fun nearMarks(tap: Tap, g: KeyGeometry): Boolean {
        if (g.distanceInPitches(Keys.COMMA, tap.x, tap.y) <= NEAR || g.distanceInPitches(Keys.PERIOD, tap.x, tap.y) <= NEAR) return true
        val spaceRow = g.rowOf(Keys.SPACE); val row = g.rowOf(if (tap.stockCode != Tap.NO_CODE) tap.stockCode else tap.code)
        return spaceRow >= 0 && row >= spaceRow - 1
    }

    @Synchronized private fun startWorker() {
        if (worker != null) return
        worker = Thread({ loop() }, "vb-punct-shadow").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    private fun loop() {
        while (true) {
            try { while (holdWorkerForTest) Thread.sleep(5); process(queue.take()) } catch (_: InterruptedException) { return } catch (_: Throwable) {}
        }
    }

    /** "Erase collected data": the windows and the touches waiting are dropped, what is being evaluated is not counted */
    @JvmStatic fun forget() { epoch++; queue.clear(); synchronized(open) { open.clear() } }

    private fun process(j: Job) {
        val w = j.watch
        val pre = PREFIX + (if (j.live) "on." else "off.")
        val other = try { evaluate(j) } catch (_: Throwable) { null }
        if (other == null) { w.verdict = ""; count(w, pre + "failed"); return }
        // the key the shadow side decided: with the switch off the rule's, with it on the decision without it
        val rule = if (j.live) j.committed else other
        val base = if (j.live) other else j.committed
        w.alt = other   // the key the other side decided: what the person types after deleting the committed one tells which side was right
        val kind = kindOf(rule, base)
        count(w, pre + "evaluated")
        if (kind == null) { count(w, pre + "agree"); w.verdict = if (isMarkOrSpace(j.committed)) "agree" else "" }
        else { count(w, pre + "dis"); count(w, "${pre}dis.$kind"); w.verdict = kind }
        settle(w); scoreSettle(w)
    }

    /**
     * The key the other side decides for the touch of [j] (any thread; null: not computable). With the switch off: the rule's, from the snapshot's prior with the odds put in and the lead of [KeyPriors.MARK_LEAD].
     * With it on: the decision without the rule, from the prior with the three keys' values from before the odds and no lead (no group lead either). Everything else (the touch model, the learned centers, the posture's table, the mode,
     * the context weight) is the touch's own.
     */
    fun evaluate(j: Job): Int? {
        val s = j.snap
        if (!j.params.punctByTouch) return null
        val offsets = j.table ?: s.offsets
        val f: TapField = if (!j.live) {
            val prior = PunctuationPrior.applyWordEnd(s.prior, j.odds)
            if (prior === s.prior) return null
            KeyPriors.buildFieldWith(s.geometry, s.touch, offsets, prior, j.params.withMarkLead(KeyPriors.MARK_LEAD).withGroupLead(KeyPriors.GROUP_LEAD))
        } else {
            val b = s.endBare ?: return null
            KeyPriors.buildFieldWith(s.geometry, s.touch, offsets, s.prior.withoutModelMarks(b[0], b[1], b[2]), j.params.withMarkLead(0.0).withGroupLead(0.0))
        }
        val c = f.decide(j.x, j.y, j.printed)
        return if (c == TapField.KEEP) j.printed else c
    }

    /** tests */
    @JvmStatic fun resetForTest() { on = true; inlineForTest = false; holdWorkerForTest = false; forget() }
}
