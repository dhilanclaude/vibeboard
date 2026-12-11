// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.MarkContext
import dev.vibeboard.engine.decode.MarkGuard

/**
 * Counters of "Guard against stray periods" (`vb_mark_guard`, off by default; docs/engine-decoder.md "The mark guard"): numbers only, no text, behind [Keep] like every counter of a field that is
 * collected from (a password, no-learning or incognito field, an e-mail or address field is never counted) and off with "Only what typing needs". They also give the measurement the exports could not
 * give before: where the taps decided as a comma or a period landed, in what context, and what the person did next.
 *
 * Counters `markshadow.STATE.WHAT` (STATE `off` or `on`: the guard switch when the touch was decided; MARK `period` or `comma`):
 *  - `tap.MARK.CTX`: taps decided as that mark, by the class of the place ([MarkGuard.Ctx]: letter, digit, space, mark, mid, other);
 *  - `dist.MARK.EDGE.BUCKET`: by the nearest border of the mark's printed cell (EDGE bar, letter, mark, other: the neighbor across it) and the distance ([MarkGuard.distBucket]);
 *  - `next.MARK.OUTCOME`: what became of the tap: `kept`, or deleted by Backspace within three presses and the next key typed was a space (`back_space`), a letter (`back_letter`), the other mark (`back_mark`) or none
 *    (`back_none`; also the same mark typed again); `expired` (a pause of more than five seconds before the window ended);
 *  - `cause.MARK.WHAT`: of the deleted ones, what the mark had caused: `autospace` (an automatic space followed it), `caps` (the next letter was to be capitalized), `autocorrect` (an autocorrection was accepted at it);
 *  - `would.MARK` (only with the guard off): taps decided as a period that the guard would have decided otherwise; `would.MARK.alt.KEY` (KEY space, letter, mark, other); `would.MARK.right` / `.wrong` / `.neither`:
 *    which side the person's next keys back (right: deleted at once and that key typed; wrong: the mark was kept).
 * And `markslip.MARK.taps` / `markslip.MARK.slip` (all states): the taps whose window ended, and those that were slips toward another key (deleted at once, replaced by a space, a letter or the other mark): what the
 * learned margin of the guard reads ([MarkContext.load]).
 */
object MarkShadow {
    const val PREFIX = "markshadow."
    const val SLIP = MarkContext.SLIP_PREFIX
    /** tests may turn the counters off; the app never does (the counters are numbers only) */
    @Volatile @JvmField var on = true

    val MARKS: List<String> = listOf("period", "comma")
    val KEYS: List<String> = listOf("space", "letter", "mark", "other")
    val EDGES: List<String> = listOf(MarkGuard.EDGE_BAR, MarkGuard.EDGE_LETTER, MarkGuard.EDGE_MARK, MarkGuard.EDGE_OTHER)
    val BUCKETS: List<String> = listOf("in", "on", "out1", "out2")
    val CAUSES: List<String> = listOf("autospace", "caps", "autocorrect")
    val OUTCOMES: List<String> = listOf(MarkGuard.KEPT, MarkGuard.BACK_SPACE, MarkGuard.BACK_LETTER, MarkGuard.BACK_MARK, MarkGuard.BACK_NONE, "expired")

    /** one tap decided as a mark and its window: the shared window of [PunctShadow], the effects the input logic reports, and the key the guard would have given the touch (-1: none) */
    class Mark(val w: PunctShadow.Watch, val mark: String, val altKey: String?) {
        var auto = false; var caps = false; var corrected = false
        var settled = false
    }

    private val open = ArrayList<Mark>()
    @Volatile private var epoch = 0
    /** main thread: the latest mark tap, until the input logic has reported what it caused */
    private var latest: Mark? = null

    private fun markName(code: Int) = if (code == Keys.PERIOD) "period" else "comma"
    private fun keyClass(code: Int) = when { code == Keys.SPACE -> "space"; code == Keys.COMMA || code == Keys.PERIOD -> "mark"; Keys.isLetter(code) -> "letter"; else -> "other" }

    private fun count(w: PunctShadow.Watch, name: String) {
        if (w.epoch != epoch || !Keep.allowed(w.ticket)) return
        w.store.count(w.week, name, 1L)
    }

    /** the nearest border of the cell of [code] and how far the touch is inside it (pitches; negative: outside); null: the key is not on the layout */
    @JvmStatic fun edgeOf(g: KeyGeometry, code: Int, x: Float, y: Float): Pair<String, Double>? {
        val c = g.cell(code) ?: return null
        val pitch = g.profile.pitch.toDouble()
        if (pitch <= 0.0) return null
        val l = c[0] - c[2] / 2.0; val r = c[0] + c[2] / 2.0; val t = c[1] - c[3] / 2.0; val b = c[1] + c[3] / 2.0
        // signed distance to each border: positive inside the cell, negative outside
        val dl = x - l; val dr = r - x; val dt = y - t; val db = b - y
        val inside = dl >= 0 && dr >= 0 && dt >= 0 && db >= 0
        val side: Int; val d: Double
        if (inside) {
            val m = minOf(minOf(dl, dr), minOf(dt, db))
            d = m / pitch
            side = if (m == dt) 0 else if (m == dl) 1 else if (m == dr) 2 else 3
        } else {
            // outside: the axis that is farther out decides which border is meant, the distance is the Euclidean one to the cell
            val ox = maxOf(maxOf(l - x, x - r), 0.0); val oy = maxOf(maxOf(t - y, y - b), 0.0)
            d = -Math.hypot(ox, oy) / pitch
            side = if (oy >= ox) (if (y < t) 0 else 3) else (if (x < l) 1 else 2)
        }
        val bar = g.cell(Keys.SPACE)
        val edge = when (side) {
            0 -> MarkGuard.EDGE_LETTER
            1 -> if (bar != null && bar[0] < c[0]) MarkGuard.EDGE_BAR else MarkGuard.EDGE_OTHER
            2 -> if (bar != null && bar[0] > c[0]) MarkGuard.EDGE_BAR else MarkGuard.EDGE_OTHER
            else -> MarkGuard.EDGE_OTHER
        }
        return edge to d
    }

    /**
     * Main thread, from [Collector.onTap] in a field that is collected from, before the input logic handles the key: moves the windows of the earlier marks on, and counts a tap decided as a comma or a period.
     */
    @JvmStatic fun onTap(tap: Tap, store: StatsStore, week: Int) {
        if (!on || !Keep.allowed()) return
        try {
            val done = ArrayList<Mark>(0)
            synchronized(open) {
                val it = open.iterator()
                while (it.hasNext()) {
                    val m = it.next(); val was = m.w.awaitingNext
                    PunctShadow.advance(m.w, tap.code, tap.downMs)
                    if (was && !m.w.awaitingNext) { it.remove(); done.add(m) }
                    else if (m.w.outcome != PunctShadow.OPEN) { done.add(m); if (!m.w.awaitingNext) it.remove() }
                }
            }
            for (m in done) settle(m)
            latest = null
            val code = tap.code
            if (code != Keys.COMMA && code != Keys.PERIOD) return
            if (tap.fromFunction) return
            val mark = markName(code)
            val guard = KeyPriors.markGuard
            val pre = PREFIX + (if (guard) "on." else "off.")
            val p = MarkContext.place
            if (!p.field) return   // a field the guard does not act in: nothing is known about the place
            var alt: String? = null
            if (!guard && code == Keys.PERIOD) alt = wouldBe(tap, p)
            val w = PunctShadow.Watch(code, tap.downMs, guard, Keep.ticket(), store, week, epoch)
            val m = Mark(w, mark, alt)
            synchronized(open) { if (open.size >= 8) open.removeAt(0); open.add(m) }
            latest = m
            store.count(week, pre + "tap.$mark." + p.ctx.id)
            edgeOf(tap.geometry, code, tap.x, tap.y)?.let { (edge, d) -> store.count(week, pre + "dist.$mark.$edge." + MarkGuard.distBucket(d)) }
            if (alt != null) { store.count(week, pre + "would.$mark"); store.count(week, pre + "would.$mark.alt.$alt") }
        } catch (_: Throwable) {}
    }

    /** the key class the guard would have decided for this touch instead of the period (null: the same key, or not computable) */
    private fun wouldBe(tap: Tap, p: MarkContext.Place): String? {
        val s = tap.priorSnap as? KeyPriors.Snapshot ?: return null
        if (tap.priorState != KeyPriors.READY_SAME && tap.priorState != KeyPriors.READY_CHANGED) return null
        val pm = MarkContext.periodMargin(p); val cm = MarkContext.commaMargin(p)
        if (pm <= 0.0 && cm <= 0.0) return null
        val acro = (tap.acroInfo and 4) != 0
        val x = Math.floor(tap.x.toDouble()); val y = Math.floor(tap.y.toDouble())
        val printed = if (tap.stockCode != Tap.NO_CODE) tap.stockCode else s.geometry.printedKey(x, y).code
        val k = s.field(KeyPriors.mode, KeyPriors.touchTail, acro).decide(x, y, printed, null, pm, cm)
        return if (k == Keys.PERIOD) null else keyClass(k)
    }

    /** the input logic handled the mark tap just counted (main thread): what it caused */
    @JvmStatic fun effects(autoSpace: Boolean, capitalNext: Boolean, autocorrected: Boolean) {
        val m = latest ?: return
        latest = null
        m.auto = autoSpace; m.caps = capitalNext; m.corrected = autocorrected
    }

    private fun settle(m: Mark) {
        val w = m.w
        synchronized(m) {
            if (m.settled || w.outcome == PunctShadow.OPEN || w.awaitingNext) return
            m.settled = true
        }
        val pre = PREFIX + (if (w.live) "on." else "off.")
        if (w.outcome == PunctShadow.EXPIRED) { count(w, pre + "next.${m.mark}.expired"); return }
        val outcome = if (w.outcome == PunctShadow.UNDONE) {
            val n = w.next
            MarkGuard.backOutcome(n == Keys.SPACE, n > 0 && Keys.isLetter(n), (n == Keys.COMMA || n == Keys.PERIOD) && n != w.committed)
        } else MarkGuard.KEPT
        count(w, pre + "next.${m.mark}.$outcome")
        count(w, SLIP + "${m.mark}.taps")
        if (MarkGuard.isSlip(outcome)) count(w, SLIP + "${m.mark}.slip")
        if (w.outcome == PunctShadow.UNDONE) {
            if (m.auto) count(w, pre + "cause.${m.mark}.autospace")
            if (m.caps) count(w, pre + "cause.${m.mark}.caps")
            if (m.corrected) count(w, pre + "cause.${m.mark}.autocorrect")
        }
        val alt = m.altKey
        if (alt != null) {
            val verdict = if (outcome == MarkGuard.KEPT) "wrong" else if (MarkGuard.isSlip(outcome) && sameKey(outcome, alt)) "right" else "neither"
            count(w, pre + "would.${m.mark}.$verdict")
        }
    }

    private fun sameKey(outcome: String, alt: String) = (outcome == MarkGuard.BACK_SPACE && alt == "space") || (outcome == MarkGuard.BACK_LETTER && alt == "letter") || (outcome == MarkGuard.BACK_MARK && alt == "mark")

    /** "Erase collected data": the windows waiting are dropped */
    @JvmStatic fun forget() { epoch++; synchronized(open) { open.clear() }; latest = null }

    @JvmStatic fun resetForTest() { on = true; forget() }
}
