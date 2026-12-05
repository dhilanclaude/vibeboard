// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.TapMode
import dev.vibeboard.engine.learn.GammaTap
import kotlin.math.abs
import kotlin.math.min

/**
 * Re-estimates a learner block of the context weight that is empty while its sibling (same mode, the other touch term) has learned, from the labeled taps
 * the phone already holds (docs/engine-decoder.md "Learner state across versions"): after the upgrade that brings the touch term with the tail (whose
 * blocks start empty while the single Gaussian's have the user's statistics), and after a version change that dropped one block. Never after "Reset
 * learned weights" (both siblings are empty then). Numbers only, behind [Keep] like every labeled tap; once per process.
 *
 * From each row of the tap sample ([TapSample], schema 25 fields) of the current layout: the tap's position (offset from the label's center), the label, its
 * logged touch-nearest competitor and the log-prior ratio of the two (the model table's where it was in play, else the n-gram's). The touch terms are
 * computed again with the block's own term (today's centers and widths). What the row cannot give: the two keys' priors against the most probable key
 * (only their ratio is kept), so the cap of Protected and Balanced is applied as if the more probable of the two were the most probable of all, and the
 * printed key's prior where it is neither of the two (taken as the lower of them); Free has neither limit and is re-estimated exactly up to the rows'
 * rounding (1/100 pitch, 1/100 nat). The reservoir is a uniform sample over all the time it has been kept, older taps included.
 */
object LearnerSeed {
    @Volatile private var tried = false
    /** tests */
    @JvmStatic fun resetForTest() { tried = false }

    /** whether a re-estimate may be due (eligibility only arises when a copy is read, so an empty answer after the store was read ends the checks) */
    @JvmStatic fun pending(): Boolean {
        if (tried || !VbLearner.isLoaded()) return false
        if (VbLearner.seedWanted().isEmpty()) { tried = true; return false }
        return true
    }

    /** called with the store's lock held (Stats.addLabel), on the collector's thread: the rows are read here, the learning runs on the learner's thread */
    @JvmStatic fun seed(t: Tap, store: StatsStore) {
        val want = VbLearner.seedWanted()
        if (want.isEmpty()) { tried = true; return }
        val s = t.priorSnap as? KeyPriors.Snapshot ?: return
        if (t.priorState != KeyPriors.READY_SAME && t.priorState != KeyPriors.READY_CHANGED || KeyPriors.oldRule) return
        val p = t.pitch.toDouble()
        if (p <= 0) return
        tried = true
        val g = t.geometry
        val pid = store.profileId(g)
        val fields = want.associateWith { (m, tail) -> s.field(m, tail) }
        val out = rowTaps(store.sample, g, p, pid, s, fields)
        if (out.isNotEmpty()) VbLearner.seedBlocks(out)
    }

    /**
     * The labeled taps among the tap sample's [rows] of profile [pid] (layout [g], pitch [p], snapshot [s]) as the learner of the context weight sees them, under
     * each function of [fields] (see above for what a row cannot give), keyed as [fields]. The comparison of key-target modes ([ModesShadow]) seeds its learners so too.
     */
    @JvmStatic fun <K> rowTaps(rows: List<TapSample>, g: KeyGeometry, p: Double, pid: Int, s: KeyPriors.Snapshot,
                               fields: Map<K, dev.vibeboard.engine.decode.TapField>): HashMap<K, ArrayList<Pair<GammaTap, Int>>> {
        val out = HashMap<K, ArrayList<Pair<GammaTap, Int>>>()
        for (row in rows) {
            if (row.profile != pid) continue
            val v = row.ext.v
            if (v.size < 9 || (v[0] != KeyPriors.READY_SAME && v[0] != KeyPriors.READY_CHANGED)) continue
            // the sample keeps keys by cell ([dev.vibeboard.layout.CellMap]); the geometry and the fields here are of the keys as typed
            val layout = g.profile.layout
            val tgt = dev.vibeboard.layout.CellMap.fromCell(layout, row.target); val comp = dev.vibeboard.layout.CellMap.fromCell(layout, v[2])
            if (comp <= 0 || comp == tgt) continue
            val cx = g.centreX(tgt).toDouble(); val cy = g.centreY(tgt).toDouble()
            if (cx.isNaN() || cy.isNaN()) continue
            val x = Math.floor(cx + row.dx100 / 100.0 * p); val y = Math.floor(cy + row.dy100 / 100.0 * p)
            val lr = (if (v[8] == 1) v[7] else v[6]) / 100.0
            val pc = s.geometry.printedKey(x, y).code
            val rl = min(0.0, lr); val rc = min(0.0, -lr); val rp = if (pc == tgt) rl else if (pc == comp) rc else min(rl, rc)
            for ((key, f) in fields) {
                if (!f.isCandidate(tgt) || !f.isCandidate(comp)) continue
                val ltT = f.logTouch(tgt, x, y); val ltC = f.logTouch(comp, x, y)
                if (!ltT.isFinite() || !ltC.isFinite() || abs(ltT - ltC) > TapTerms.PLAUSIBLE_NATS) continue
                out.getOrPut(key) { ArrayList() }.add(GammaTap(ltT - ltC, rl, rc, rp, f.inCore(x, y, pc), tgt == pc, comp == pc, f.capInEffect, row.pos == 0) to row.tier.coerceIn(0, 2))
            }
        }
        return out
    }
}
