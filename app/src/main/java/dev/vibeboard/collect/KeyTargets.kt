// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors

/**
 * One labeled word for the key-target shadow (see [KeyTargetTally]): the word's taps in order, the labels to judge, for each label the number of taps of
 * [taps] that came before its tap ([states]: the composing state the tap was made in, -1 unknown), the tier, what the hook captured at the commit, and
 * where the counts go. Memory only; built on the main thread when the word is final, read on any thread afterwards (nothing in it changes).
 */
class KeyTargetJob(
    val taps: List<Tap>,
    val labels: List<TapLabel>,
    val states: IntArray,
    val tier: Tier,
    val captured: Any?,
    val count: (String, Long) -> Unit,
)

/** Where the collector hands the labeled words of the key-target shadow (the app's dev.vibeboard.shadow.KeyTargetShadow). Both calls come from the main thread. */
interface KeyTargetHook {
    /** A word whose taps are known is being committed: references only (what the previous words were), constant work. Null: nothing to keep. */
    fun capture(typed: String): Any?
    /** The word is final and labeled. Nothing heavy may run on the calling thread. */
    fun evaluate(job: KeyTargetJob)
}

/**
 * The shadow evaluation of context-aware key targets (setting vb_key_priors), as counters only. For every labeled tap of a word whose final text is known
 * (the labels the touch statistics get: tiers plain, auto, pick, gold, the gold mid-word fixes included) the intended key (the label's target) is compared
 * with (a) the key the keyboard assigned and (b) the key the other rule would have assigned:
 *  - mode "off" (the switch is off, the default): b is the context-aware target, computed after the word is final on the decoder's thread from the prior the
 *    switch would have used for that tap (same live decoder, previous words, rule and operating point);
 *  - mode "on" (the switch is on): b is the static rule's key, which the touch remembered where the prior changed it.
 * Counter names `keyshadow.MODE.TIER.ZONE.WHAT`: ZONE `core` (inside the central half of the printed cell, [CORE], where the prior never acts) or `edge` (the
 * rest of the cell); WHAT `taps`, `a_wrong_only`, `b_wrong_only`, `both_wrong`, `differ` (a != b). Per word `keyshadow.MODE.words`; mode off also counts
 * words it could not evaluate: `keyshadow.off.no_state` (no lexicon yet, or a layout the decoder does not take), `keyshadow.off.no_note` (evaluated without
 * the previous words), `keyshadow.off.failed`. No text, no letters, no per-tap rows; only the fields the rest of the collection takes part in.
 */
object KeyTargetTally {
    const val MODE_OFF = "off"
    const val MODE_ON = "on"
    /**
     * The model-mixed rule (dev.vibeboard.engine.ModelKeyPriors), counted beside mode "on" for the taps whose prior had the model's letter table: "mix" =
     * b is the model-mixed rule's key while the n-gram's rule assigned the keys (switch vb_key_priors_model off); "mixon" = the model-mixed rule assigned
     * them and b is the n-gram rule's key. `keyshadow.mix.check_differ`: taps where the table had nothing for the typed letters (the mixed prior IS the
     * n-gram's) and b still differs from the assigned key (0 by construction: a built-in check).
     */
    const val MODE_MIX = "mix"
    const val MODE_MIXON = "mixon"
    /** the core of a cell, as the prior rule has it (KeyPriors.CORE): inside it the prior never changes a key */
    const val CORE = 0.5f
    const val TAPS = "taps"
    const val A_ONLY = "a_wrong_only"
    const val B_ONLY = "b_wrong_only"
    const val BOTH = "both_wrong"
    const val DIFFER = "differ"
    val WHATS = listOf(TAPS, A_ONLY, B_ONLY, BOTH, DIFFER)
    const val NO_STATE = "keyshadow.off.no_state"
    const val NO_NOTE = "keyshadow.off.no_note"
    const val FAILED = "keyshadow.off.failed"

    fun words(mode: String) = "keyshadow.$mode.words"
    fun name(mode: String, tier: Tier, edge: Boolean, what: String) = "keyshadow.$mode.${tier.name.lowercase()}.${if (edge) "edge" else "core"}.$what"
    fun zoned(mode: String, tier: Tier, zone: String, what: String) = "keyshadow.$mode.${tier.name.lowercase()}.$zone.$what"

    /** whether the tap lies outside the core of the printed key under it (unknown size: counted as edge) */
    fun edge(t: Tap): Boolean = t.geometry.inCore(if (t.stockCode != Tap.NO_CODE) t.stockCode else t.code, t.x, t.y, CORE) != true

    /** With the switch on: the static rule's key of each label's tap (the key itself where the prior was not ready or left it). */
    fun staticCodes(job: KeyTargetJob): IntArray = IntArray(job.labels.size) { k ->
        val t = job.labels[k].tap
        if (t.priorState == KeyPriors.READY_CHANGED && t.staticCode != Tap.NO_CODE) t.staticCode else t.code
    }

    /** zone of a tap where the comma or period key took part (mode mix/mixon only: the model-mixed shadow rule lets them move) */
    const val ZONE_PUNCT = "punct"

    /**
     * Counts the word: [b] holds the other rule's key for each label of [job] (NO_CODE: not known, the label is left out). [punct]: labels counted in zone
     * [ZONE_PUNCT] instead of core/edge. Any thread.
     */
    fun count(job: KeyTargetJob, b: IntArray, mode: String, punct: BooleanArray? = null) {
        val acc = LinkedHashMap<String, Long>()
        fun add(name: String) { acc[name] = (acc[name] ?: 0L) + 1 }
        for (k in job.labels.indices) {
            if (k >= b.size || job.states[k] < 0 || b[k] == Tap.NO_CODE) continue
            val l = job.labels[k]
            val a = l.tap.code
            val z = if (punct != null && k < punct.size && punct[k]) ZONE_PUNCT else if (edge(l.tap)) "edge" else "core"
            val aw = a != l.target; val bw = b[k] != l.target
            add(zoned(mode, job.tier, z, TAPS))
            when {
                aw && bw -> add(zoned(mode, job.tier, z, BOTH))
                aw -> add(zoned(mode, job.tier, z, A_ONLY))
                bw -> add(zoned(mode, job.tier, z, B_ONLY))
            }
            if (a != b[k]) add(zoned(mode, job.tier, z, DIFFER))
        }
        job.count(words(mode), 1)
        for ((n, v) in acc) job.count(n, v)
    }

    /**
     * Counts the labeled taps of [job] by position and key group (`kpos.POSITION.WHO.GROUP.WHAT`, see [TapPosition]), for the taps made with key targets in play. [static]: each label's
     * key under the plain rule ([staticCodes]). A tap whose prior was ready and changed the key is `changed`; of those `wrong` = the decided key is not the label's target, `harm` = the plain rule's
     * key was the target, `help` = the decided key was the target and the plain rule's was not. Any thread; numbers only.
     */
    fun countPositions(job: KeyTargetJob, static: IntArray) {
        val acc = LinkedHashMap<String, Long>()
        fun add(pos: String, dg: String, pg: String, what: String) {
            acc[TapPosition.name(pos, TapPosition.DECIDED, dg, what)] = (acc[TapPosition.name(pos, TapPosition.DECIDED, dg, what)] ?: 0L) + 1
            acc[TapPosition.name(pos, TapPosition.PRINTED, pg, what)] = (acc[TapPosition.name(pos, TapPosition.PRINTED, pg, what)] ?: 0L) + 1
        }
        for (k in job.labels.indices) {
            if (k >= static.size || job.states[k] < 0) continue
            val l = job.labels[k]; val t = l.tap
            if (t.priorState == KeyPriors.NOT_IN_PLAY) continue
            val pos = TapPosition.position(t)
            val dg = TapPosition.group(t.code, t.geometry)
            val pg = TapPosition.group(if (t.stockCode != Tap.NO_CODE) t.stockCode else t.code, t.geometry)
            add(pos, dg, pg, TapPosition.TAPS)
            if (t.priorState == KeyPriors.NOT_READY) continue
            add(pos, dg, pg, TapPosition.READY)
            if (t.priorState != KeyPriors.READY_CHANGED || static[k] == t.code) continue
            add(pos, dg, pg, TapPosition.CHANGED)
            val decidedRight = t.code == l.target; val plainRight = static[k] == l.target
            if (!decidedRight) add(pos, dg, pg, TapPosition.WRONG)
            if (plainRight && !decidedRight) add(pos, dg, pg, TapPosition.HARM)
            if (decidedRight && !plainRight) add(pos, dg, pg, TapPosition.HELP)
        }
        for ((n, v) in acc) job.count(n, v)
    }
}
