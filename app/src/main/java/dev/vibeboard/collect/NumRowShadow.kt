// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.OffsetTable
import dev.vibeboard.engine.decode.TapField
import dev.vibeboard.engine.decode.TapFieldParams
import java.util.concurrent.ArrayBlockingQueue

/**
 * The number row by touch, decided both ways ("Let the keyboard choose", dev.vibeboard.auto; setting `vb_number_row_by_touch`): while the chooser has not decided, every tap that involves the number row
 * (a printed digit, or a digit committed) is decided again, on a background thread, with the OTHER state of the setting, and the two keys are scored against what the person did next, exactly as the comma and
 * period shadow does ([PunctShadow]: its window, its deletion rule): a key that stays for the window counts for the state that committed it; a key deleted at once counts for the other state if the key typed
 * next is the one that state decided, else for neither. Numbers only: counters `numrow_shadow.<off|on>.<agree|dis|score.cur_right|score.alt_right|score.neither>`; nothing is counted after the chooser decided,
 * behind [Keep] like every labeled tap. The main thread only copies the tap's numbers into a bounded queue.
 */
object NumRowShadow {
    const val PREFIX = "numrow_shadow."
    const val QUEUE = 32
    private val open = ArrayList<PunctShadow.Watch>()
    private val queue = ArrayBlockingQueue<Job>(QUEUE)
    private var worker: Thread? = null
    @Volatile private var epoch = 0
    /** tests: evaluate on the calling thread */
    @Volatile @JvmField var inlineForTest = false

    private class Job(val snap: KeyPriors.Snapshot, val table: OffsetTable?, val x: Double, val y: Double, val printed: Int, val committed: Int, val live: Boolean, val params: TapFieldParams, val watch: PunctShadow.Watch)

    private fun isDigit(c: Int) = c != Tap.NO_CODE && Keys.isDigit(c)

    /** Main thread, from [Collector.onTap] in a field that is collected from: moves the windows on and queues the tap for the other decision while the chooser looks. */
    @JvmStatic fun onTap(tap: Tap, store: StatsStore, week: Int) {
        if (!Keep.allowed()) return
        try {
            val done = ArrayList<PunctShadow.Watch>(0)
            synchronized(open) {
                val it = open.iterator()
                while (it.hasNext()) {
                    val w = it.next(); val was = w.awaitingNext
                    PunctShadow.advance(w, tap.code, tap.downMs)
                    if (was && !w.awaitingNext) { it.remove(); done.add(w) }
                    else if (w.outcome != PunctShadow.OPEN) { done.add(w); if (!w.awaitingNext) it.remove() }
                }
            }
            for (w in done) settle(w)
            if (!dev.vibeboard.auto.AutoSettings.duelWanted(dev.vibeboard.auto.AutoSettings.K_NUMROW)) return
            if (!KeyPriors.enabled || KeyPriors.mode == dev.vibeboard.engine.decode.TapMode.OFF || KeyPriors.oldRule || tap.fromFunction) return
            val s = tap.priorSnap as? KeyPriors.Snapshot ?: return
            if (tap.priorState != KeyPriors.READY_SAME && tap.priorState != KeyPriors.READY_CHANGED) return
            if (!isDigit(tap.code) && !isDigit(tap.stockCode)) return
            val x = Math.floor(tap.x.toDouble()); val y = Math.floor(tap.y.toDouble())
            val printed = if (tap.stockCode != Tap.NO_CODE) tap.stockCode else s.geometry.printedKey(x, y).code
            val live = KeyPriors.numberRowByTouch
            val acro = (tap.acroInfo and 4) != 0
            val w = PunctShadow.Watch(tap.code, tap.downMs, live, Keep.ticket(), store, week, epoch)
            synchronized(open) { if (open.size >= 8) open.removeAt(0); open.add(w) }
            val j = Job(s, VbPosture.decidingTable(s.signature, s.offsets), x, y, printed, tap.code, live, KeyPriors.fieldParams(KeyPriors.mode, KeyPriors.touchTail, acro), w)
            if (inlineForTest) { process(j); return }
            if (!queue.offer(j)) { w.verdict = ""; return }
            startWorker()
        } catch (_: Throwable) {}
    }

    @Synchronized private fun startWorker() {
        if (worker != null) return
        worker = Thread({ loop() }, "vb-numrow-shadow").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    private fun loop() { while (true) { try { process(queue.take()) } catch (_: InterruptedException) { return } catch (_: Throwable) {} } }

    private fun process(j: Job) {
        val w = j.watch
        val other = try { evaluate(j) } catch (_: Throwable) { null }
        if (other == null) { w.verdict = ""; return }
        w.alt = other
        val pre = PREFIX + (if (j.live) "on." else "off.")
        if (other == j.committed) { w.verdict = ""; count(w, pre + "agree"); return }
        w.verdict = "dis"; count(w, pre + "dis")
        settle(w)
    }

    /** the key the decision gives with the OTHER state of the setting (the same snapshot, learned centers, touch model and context weight) */
    private fun evaluate(j: Job): Int? {
        val s = j.snap
        val f: TapField = KeyPriors.buildFieldWith(s.geometry, s.touch, j.table ?: s.offsets, s.prior, j.params.withDigitsByTouch(!j.live))
        val c = f.decide(j.x, j.y, j.printed)
        return if (c == TapField.KEEP) j.printed else c
    }

    private fun count(w: PunctShadow.Watch, name: String) { if (Keep.allowed(w.ticket)) w.store.count(w.week, name, 1) }

    /** counts the score once the window, the evaluation and (for a deletion) the next key are in */
    private fun settle(w: PunctShadow.Watch) {
        synchronized(w) {
            val v = w.verdict
            if (w.scored || v != "dis" || w.outcome == PunctShadow.OPEN || w.awaitingNext) return
            w.scored = true
            val sc = PunctShadow.scoreOf(w.outcome, w.next, w.alt)
            if (sc == 0) return
            count(w, PREFIX + (if (w.live) "on." else "off.") + "score." + arrayOf("", "cur_right", "alt_right", "neither")[sc])
            // the chooser's tally only from a case that began outside a private field and that no erase or private field has overtaken since (as the comma and period shadow does)
            try { if (w.epoch == epoch && Keep.allowed(w.ticket)) dev.vibeboard.auto.AutoSettings.onDuel(dev.vibeboard.auto.AutoSettings.K_NUMROW, w.live, sc) } catch (_: Throwable) {}
        }
    }

    /** "Erase collected data": the windows and the taps waiting are dropped */
    @JvmStatic fun forget() { epoch++; queue.clear(); synchronized(open) { open.clear() } }

    @JvmStatic fun resetForTest() { inlineForTest = false; forget() }
}
