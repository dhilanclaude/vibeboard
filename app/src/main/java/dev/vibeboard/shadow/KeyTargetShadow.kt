// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.KeyTargetHook
import dev.vibeboard.collect.KeyTargetJob
import dev.vibeboard.collect.KeyTargetTally
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.Timing
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.decode.Decoder
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.NgramAsset
import dev.vibeboard.engine.decode.PriorRule
import dev.vibeboard.engine.decode.SubtreeMass
import kotlin.math.floor

/**
 * The key-target shadow (numbers only, see [KeyTargetTally]): what context-aware key targets (setting vb_key_priors) would have done to the taps of a
 * labelled word, or with the setting on, what the plain targets would have done.
 *
 * Setting off: when the word is final the collector hands over its taps and labels ([evaluate], main thread, constant work); the decoder's thread then
 * computes the prior of every tap of the word as the setting would have had it when the tap was made (the taps before it in the word, the previous words
 * Suggest noted for it, the live decoder's lexicon, n-gram, touch model and user words, [KeyPriors.PARAMS]) in one search over the word's taps
 * ([Decoder.keyPriorsOfPrefixes]), applies [PriorRule] with [KeyPriors.RULE] at each tap, and counts. It has its own decoder: nothing the live
 * decision, the key prior or the shadow decoder hold is touched, and nothing runs on the path that handles a key. Its time is the timing stage
 * `key_shadow` (n = taps of the word); a rebuild of its decoder is `key_shadow_build`.
 *
 * Setting on: the touch remembered the static rule's key where the prior changed it, so the counts are made at once from the taps (no computation).
 */
object KeyTargetShadow : KeyTargetHook {
    /** tests: the thread of the latest computation, and how many words were computed */
    @Volatile @JvmField var lastRunThread: Thread? = null
    @Volatile @JvmField var computed = 0L

    /** the previous words of the word, as Suggest noted them for the shadow decoder (a reference; the switch on needs nothing) */
    override fun capture(typed: String): Any? = if (KeyPriors.enabled) null else LiveDecoder.shadowNoteFor(typed)

    override fun evaluate(job: KeyTargetJob) {
        if (job.taps.any { it.priorState != KeyPriors.NOT_IN_PLAY }) {
            // the prior was in play for this word: the other rule is the static one, which every touch remembered
            KeyTargetTally.count(job, KeyTargetTally.staticCodes(job), KeyTargetTally.MODE_ON)
            return
        }
        if (KeyPriors.enabled || !DecoderShadow.enabled) return
        DecoderShadow.executor.execute { compute(job) }
    }

    // ---- decoder thread only
    private var decoder: Decoder? = null
    private var decoderLex: Lexicon? = null
    private var decoderTouch: ShadowTouchModel? = null
    private var decoderAsset: NgramAsset? = null
    private var mass: SubtreeMass? = null
    private var candsOf: KeyboardGeometry? = null
    private var cands = IntArray(0)

    private fun compute(job: KeyTargetJob) {
        try {
            lastRunThread = Thread.currentThread()
            val taps = job.taps
            val g = taps[0].geometry
            if (taps.any { it.geometry.profile != g.profile }) { job.count(KeyTargetTally.NO_STATE, 1); return }
            val st = DecoderShadow.shadowState(g) ?: run { job.count(KeyTargetTally.NO_STATE, 1); return }
            val d = decoderFor(st)
            val t0 = System.nanoTime()
            val note = job.captured as? LiveDecoder.ShadowNote
            if (note == null) job.count(KeyTargetTally.NO_NOTE, 1)
            // as the key prior asks: the previous words only with the n-gram, the user words of the keyboard's dictionaries
            val context = if (st.asset != null && note?.ngram != null) LiveDecoder.contextFrom(note.ngram.extractPrevWordsContextArray()) else emptyList()
            d.userWords = note?.user?.let { try { DecoderShadow.userWords(st.lexicon, it) } catch (_: Throwable) { null } }
            val xs = DoubleArray(taps.size) { taps[it].x.toDouble() }; val ys = DoubleArray(taps.size) { taps[it].y.toDouble() }
            val literal = buildString { for (t in taps) appendCodePoint(t.code) }
            val priors = d.keyPriorsOfPrefixes(xs, ys, context, mass!!, KeyPriors.PARAMS, literal)
            val kg = st.touch.model.geometry
            val c = candsFor(kg)
            val b = IntArray(job.labels.size) { k ->
                val s = job.states[k]
                if (s < 0 || s >= priors.size) Tap.NO_CODE else decide(job.labels[k].tap, priors[s], st, kg, c)
            }
            Timing.record("key_shadow", (System.nanoTime() - t0) / 1e6f, taps.size)
            computed++
            KeyTargetTally.count(job, b, KeyTargetTally.MODE_OFF)
        } catch (_: Throwable) {
            Timing.record("key_shadow_failed", 0f, 1)
            try { job.count(KeyTargetTally.FAILED, 1) } catch (_: Throwable) {}
        }
    }

    /** The key the prior rule gives the tap [t], as [KeyPriors.decide] does on the key detector: the integer touch point, the printed (stock) key under it, the static key. */
    private fun decide(t: Tap, prior: KeyPrior, st: LiveState, kg: KeyboardGeometry, cands: IntArray): Int {
        val x = floor(t.x.toDouble()); val y = floor(t.y.toDouble())
        val printed = if (t.stockCode != Tap.NO_CODE) (kg.byCode[t.stockCode] ?: return t.code) else kg.printedKey(x, y)
        return PriorRule.decide(x, y, t.code, printed, prior, st.touch.model, cands, KeyPriors.RULE)
    }

    private fun candsFor(kg: KeyboardGeometry): IntArray {
        if (candsOf !== kg) { cands = kg.keys.filter { it.isLetter || it.isDigit || it.code == 32 }.map { it.code }.toIntArray(); candsOf = kg }
        return cands
    }

    private fun decoderFor(st: LiveState): Decoder {
        var d = decoder
        if (d == null || decoderLex !== st.lexicon || decoderTouch !== st.touch || decoderAsset !== st.asset) {
            val t0 = System.nanoTime()
            d = LiveDecoder.newDecoder(st.lexicon, st.chars, st.touch, st.asset)
            mass = SubtreeMass.of(d.lm, st.lexicon, st.chars)
            decoder = d; decoderLex = st.lexicon; decoderTouch = st.touch; decoderAsset = st.asset
            Timing.record("key_shadow_build", (System.nanoTime() - t0) / 1e6f, 1)
        }
        return d
    }

    /** Lets go of the decoder (tests, and with the lexicon reset). Decoder thread, or when nothing runs. */
    fun reset() { decoder = null; decoderLex = null; decoderTouch = null; decoderAsset = null; mass = null; candsOf = null; cands = IntArray(0) }
}
