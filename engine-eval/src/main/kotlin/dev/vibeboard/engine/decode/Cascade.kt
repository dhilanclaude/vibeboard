// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import kotlin.math.abs

/** Per system: how many tokens needed the model, how many scoring calls (one call = one context, a set of strings) and strings it made. */
object LmCounts {
    class C { var tokens = 0L; var words = 0L; var asked = 0L; var calls = 0L; var strings = 0L; var cur = 0L }
    private val m = java.util.TreeMap<String, C>()
    fun of(label: String) = m.getOrPut(label) { C() }
    fun counted(s: EvalSystem): EvalSystem = EvalSystem(s.label) { t, ctx ->
        val c = of(s.label); val before = c.calls
        val r = s.run(t, ctx)
        c.tokens++; c.words += t.intended.size; if (c.calls > before) c.asked++
        r
    }
    fun suffix(label: String): String { val c = m[label] ?: return ""; return ";m_tokens=${c.tokens};m_words=${c.words};m_asked=${c.asked};m_calls=${c.calls};m_strings=${c.strings}" }
}

class CountingLm(private val inner: LanguageModel, private val label: String) : LanguageModel {
    override val name get() = inner.name
    override fun score(context: List<String>, candidates: List<String>): DoubleArray {
        val c = LmCounts.of(label); c.calls++; c.strings += candidates.size
        return inner.score(context, candidates)
    }
}

/**
 * Cascade: decoder [d1] (trigram) decides; when it is unsure the model [lm2] rescores the top [k] hypotheses and the literal, and the decision rule
 * (margin over the literal) is applied again with the model's scores. Unsure = the best hypothesis is less than [tu] nats above the runner-up, or the best
 * non-literal hypothesis is within [t] nats of the margin that decides about the literal (on either side). [ask]: when the model is asked: "unsure" (the cascade), "oov" (the literal is not a lexicon word), "oovunsure" (either), "always". [w]: the language-model term of the second decision is w x the model + (1 - w) x the decoder's own (n-gram and out-of-lexicon prior); 1 = the model alone.
 */
class Cascade(private val d1: Decoder, private val lm2: LanguageModel, private val p1: DecoderParams, private val alpha2: Double, private val margin2: Double,
              private val apos2: Double, private val t: Double, private val k: Int, private val tu: Double, private val ask: String = "unsure", private val w: Double = 1.0,
              /** the rule when the model was asked only because the literal is unknown (not unsure): weight, touch weight, margin */
              private val wOov: Double = w, private val alphaOov: Double = alpha2, private val marginOov: Double = margin2) {
    private fun norm(s: String) = s.replace("'", "")
    /** the second decision by the mixture of rule version 4 (CascadeRule.decide) instead of [w] / [alpha2] / [margin2] */
    var mix = false

    fun run(tok: SimToken, ctx: List<String>): Pair<String, List<String>> {
        val r = d1.decode(tok.xs, tok.ys, ctx)
        val h = r.ranked
        if (h.isEmpty()) return Pair(r.output, r.top(3))
        val lit = h.first { it.isLiteral }
        val bestOther = h.firstOrNull { !it.isLiteral && it.text != r.literal }
        val runner = if (h.size >= 2) h[0].score - h[1].score else Double.POSITIVE_INFINITY
        var unsure = runner < tu
        if (bestOther != null) {
            val need = if (norm(bestOther.text) == norm(r.literal)) p1.apostropheMargin else if (r.literalUnknown) (p1.unknownMargin ?: p1.margin) else p1.margin
            if (abs(bestOther.score - lit.score - need) < t) unsure = true
        }
        val asked = when (ask) { "always" -> true; "oov" -> r.literalUnknown; "oovunsure" -> r.literalUnknown || unsure; else -> unsure }
        if (!asked) return Pair(r.output, r.top(3))
        val set = ArrayList<Hypothesis>(); set.addAll(h.take(k)); if (set.none { it.isLiteral }) set += lit
        val lm = DoubleArray(set.size)
        val single = set.indices.filter { set[it].words == 1 }
        if (single.isNotEmpty()) { val s = lm2.score(ctx, single.map { set[it].text }); for ((j, i) in single.withIndex()) lm[i] = s[j] }
        for (i in set.indices) if (set[i].words == 2) {
            val (a, b) = set[i].text.split(' ')
            lm[i] = lm2.score(ctx, listOf(a))[0] + lm2.score(ctx + a, listOf(b))[0]
        }
        if (mix) {
            val ms = DoubleArray(set.size) { CascadeRule.mixScore(set[it].touchLogLik, set[it].lmLogProb, lm[it]) }
            return Pair(CascadeRule.decide(set, r.literal, lm) ?: r.output, set.indices.sortedByDescending { ms[it] }.take(3).map { set[it].text })
        }
        val (ww, aa, mm) = if (unsure) Triple(w, alpha2, margin2) else Triple(wOov, alphaOov, marginOov)
        val sc = DoubleArray(set.size) { (if (ww >= 1.0) lm[it] else ww * lm[it] + (1 - ww) * set[it].lmLogProb) + aa * set[it].touchLogLik }
        val order = set.indices.sortedByDescending { sc[it] }
        val li = set.indexOfFirst { it.isLiteral }
        val bi = order.firstOrNull { !set[it].isLiteral && set[it].text != r.literal }
        var out = r.literal
        if (bi != null) {
            val need = if (norm(set[bi].text) == norm(r.literal)) apos2 else mm
            if (sc[bi] - sc[li] > need) out = set[bi].text
        }
        return Pair(out, order.take(3).map { set[it].text })
    }
}

/**
 * The model with a differently capitalised context (end-to-end runs). Modes: a raw lower case (I forms by rule), b rule-based (sentence start, I forms,
 * days and months), c model-chosen (variant of each committed word that the model finds most probable given the context so far, with [margin] nats
 * needed for a capital), d the original capitalisation where [cased] knows the sentence (else rule-based). A sentence starts with an empty context.
 * Candidates are scored in lower case, but as I forms and, except in mode a, capitalised at a sentence start; [candBest]: best of lower / Title.
 */
class CaseLm(private val real: RealLm, private val mode: Char, private val margin: Double? = null, private val cased: Map<String, List<String>>? = null,
             private val candBest: Boolean = false) : LanguageModel {
    override val name = "real-$mode"
    private val memo = HashMap<String, List<String>>()
    private val NAMES = setOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "january", "february", "april", "june", "july", "september", "october", "november", "december")
    private fun title(w: String) = LmExpMain.title(w)

    private fun ctxCased(ctx: List<String>): List<String> {
        if (ctx.isEmpty()) return emptyList()
        val key = ctx.joinToString(" ")
        memo[key]?.let { return it }
        if (mode == 'd') cased?.get(key)?.let { memo[key] = it; return it }
        val prev = ctxCased(ctx.dropLast(1)); val w = ctx.last()
        val form = when {
            ctx.size == 1 && mode != 'a' -> LmExpMain.iForm(w) ?: title(w)
            LmExpMain.iForm(w) != null -> LmExpMain.iForm(w)!!
            mode == 'b' || mode == 'd' -> if (w in NAMES) title(w) else w
            mode == 'c' -> {
                val vs = ArrayList<String>(); vs += w; vs += title(w)
                if (w.length in 2..5 && w.all { it in 'a'..'z' } && w.uppercase() != title(w)) vs += w.uppercase()
                val s = real.score(prev, vs)
                var bi = 0
                for (j in 1 until vs.size) if (s[j] > s[bi]) bi = j
                if (bi != 0 && (margin == null || s[bi] - s[0] >= margin)) vs[bi] else w
            }
            else -> w
        }
        val r = prev + form; memo[key] = r
        if (memo.size > 400_000) memo.clear()
        return r
    }

    override fun score(context: List<String>, candidates: List<String>): DoubleArray {
        val cc = ctxCased(context)
        val start = context.isEmpty() && mode != 'a'
        fun low(c: String) = LmExpMain.iForm(c) ?: if (start) title(c) else c
        if (!candBest) return real.score(cc, candidates.map { low(it) })
        val both = candidates.flatMap { listOf(low(it), LmExpMain.iForm(it) ?: title(it)) }
        val s = real.score(cc, both)
        return DoubleArray(candidates.size) { maxOf(s[2 * it], s[2 * it + 1]) }
    }
}

/** `LmExpMain sim key=value...`: EvalMain's `run` with the model's capitalised variants as language models real (plain), realb, realc, realc1, realc2, reald and the "+" ones. */
fun lmExpSim(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val real = RealLm(System.getProperty("vb.llm.lib")!!, System.getProperty("vb.llm.model")!!, (System.getProperty("vb.llm.threads") ?: "4").toInt())
    val cased: Map<String, List<String>>? = a["cased"]?.let { f ->
        val m = HashMap<String, List<String>>()
        File(f).forEachLine { l ->
            val t = l.split('\t'); if (t.size != 2) return@forEachLine
            val lw = t[0].split(' '); val cw = t[1].split(' ')
            if (lw.size != cw.size) return@forEachLine
            for (n in 1..lw.size) m.putIfAbsent(lw.subList(0, n).joinToString(" "), cw.subList(0, n))
        }
        m
    }
    val extra = mapOf<String, LanguageModel>("real" to real, "reala" to CaseLm(real, 'a'), "realb" to CaseLm(real, 'b'), "realc" to CaseLm(real, 'c'), "realc1" to CaseLm(real, 'c', 1.0),
        "realc2" to CaseLm(real, 'c', 2.0), "reald" to CaseLm(real, 'd', null, cased),
        "realb+" to CaseLm(real, 'b', candBest = true), "realc+" to CaseLm(real, 'c', candBest = true), "realc1+" to CaseLm(real, 'c', 1.0, candBest = true),
        "reald+" to CaseLm(real, 'd', null, cased, true))
    runShard(args, extra)
    System.out.flush(); System.err.flush(); Runtime.getRuntime().halt(0)
}
