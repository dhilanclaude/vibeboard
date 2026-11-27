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
        val b = BUILD + BuildMark.versionCode + "."
        if (tap.priorResumed) {
            // the first press in a word re-opened by a cursor move: whether the model's letter table was there (not counted with the word starts)
            count(week, RESUMED); count(week, b + "resumed")
            if (tap.priorModel == 2) { count(week, RESUMED_MODEL); count(week, b + "resumed_model") }
        } else if (tap.priorModel != 0) {
            count(week, MODEL_FIRST); count(week, b + "model_first")
            if (tap.priorModel == 2) { count(week, MODEL_FIRST_READY); count(week, b + "model_first_ready") }
            // schema 39: the age of the table's request at this first tap, with the table there (R) or not (P), by who asked: commit, speculative, strip, other; N: nothing asked
            if (tap.priorAgeBin == dev.vibeboard.engine.ModelKeyPriors.AGE_NEVER) count(week, FIRST_AGE + "N")
            else count(week, FIRST_AGE + KIND_NAMES[tap.priorKind and 3] + (if (tap.priorModel == 2) ".R." else ".P.") + tap.priorAgeBin)
        }
        if (st == KeyPriors.NOT_IN_PLAY) return
        if (tap.priorSecond) {
            // a second finger (rollover): counted apart, so that prior.touches / prior.ready keep their meaning (first fingers only)
            count(week, ROLLOVER)
            if (st < KeyPriors.READY_SAME) { count(week, WHY + KeyPriors.whyName(KeyPriors.WHY_ROLLOVER)); return }
            count(week, ROLLOVER_READY)
        } else {
            val ws = tap.priorWordStart
            val ready = st >= KeyPriors.READY_SAME
            // per build (versionCode): the same counters, so that an export that mixes builds can be read per build
            count(week, TOUCHES); count(week, b + "touches")
            if (ready) { count(week, b + "ready") }
            if (ws) {
                count(week, WORDSTART); count(week, b + "wordstart")
                val c = WS_CAUSE + KeyPriors.causeName(tap.priorCause)
                count(week, c)
                if (ready) { count(week, WORDSTART_READY); count(week, b + "wordstart_ready"); count(week, c + "_ready") }
                else count(week, WS_WHY + KeyPriors.whyName(tap.priorWhy))
            }
            if (!ready) { count(week, WHY + KeyPriors.whyName(tap.priorWhy)); return }
            count(week, READY)
        }
        if (tap.priorAhead) count(week, AHEAD)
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
        /** why a first finger had no ready prior: prior.why.NAME, NAME = [KeyPriors.whyName] (their sum is touches - ready); prior.why.rollover: second fingers */
        const val WHY = "prior.why."
        /** presses of a second finger while the first was down, and of those with a ready prior (the state after the first finger's key, prepared ahead) */
        const val ROLLOVER = "prior.rollover"
        const val ROLLOVER_READY = "prior.rollover_ready"
        /** first presses of a word, and of those with a ready prior */
        const val WORDSTART = "prior.wordstart"
        const val WORDSTART_READY = "prior.wordstart_ready"
        /** schema 28: per build, prior.b<versionCode>.NAME for NAME touches, ready, wordstart, wordstart_ready, model_first, model_first_ready */
        const val BUILD = "prior.b"
        /** schema 28: first presses of a word by what produced the state ([KeyPriors.causeName]): prior.ws.cause.NAME and NAME_ready; those without a ready prior by [KeyPriors.whyName]: prior.ws.why.NAME */
        const val WS_CAUSE = "prior.ws.cause."
        const val WS_WHY = "prior.ws.why."
        /** first presses in a word re-opened by a cursor move, and of those with the model's letter table there */
        const val RESUMED = "prior.resumed"
        const val RESUMED_MODEL = "prior.resumed_model"
        /** ready presses (both kinds) whose prior was computed ahead of its state */
        const val AHEAD = "prior.ahead"
        /** first presses of a word with the model-mixed prior wanted (a model loaded), and of those with the model's letter table of the word there */
        const val MODEL_FIRST = "prior.model_first"
        /** schema 39: prior.first_age.KIND.R|P.BIN (bins: ModelKeyPriors.AGE_EDGES lower edges in ms) and prior.first_age.N */
        const val FIRST_AGE = "prior.first_age."
        val KIND_NAMES = arrayOf("start", "spec", "strip", "other")
        const val MODEL_FIRST_READY = "prior.model_first_ready"
    }
}
