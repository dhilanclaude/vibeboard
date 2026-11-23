// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.PrintWriter
import kotlin.math.abs
import kotlin.random.Random

/**
 * Short words (docs/engine-decoder.md, section "Short words"): a feature dump like [FeatureDump] with what a replay of the short-word rules needs, one
 * tab-separated line per token (public text only: the lines carry no text):
 * `taps literalUnknown literalLetters intendedLetters intendedClass typedCorrect bonusApplied target literal decoderOut unsure hidden ctxWords modelMs chatLetter`, then per
 * hypothesis of the set (the decoder's top [k] and the literal) `touch,lm,lmBase,model,words,aposOnly,isLiteral,sameAsLiteral,letters`.
 * intendedClass: 0 a lexicon word, 1 a string that must stay ([ShortWords.KEEP]: chat abbreviations and interjections), 2 a single letter other than a / i,
 * 3 another out-of-lexicon string (names, slang). bonusApplied: the literal's language-model score carries [DecoderParams.shortUnknownBonus].
 * The decoder decides as usual (its output is the system's output, so the context evolves as with the decoder alone); the model scores the set of every token.
 */
class ShortDump(private val d1: Decoder, private val lm2: LanguageModel, private val p1: DecoderParams, private val k: Int, private val t: Double,
                private val lex: Lexicon, private val out: PrintWriter) {
    private fun norm(s: String) = s.replace("'", "")

    fun run(tok: SimToken, ctx: List<String>): Pair<String, List<String>> {
        val r = d1.decode(tok.xs, tok.ys, ctx)
        val h = r.ranked
        if (h.isEmpty()) return Pair(r.output, r.top(3))
        val lit = h.first { it.isLiteral }
        val bestOther = h.firstOrNull { !it.isLiteral && it.text != r.literal }
        var unsure = h.size >= 2 && h[0].score - h[1].score < t
        if (bestOther != null) {
            val need = if (norm(bestOther.text) == norm(r.literal)) p1.apostropheMargin else if (r.literalUnknown) (p1.unknownMargin ?: p1.margin) else p1.margin
            if (abs(bestOther.score - lit.score - need) < t) unsure = true
        }
        val set = ArrayList<Hypothesis>(); set.addAll(h.take(k)); if (set.none { it.isLiteral }) set += lit
        val lm = DoubleArray(set.size)
        val m0 = System.nanoTime()
        val single = set.indices.filter { set[it].words == 1 }
        if (single.isNotEmpty()) { val s = lm2.score(ctx, single.map { set[it].text }); for ((j, i) in single.withIndex()) lm[i] = s[j] }
        for (i in set.indices) if (set[i].words >= 2) {
            val ws = set[i].text.split(' '); var c = ctx; var s = 0.0
            for (w in ws) { s += lm2.score(c, listOf(w))[0]; c = c + w }
            lm[i] = s
        }
        val modelMs = (System.nanoTime() - m0) / 1e6
        val li = set.indexOfFirst { it.isLiteral }
        val target = set.indexOfFirst { it.text == tok.text }
        val di = if (r.output == r.literal) li else set.indexOfFirst { it.text == r.output }
        val intended = tok.text
        val cls = when {
            tok.intended.size != 1 -> 0
            intended in ShortWords.KEEP -> 1
            intended.length == 1 && intended != "a" && intended != "i" -> 2
            lex.indexOf(intended) < 0 -> 3
            else -> 0
        }
        val typedCorrect = tok.hiddenSpaces == 0 && norm(r.literal) == norm(intended)
        val litLetters = r.literal.count { it.isLetter() }
        val bonus = p1.shortUnknownBonus != 0.0 && r.literal.length <= p1.shortUnknownMaxLen && lex.indexOf(r.literal) < 0
        val sb = StringBuilder()
        sb.append(tok.xs.size).append('\t').append(if (r.literalUnknown) 1 else 0).append('\t').append(litLetters).append('\t').append(intended.count { it.isLetter() })
            .append('\t').append(cls).append('\t').append(if (typedCorrect) 1 else 0).append('\t').append(if (bonus) 1 else 0)
            .append('\t').append(target).append('\t').append(li).append('\t').append(di).append('\t').append(if (unsure) 1 else 0)
            .append('\t').append(tok.hiddenSpaces).append('\t').append(ctx.size).append('\t').append("%.2f".format(modelMs))
            .append('\t').append(if (r.literal in PhoneLexicon.CHAT_LETTERS) 1 else 0)
        for ((i, x) in set.withIndex()) {
            val apos = !x.isLiteral && x.text != r.literal && norm(x.text) == norm(r.literal)
            sb.append('\t').append("%.3f,%.3f,%.3f,%.3f,%d,%d,%d,%d,%d".format(x.touchLogLik, x.lmLogProb, x.lmBase, lm[i], x.words, if (apos) 1 else 0,
                if (x.isLiteral) 1 else 0, if (!x.isLiteral && x.text == r.literal) 1 else 0, x.text.count { it.isLetter() }))
        }
        synchronized(out) { out.println(sb) }
        return Pair(r.output, r.top(3))
    }
}

object ShortWords {
    /** Short strings a typist means as typed: the phone lexicon's chat abbreviations, interjections, and a few more (none of them single letters). */
    val KEEP: Set<String> = (PhoneLexicon.CHAT_WORDS.map { it.first } + listOf("hm", "hmm", "mm", "mhm", "ah", "oh", "eh", "uh", "um", "ya", "yo", "ha", "haha",
        "kk", "ok", "ur", "gg", "wb", "xd", "ffs", "ofc", "tf", "af", "dm", "pm", "bf", "gf", "bro", "lil")).toSet()

    /** must-stay strings injected by [inject]: interjections and abbreviations, and single letters used as variables or initials */
    val INJECT: List<String> = listOf("idk", "tbh", "ok", "hm", "hmm", "lol", "ty", "np", "jk", "rn", "bc", "omg", "btw", "ur", "ya", "kk", "gg", "ofc", "tf", "xd",
        "uh", "um", "oh", "ah", "mm", "ha") + "bcdefghjklmnopqrstuvwxyz".map { it.toString() }

    /** With probability [rate] per sentence, a random word of the sentence is replaced by a random string of [INJECT] (its out-of-lexicon flag set from [lex]). */
    fun inject(t: Eval.Text, rate: Double, seed: Long, lex: Lexicon): Eval.Text {
        if (rate <= 0.0) return t
        val rnd = Random(seed * 977 + 13)
        val sents = ArrayList<List<String>>(t.sentences.size); val ool = ArrayList<BooleanArray>(t.sentences.size)
        for ((si, s) in t.sentences.withIndex()) {
            if (s.isNotEmpty() && rnd.nextDouble() < rate) {
                val k = rnd.nextInt(s.size); val w = INJECT[rnd.nextInt(INJECT.size)]
                val ns = s.toMutableList(); ns[k] = w
                val fl = t.ool[si].copyOf(); fl[k] = w !in lex
                sents += ns; ool += fl
            } else { sents += s; ool += t.ool[si] }
        }
        return Eval.Text(sents, ool, t.naturalOolShare, t.injectedShare)
    }
}
