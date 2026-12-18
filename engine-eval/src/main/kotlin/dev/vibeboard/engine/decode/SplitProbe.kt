// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.Random

/**
 * `EvalMain run ... probe=FILE`: one typed token per line, "previous words|typed string|what was meant" (clean taps at the key centers), decoded by the live decoder; prints
 * the ranked hypotheses with every term of the decision: the language model's score, the touch term x alpha (it holds the omitted-space prior ln pOmitSpace for a
 * glued pair), the lead over the typed string and the margin the rule needs (class margin + short-word margin), and the cascade's output when [casc] is given
 * with the model's own whole-word scores of the typed string and of the best split.
 */
fun splitProbe(file: String, sim: Simulator, dec: Decoder, p: DecoderParams, lexUnkMass: Double, lm2: LanguageModel?, casc: Cascade?) {
    val rnd = Random(1)
    val alpha = p.alpha
    println("PROBE alpha=$alpha margin=${p.margin} unknownMargin=${p.unknownMargin} shortMargins=${p.shortMargins.toList()} pOmitSpace=${p.pOmitSpace} ln(pOmitSpace)*alpha=%.2f ln(unkMass)=%.2f shortUnknownBonus=${p.shortUnknownBonus} (<= ${p.shortUnknownMaxLen} letters) splitMargin=${p.splitMargin}".format(Math.log(p.pOmitSpace) * alpha, Math.log(lexUnkMass)))
    for (line in File(file).readLines()) {
        val parts = line.split("|")
        if (parts.size < 2 || line.startsWith("#")) continue
        val ctx = parts[0].trim().split(" ").filter { it.isNotEmpty() }
        val typed = parts[1].trim()
        val meant = parts.getOrNull(2)?.trim() ?: ""
        val (xs, ys) = sim.typeLettersImpl(typed, rnd, true)
        val r = dec.decode(xs, ys, ctx)
        val lit = r.ranked.first { it.isLiteral }
        val need0 = (if (r.literalUnknown) (p.unknownMargin ?: p.margin) else p.margin)
        val need = need0 + p.shortMarginFor(r.literal)
        println("CASE\t[${ctx.joinToString(" ")}] $typed (meant: $meant)\tliteral unknown=${r.literalUnknown}\tneed=%.2f (class margin %.2f + short %.2f)\tdecoder output=${r.output}".format(need, need0, p.shortMarginFor(r.literal)))
        var shown = 0
        for (h in r.ranked) {
            if (shown >= 5 && !h.isLiteral) continue
            shown++
            println("  %-22s words=%d lm=%8.2f (base %8.2f) touch=%8.2f alpha*touch=%8.2f score=%8.2f lead=%7.2f %s".format(h.text, h.words, h.lmLogProb, h.lmBase, h.touchLogLik, alpha * h.touchLogLik, h.score, h.score - lit.score, if (h.isLiteral) "<- typed string" else if (h.score - lit.score > need) "beats the margin" else "below the margin by %.2f".format(need - (h.score - lit.score))))
        }
        for (h in r.ranked.filter { it.words >= 4 }.take(8)) println("  [4+] %-40s words=%d lm=%8.2f alpha*touch=%8.2f score=%8.2f lead=%7.2f bounds=%s".format(h.text, h.words, h.lmLogProb, alpha * h.touchLogLik, h.score, h.score - lit.score, h.bounds))
        val split = r.ranked.firstOrNull { it.words > 1 }
        if (split != null) {
            println("  best split %-14s: d lm=%.2f, d alpha*touch=%.2f (of which the omitted-space prior %.2f), lead=%.2f, need=%.2f, short = %.2f" .format("\"" + split.text + "\"", split.lmLogProb - lit.lmLogProb, alpha * (split.touchLogLik - lit.touchLogLik), Math.log(p.pOmitSpace) * alpha, split.score - lit.score, need, p.shortMarginFor(r.literal)))
        }
        if (casc != null) {
            val tok = SimToken(listOf(typed), xs, ys, 0, 0)
            val out = casc.run(tok, ctx).first
            var extra = ""
            if (lm2 != null && split != null && split.words == 2) {
                // as Cascade.run scores them: the typed string as one word after the context, the split as its two words one after the other
                val (a, b) = split.text.split(' ')
                val lt = lm2.score(ctx, listOf(lit.text))[0]
                val ls = lm2.score(ctx, listOf(a))[0] + lm2.score(ctx + a, listOf(b))[0]
                val mt = CascadeRule.mixScore(lit.touchLogLik, lit.lmLogProb, lt)
                val ms = CascadeRule.mixScore(split.touchLogLik, split.lmLogProb, ls)
                extra = " | model log probability: typed %.2f, split %.2f (split - typed = %.2f); mixture score typed %.2f, split %.2f (split - typed = %.2f)".format(lt, ls, ls - lt, mt, ms, ms - mt)
            }
            println("  with the model (cascade, mixture rule): output=$out$extra")
        }
    }
}
