// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.TapMode

/**
 * The shadow comparison of the key decision's two touch terms (docs/engine-decoder.md "A touch term with a tail"), numbers only, behind [Keep] like every
 * labeled tap: for a labeled letter tap that had a context prior, both terms decide the tap from its own prior snapshot (the mode in effect, each term with
 * its own context weight) and counters say how often they differ and which of the two the final text (the label) agreed with. A word kept as typed labels
 * its taps with the key the term in effect decided unless the user fixed it, so the plain tier is also counted apart ("WHAT.plain"): it leans toward the
 * term in effect. Counters touch_tail.STATE.MODE.WHAT: STATE off (the single Gaussian decides, the tail in shadow) or on (the tail decides); MODE
 * protected, balanced, free; WHAT taps, differs, tail_right, gauss_right.
 */
object TailShadow {
    const val PREFIX = "touch_tail."

    @JvmStatic fun observe(t: Tap, target: Int, plain: Boolean, store: StatsStore, week: Int) {
        try {
            val s = t.priorSnap as? KeyPriors.Snapshot ?: return
            if (t.priorState != KeyPriors.READY_SAME && t.priorState != KeyPriors.READY_CHANGED) return
            if (KeyPriors.oldRule || t.fromFunction) return
            val mode = KeyPriors.mode
            if (mode == TapMode.OFF) return
            val fg = s.field(mode, false); val ft = s.field(mode, true)
            if (!fg.isCandidate(target)) return
            val x = Math.floor(t.x.toDouble()); val y = Math.floor(t.y.toDouble())
            val pc = if (t.stockCode != Tap.NO_CODE) t.stockCode else s.geometry.printedKey(x, y).code
            val kg = fg.decide(x, y, pc); val kt = ft.decide(x, y, pc)
            val pre = PREFIX + (if (KeyPriors.touchTail) "on." else "off.") + mode.pref + "."
            fun c(w: String) { store.count(week, pre + w); if (plain) store.count(week, "$pre$w.plain") }
            c("taps")
            if (kg != kt) {
                c("differs")
                if (kt == target) c("tail_right")
                if (kg == target) c("gauss_right")
            }
        } catch (_: Throwable) {}
    }
}
