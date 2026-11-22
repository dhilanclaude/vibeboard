// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import android.os.Looper
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.CaseUtil
import dev.vibeboard.engine.decode.Decoder
import dev.vibeboard.engine.decode.DecoderParams
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.UnigramLm

/**
 * What the word decoder decided for the composing token: [keep] the typed string, or replace it by [word] (one word, or two with a space when it
 * hypothesises a hidden space); [alternatives] are its next-best words for the strip.
 */
class LiveDecision(val keep: Boolean, val word: String?, val alternatives: List<String>)

/**
 * The decoder as the autocorrect decision (setting vb_decoder_corrects, experimental, off by default). Called by Suggest on the main thread whenever
 * suggestions for a composing word are computed, so the strip always shows what Space will do. Uses the unigram model of the phone lexicon, the live
 * touch model and the operating point that the dev-text sweep found for the unigram decoder (alpha 1.6, margin 3 nats, apostrophe margin 3). The
 * result is null, and the keyboard's own decision stands, whenever the token cannot be decoded: the taps do not spell the composing text (an apostrophe or
 * popup letter, pasted text), the word was resumed, there is no lexicon yet, the layout lacks letters, or there are fewer than [MIN_TAPS] taps.
 */
object LiveDecoder {
    const val ALPHA = 1.6
    const val MARGIN = 3.0
    const val APOSTROPHE_MARGIN = 3.0
    const val BEAM = 32
    const val MIN_TAPS = 2
    private const val ALTERNATIVES = 2

    private var decoder: Decoder? = null
    private var decoderLex: Lexicon? = null
    private var decoderTouch: ShadowTouchModel? = null

    /** the token for which the latest decision was made by the decoder (main thread), for the log */
    private var decidedTyped: String? = null
    @Volatile var decisions = 0L; private set

    /** whether the decoder made the live decision for [typed] (read when the word is committed) */
    fun decidedFor(typed: String): Boolean = DecoderShadow.liveCorrects && decidedTyped != null && decidedTyped == typed

    fun decide(typed: String): LiveDecision? {
        decidedTyped = null
        if (!DecoderShadow.liveCorrects || typed.length < MIN_TAPS) return null
        try {
            if (Looper.myLooper() !== Looper.getMainLooper()) return null    // the collector's buffers belong to the main thread
            val taps = VbCollect.composingTaps(typed) ?: return null
            if (taps.size < MIN_TAPS) return null
            val g = taps[0].geometry
            if (taps.any { it.geometry.profile != g.profile }) return null
            val st = DecoderShadow.liveState(g) ?: return null
            var d = decoder
            if (d == null || decoderLex !== st.lexicon || decoderTouch !== st.touch) {
                d = Decoder(st.lexicon, st.touch.model, UnigramLm(st.lexicon, st.chars),
                    DecoderParams(alpha = ALPHA, margin = MARGIN, apostropheMargin = APOSTROPHE_MARGIN, beam = BEAM, moves = st.touch.moves))
                decoder = d; decoderLex = st.lexicon; decoderTouch = st.touch
            }
            val xs = DoubleArray(taps.size) { taps[it].x.toDouble() }; val ys = DoubleArray(taps.size) { taps[it].y.toDouble() }
            val t0 = System.nanoTime()
            val r = d.decode(xs, ys, emptyList())
            Timing.record("decoder_live", (System.nanoTime() - t0) / 1e6f, taps.size)
            if (r.ranked.isEmpty()) return null
            decisions++
            decidedTyped = typed
            val others = r.ranked.filter { !it.isLiteral && it.text != r.output }.map { it.text }.take(ALTERNATIVES)
            if (r.output == r.literal) return LiveDecision(true, null, others)
            return LiveDecision(false, CaseUtil.apply(typed, r.output), others.map { CaseUtil.apply(typed, it) })
        } catch (_: Throwable) {
            Timing.record("decoder_live_failed", 0f, 1)
            return null
        }
    }

    fun reset() { decoder = null; decoderLex = null; decoderTouch = null; decidedTyped = null }
}
