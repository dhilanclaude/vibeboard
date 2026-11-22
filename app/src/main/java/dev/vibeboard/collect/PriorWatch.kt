// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors

/**
 * Counters of what the key prior ([KeyPriors], setting vb_key_priors) did, numbers only, for judging it later:
 * `prior.touches` presses on the alphabet layout with the prior in play; `prior.ready` of those, the prior for the current state was there in time;
 * `prior.changed` of those, it changed the key against the static rule; `prior.changed_deleted` / `prior.kept_deleted`: a changed / an unchanged press
 * with the prior ready that had a Backspace press among the next [WINDOW] key presses (the same cheap sign of a wrong key as the near-edge log).
 * A press still waiting when the field ends or the keyboard is hidden counts as not deleted.
 */
class PriorWatch(private val count: (Int, String) -> Unit) {
    private class Open(val changed: Boolean, val week: Int, var left: Int)
    private val open = ArrayList<Open>(4)

    fun onTap(tap: Tap, week: Int) {
        var i = 0
        while (i < open.size) {
            val o = open[i]
            if (tap.code == Keys.BACKSPACE) { count(o.week, if (o.changed) CHANGED_DELETED else KEPT_DELETED); open.removeAt(i); continue }
            o.left--
            if (o.left <= 0) { open.removeAt(i); continue }
            i++
        }
        val st = tap.priorState
        if (st == KeyPriors.NOT_IN_PLAY) return
        count(week, TOUCHES)
        if (st < KeyPriors.READY_SAME) return
        count(week, READY)
        val changed = st == KeyPriors.READY_CHANGED
        if (changed) count(week, CHANGED)
        open.add(Open(changed, week, WINDOW))
    }

    fun flush() { open.clear() }
    fun clear() { open.clear() }

    companion object {
        const val WINDOW = 2
        const val TOUCHES = "prior.touches"
        const val READY = "prior.ready"
        const val CHANGED = "prior.changed"
        const val CHANGED_DELETED = "prior.changed_deleted"
        const val KEPT_DELETED = "prior.kept_deleted"
    }
}
