// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp

/**
 * The arithmetic of one word decision, laid out for the decision inspector (docs/engine-decoder.md, section "The decision inspector"). Nothing is recomputed from
 * the taps: every number is one the decision already had (the hypotheses' touch, n-gram and user's-words scores from the decoder, the model's whole-word scores
 * from the cascade's ticket), only multiplied by the weights that were in effect and added up. [Breakdown.output] is the rule's own decision; the tests check
 * that it equals what [CascadeRule.decide] (mixture) or [DecodeResult.output] (the decoder's rule) returned for the same hypotheses.
 *
 * Two rules exist. The mixture ([Rule.mixture]; the model's scores of the candidate set were there in time): total = touch + n-gram weight x background n-gram +
 * user weight x the user's-words part + model weight x the model's whole-word log probability, margin = base + the short-word extra (or the apostrophe margin
 * alone). The decoder's own rule ([Rule.decoder]; no model, not asked, or its answer was late): total = alpha x touch + the language model's score (background
 * and user's part at weight 1), margins of [DecoderParams].
 */
object DecisionBreakdown {
    /** what the model's term of a reading is */
    enum class ModelState { USED, NOT_ASKED, LATE, NO_MODEL, UNSCORED, PENDING,
        /** the model was not in play, and why (see dev.vibeboard.glue.ModelWhy): off or not installed, not loaded, loading, loaded but its context not ready, given up on */
        OFF, NOT_LOADED, LOADING, COLD, UNUSABLE }

    /**
     * The weights and margins in effect. [base]: the margin a one-word, non-apostrophe replacement needs; [split]: the decoder's rule only, a multi-word reading's
     * own margin (null: [base]); [short]: the extra margin of a typed string of one or two letters; [apostrophe]: the margin of a reading that differs from the
     * typed string by apostrophes only (no short extra).
     */
    class Rule(val mixture: Boolean, val touchW: Double, val ngramW: Double, val userW: Double, val modelW: Double,
               val base: Double, val split: Double?, val short: Double, val apostrophe: Double, val kindOfBase: String) {
        fun needFor(h: Hypothesis, literal: String): Double =
            if (norm(h.text) == norm(literal)) apostrophe else (if (h.words > 1 && split != null) split else base) + short
        /** what the margin of [h] is made of, for the table: "0.5 + 1.0 short", "apostrophe 1.3", "split 3.0" */
        fun partsFor(h: Hypothesis, literal: String): String =
            if (norm(h.text) == norm(literal)) "apostrophe ${nats(apostrophe)}" else (if (h.words > 1 && split != null) "split ${nats(split)}" else nats(base)) + (if (short != 0.0) " + ${nats(short)} short" else "")
        fun total(touch: Double, ngramBase: Double, userPart: Double, model: Double): Double = touchW * touch + ngramW * ngramBase + userW * userPart + modelW * model
    }

    fun mixtureRule(ngramW: Double, modelW: Double, userW: Double, margin: Double, shortMargins: DoubleArray, literal: String, apostrophe: Double = CascadeRule.MIX_APOSTROPHE_MARGIN) =
        Rule(true, 1.0, ngramW, userW, modelW, margin, null, CascadeRule.shortMargin(literal, shortMargins), apostrophe, "mixture margin")

    fun decoderRule(p: DecoderParams, r: DecodeResult): Rule =
        Rule(false, p.alpha, 1.0, 1.0, 0.0, if (r.literalUnknown) (p.unknownMargin ?: p.margin) else p.margin, p.splitMargin, p.shortMarginFor(r.literal), p.apostropheMargin,
            if (r.literalUnknown) "unknown-word margin" else "word margin")

    /** One reading. [model] is NaN where it has no value; [total] NaN where a factor is missing (so it cannot be compared). */
    class Row(val text: String, val words: Int, val isLiteral: Boolean, val bounds: String, val touch: Double, val ngram: Double, val user: Double,
              val model: Double, val modelState: ModelState, val rule: Rule, val total: Double, val lead: Double, val modelMs: Double = Double.NaN,
              /** the margin this reading needs over the typed string, and what it is made of (NaN, "" for the typed string itself) */
              val need: Double = Double.NaN, val needText: String = "",
              /** a reading in which a Backspace tap inside the word is the missed letter (Hypothesis.bksp): its touch term includes that prior over alpha */
              val bksp: Boolean = false) {
        val touchW get() = rule.touchW * touch
        val ngramW get() = rule.ngramW * ngram
        val userW get() = rule.userW * user
        val modelWeighted get() = if (modelState == ModelState.USED) rule.modelW * model else Double.NaN
    }

    class Breakdown(val rule: Rule, val rows: List<Row>, val literal: Row?, val best: Row?, val need: Double, val lead: Double, val replace: Boolean, val output: String?) {
        /** the literal, then the winner if it is another reading, then the best other readings: at most [alts] others, the best multi-word reading among them if there is one */
        fun shown(alts: Int = 5): List<Row> {
            val others = rows.filter { !it.isLiteral && it.text != literal?.text }
            val top = ArrayList(others.take(alts))
            val multi = others.firstOrNull { it.words > 1 }
            if (multi != null && multi !in top && top.isNotEmpty()) top[top.size - 1] = multi
            return listOfNotNull(literal) + top
        }
    }

    /**
     * The breakdown of [r]. Mixture: [set] and [lm] (the model's scores, one per hypothesis of [set], not finite = could not score it) are the cascade's;
     * readings outside [set] were not asked. Decoder's rule: [lm] and [set] may be given for information (state [late] / not used), null: [state] says why there is none.
     */
    fun of(r: DecodeResult, rule: Rule, set: List<Hypothesis>? = null, lm: DoubleArray? = null, state: ModelState = ModelState.NOT_ASKED, modelMs: Double = Double.NaN): Breakdown {
        val raw = ArrayList<Row>(r.ranked.size)
        for (h in r.ranked) {
            val i = set?.indexOfFirst { it === h } ?: -1
            val m = if (lm != null && i >= 0) lm[i] else Double.NaN
            val st = when {
                rule.mixture -> if (i < 0) ModelState.NOT_ASKED else if (m.isFinite()) ModelState.USED else ModelState.UNSCORED
                else -> if (lm != null && i < 0) ModelState.NOT_ASKED else state
            }
            val mv = if (m.isFinite()) m else Double.NaN
            val ngramBase = h.lmBase
            val userPart = h.lmLogProb - h.lmBase
            val total = if (!rule.mixture) h.score else if (st != ModelState.USED) Double.NaN else rule.total(h.touchLogLik, ngramBase, userPart, mv)   // the decoder's own score as it computed it
            raw += Row(h.text, h.words, h.isLiteral, h.bounds, h.touchLogLik, ngramBase, userPart, mv, st, rule, total, Double.NaN, modelMs,
                if (h.isLiteral) Double.NaN else rule.needFor(h, r.literal), if (h.isLiteral) "" else rule.partsFor(h, r.literal), h.bksp)
        }
        val order = raw.withIndex().sortedWith(compareByDescending<IndexedValue<Row>> { if (it.value.total.isNaN()) Double.NEGATIVE_INFINITY else it.value.total }.thenBy { it.index }).map { it.value }
        val lit = raw.firstOrNull { it.isLiteral }
        val rows = order.map { Row(it.text, it.words, it.isLiteral, it.bounds, it.touch, it.ngram, it.user, it.model, it.modelState, rule, it.total, if (lit != null) it.total - lit.total else Double.NaN, modelMs, it.need, it.needText, it.bksp) }
        val literal = rows.firstOrNull { it.isLiteral }
        // the replacement candidate: mixture = the best-scoring other reading the model scored (first of the set wins a tie, like CascadeRule); decoder = the best other reading
        var best: Row? = null
        if (rule.mixture) {
            for (h in r.ranked) {
                val i = set?.indexOfFirst { it === h } ?: -1
                if (i < 0 || h.isLiteral || h.text == r.literal || lm == null || !lm[i].isFinite()) continue
                val row = rows.first { it.text == h.text && !it.isLiteral }
                if (best == null || row.total > best.total) best = row
            }
        } else r.ranked.firstOrNull { !it.isLiteral && it.text != r.literal }?.let { h -> best = rows.first { it.text == h.text && !it.isLiteral } }
        if (literal == null || best == null || best.total.isNaN() || literal.total.isNaN()) return Breakdown(rule, rows, literal, best, Double.NaN, Double.NaN, false, if (literal != null) r.literal else null)
        val need = rule.needFor(r.ranked.first { it.text == best.text && !it.isLiteral }, r.literal)
        val lead = best.total - literal.total
        return Breakdown(rule, rows, literal, best, need, lead, lead > need, if (lead > need) best.text else r.literal)
    }

    private fun norm(s: String) = s.replace("'", "")

    /** nats with one decimal and a sign where it matters */
    fun nats(v: Double, signed: Boolean = false): String =
        if (v.isNaN()) "n/a" else if (v.isInfinite()) (if (v > 0) "inf" else "-inf") else String.format(Locale.ROOT, if (signed) "%+.1f" else "%.1f", v)

    /** "about 40 to 1" for a difference of [lead] nats in favor of the side the number is for (always at least 1 to 1) */
    fun odds(lead: Double): String {
        val a = abs(lead)
        if (a.isNaN()) return "odds unknown"
        val x = exp(a)
        return when {
            x < 1.15 -> "about even"
            x < 10 -> String.format(Locale.ROOT, "about %.1f to 1", x)
            x < 1000 -> "about ${Math.round(x / (if (x < 100) 1 else 10).toDouble()) * (if (x < 100) 1 else 10)} to 1"
            else -> "more than 1000 to 1"
        }
    }

    /** the one plain sentence above the table; [finalOut]: what was finally committed or would be (null: unknown); [lit]: the typed string */
    fun sentence(b: Breakdown, typed: String, finalOut: String?): String {
        val best = b.best
        if (b.literal == null) return "No reading of \"$typed\" to compare."
        if (best == null || b.need.isNaN()) return if (b.rows.none { !it.isLiteral }) "Kept as typed: the decoder found no other reading." else "Kept as typed: no other reading had every number needed to be compared (the model had not scored any)."
        val ruleOut = b.output
        val led = if (b.lead >= 0) "the best other reading, \"${best.text}\", led by ${nats(b.lead)}, needed more than ${nats(b.need)}"
            else "the best other reading, \"${best.text}\", was ${nats(-b.lead)} behind it and would need to lead by more than ${nats(b.need)}"
        val core = if (b.replace) "Replaced: \"${best.text}\" led by ${nats(b.lead)}, needed more than ${nats(b.need)}."
            else "Kept as typed: $led."
        return if (finalOut != null && ruleOut != null && finalOut.lowercase() != ruleOut.lowercase()) "$core Then the final text became \"$finalOut\" (a learned or blocked correction, or the keyboard's own explicit replacement)." else core
    }

    /**
     * Why [text] (an evaluated string, lower case) was not among the readings of [r], or null if it was. [eval] is [Decoder.evaluateWord]'s result for it.
     */
    fun whyNot(r: DecodeResult, eval: WordEval, lex: Lexicon, p: DecoderParams): String? {
        if (r.ranked.any { it.text == eval.text }) return null
        if (eval.touch == null) return eval.touchWhy ?: "its taps cannot be aligned"
        val ws = eval.text.split(' ')
        val missing = ws.filter { lex.indexOf(it) < 0 && !(eval.userWords?.let { u -> u.indexOf(it) >= 0 } ?: false) }
        if (missing.isNotEmpty()) return if (ws.size == 1) "not in any dictionary (the decoder proposes dictionary words, the user's words and the typed string only)"
            else "\"${missing.first()}\" is not in any dictionary (readings of several words use dictionary words only)"
        if (ws.size > 1) {
            val bestOne = r.ranked.filter { it.words == 1 && lex.indexOf(it.text) >= 0 }.maxOfOrNull { p.alpha * it.touchLogLik + lex.lp[lex.indexOf(it.text)] }
            val mine = p.alpha * eval.touch + ws.sumOf { lex.lp[lex.indexOf(it).coerceAtLeast(0)] }
            return if (bestOne != null && mine < bestOne - p.segPrune) "pruned by the search: its touch + unigram score is ${nats(bestOne - mine)} behind the best one-word reading (readings further behind than ${nats(p.segPrune)} are dropped)"
                else "pruned by the search: only the best ${p.segTopK} readings of several words are kept"
        }
        val kept = r.ranked.filter { it.words == 1 && lex.indexOf(it.text) >= 0 }
        val key = kept.map { it.touchLogLik + lex.lp[lex.indexOf(it.text)] }.sortedDescending()
        val mine = eval.touch + lex.lp[lex.indexOf(eval.text)]
        val byTouch = kept.map { it.touchLogLik }.sortedDescending()
        val cut = if (key.size >= p.topK) key[p.topK - 1] else null
        val tcut = if (byTouch.size >= p.touchTopK) byTouch[p.touchTopK - 1] else null
        return if (cut != null && mine < cut && (tcut == null || eval.touch < tcut))
            "cut at the shortlist: the decoder keeps the best ${p.topK} words by touch + unigram and the best ${p.touchTopK} by touch alone; this word's touch + unigram is ${nats(mine)}, the ${p.topK}th kept is ${nats(cut)}"
        else "dropped by the beam search over the dictionary (it keeps the most promising partial readings at each tap, beam ${p.beam}); its alignment itself scores ${nats(eval.touch)}"
    }
}

/**
 * [Decoder.evaluateWord]: the decoder's own numbers for a string typed into the inspector, against the taps of a decision. [touch]: log-likelihood of the taps given the
 * string (one word: the decoder's search over that word with its insertion, omission, swap and spelling moves; several words: the same per word with a boundary as a
 * tap read as a space or a space never tapped); null with [touchWhy] if it cannot be aligned. [lmLogProb], [lmBase]: the language model's score with and without the user's part.
 */
class WordEval(val text: String, val words: Int, val touch: Double?, val touchWhy: String?, val bounds: String, val lmLogProb: Double, val lmBase: Double,
               val inLexicon: Boolean, val userWords: Lexicon?)
