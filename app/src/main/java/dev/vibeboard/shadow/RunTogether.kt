// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.engine.decode.DecodeResult
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.LiveParams

/**
 * Run-together words (setting vb_eager_split, docs/engine-decoder.md section "Run-together words"): the two numbers-only counters that measure how often a space is never
 * tapped, which no other counter sees (words.missed_space counts the taps that landed on a letter; spacefix.decoder_split.omit only the ones the keyboard repaired).
 *
 *  - `spacemiss.hand_glued`: +1 when the user types a Space inside a word that is composing with the cursor in its middle (a word re-opened by a tap or Backspace) and the two parts are
 *    both words of the main dictionary of at least two letters while the whole is not a dictionary word: the hand fix of a space that was never tapped or was lost.
 *  - `spacemiss.glued_suspect.d0_3` / `.d3_6` / `.d6_12`: +1 per committed token that is not a dictionary word (main or the user's), that the decoder kept as typed, and that has a reading as two
 *    words that are both common (unigram log probability of at least [LiveParams.EAGER_SPLIT_MIN_LP]) which was 0-3, 3-6 or 6-12 nats short of the unknown-string margin
 *    ([LiveParams.UNKNOWN_MARGIN_NGRAM], decoder nats; whatever the setting is). An upper bound: names and brands made of two common words are counted too.
 * The denominator is the labeled words total (words.* counters). Nothing but a number is kept: no text, no length, no letter.
 */
object RunTogether {
    const val C_HAND_GLUED = "spacemiss.hand_glued"
    const val C_SUSPECT = "spacemiss.glued_suspect."
    /** the largest shortfall counted (decoder nats) */
    const val SUSPECT_MAX = 12.0

    /** the two parts [a] and [b] of a word cut by a Space: both known words of two letters or more (lower case a-z), the whole not a known word; [known]: main dictionary lookup */
    fun handGlued(a: String, b: String, known: (String) -> Boolean): Boolean {
        if (a.length < 2 || b.length < 2) return false
        val x = a.lowercase(); val y = b.lowercase()
        if (!x.all { it in 'a'..'z' } || !y.all { it in 'a'..'z' }) return false
        return known(x) && known(y) && !known(x + y)
    }

    /** [typed] was composing with the cursor after [cursorCodePoints] code points when a Space was typed; counts [C_HAND_GLUED] if the cut is a hand-glued fix */
    @JvmStatic fun onSpaceInsideWord(typed: String, cursorCodePoints: Int) {
        try {
            val n = typed.codePointCount(0, typed.length)
            if (cursorCodePoints <= 0 || cursorCodePoints >= n) return
            val c = typed.offsetByCodePoints(0, cursorCodePoints)
            if (handGlued(typed.substring(0, c), typed.substring(c), DecoderShadow::isLexiconWord)) dev.vibeboard.collect.VbCollect.countOnly(C_HAND_GLUED)
        } catch (_: Throwable) {}
    }

    /**
     * The counter suffix of a kept token that looks like two common words run together, or null: [r] is the decoder's result for the token (with the bundled n-gram: [ngram]),
     * [lexicon] the main lexicon. Only a typed string that is not a word, that the decoder kept, whose best two-word reading has two common words and is 0 to [SUSPECT_MAX] nats short.
     */
    fun suspectBin(r: DecodeResult, lexicon: Lexicon, ngram: Boolean): String? {
        if (!ngram || !r.literalUnknown || r.output != r.literal) return null
        val lit = r.ranked.firstOrNull { it.isLiteral } ?: return null
        var best: Double? = null
        for (h in r.ranked) {
            if (h.isLiteral || h.words != 2) continue
            val ws = h.text.split(' ')
            if (ws.size != 2 || ws.any { w -> val j = lexicon.indexOf(w); j < 0 || lexicon.lp[j] < LiveParams.EAGER_SPLIT_MIN_LP }) continue
            if (best == null || h.score > best) best = h.score
        }
        if (best == null) return null
        val shortfall = LiveParams.UNKNOWN_MARGIN_NGRAM - (best - lit.score)
        return when {
            shortfall <= 0.0 || shortfall > SUSPECT_MAX -> null
            shortfall <= 3.0 -> "d0_3"
            shortfall <= 6.0 -> "d3_6"
            else -> "d6_12"
        }
    }
}
