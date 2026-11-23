// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.engine.personal.PersonalLm
import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.personal.PersonalParams
import java.io.File
import java.util.Random

/**
 * `EvalMain mixstore`: the personal store and the mixture together (docs/engine-decoder.md, the section on the store's own term). One writer standing in for a
 * user ([user]: a text file of their messages, oldest first; public text, never part of the repository). The test text is [test] words from word [start] on;
 * the store learns the [hist] words right before it (every word kept, as in `EvalMain personal`). A simulated typist (standard geometry, generic touch model)
 * types the test text once; for every history size the live decoder decodes every token (the store as PersonalLm, its words in the user-word trie, a typed
 * string it knows protected), and the on-device model (lib/model as system properties, as `LmExpMain`) scores the cascade's candidate set (top 4 and the
 * typed string) with the true previous words of the sentence as context. One tab-separated line per token and history size, no text:
 * `hist tok ool hidden typedCorrect letters literal decoderOut ruleNow target` then per hypothesis of the set
 * `touch,lm,lmBase,model,words,aposOnly,isLiteral,sameAsLiteral,userWord,inLex` (ruleNow: index chosen by CascadeRule.decide as built; target: index of the
 * intended text, -1 if absent). Keys: data=DIR asset=FILE user=FILE out=FILE start=10000 test=3000 hist=0,1000,10000 seed=1 sd=0.30 perDay=1500 lm2=realb.
 */
fun mixStoreEval(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dir = a["data"] ?: error("data=DIR")
    val lex = Lexicon.load("$dir/lexicon.tsv", maxWords = (a["lexicon"] ?: "150000").toInt())
    val asset = NgramAsset.read(File(a["asset"] ?: error("asset=FILE")).readBytes())
    val chars = CharModel(lex.words)
    val bgLm = AssetLm(asset, lex, chars)
    val uniLm = UnigramLm(lex, chars)
    val start = (a["start"] ?: "10000").toInt()
    val testN = (a["test"] ?: "3000").toInt()
    val hists = (a["hist"] ?: "0,1000,10000").split(",").map { it.toInt() }
    val perDay = (a["perDay"] ?: "1500").toInt()
    val seed = (a["seed"] ?: "1").toLong()
    val status = System.getenv("JOB_STATUS")
    val real = RealLm(System.getProperty("vb.llm.lib")!!, System.getProperty("vb.llm.model")!!, (System.getProperty("vb.llm.threads") ?: "1").toInt())
    val model: LanguageModel = when (a["lm2"] ?: "realb") { "real" -> real; else -> CaseLm(real, 'b') }
    val out = java.io.PrintWriter(File(a["out"] ?: error("out=FILE")))

    val sents = ArrayList<List<String>>(); val firstIdx = ArrayList<Int>()
    var n = 0
    for (line in File(a["user"] ?: error("user=FILE")).readLines()) for (s in sentencesOf(line)) { sents.add(s); firstIdx.add(n); n += s.size }
    require(n >= start + testN) { "the writer has $n words, $start + $testN needed" }
    val test = sents.indices.filter { firstIdx[it] >= start && firstIdx[it] + sents[it].size <= start + testN }.map { sents[it] }
    fun train(hist: Int): PersonalModel {
        val m = PersonalModel(PersonalParams())
        val hour0 = 480_000L
        var lastDay = -1L
        for (si in sents.indices) {
            val f = firstIdx[si]
            if (f < start - hist || f + sents[si].size > start) continue
            val s = sents[si]
            for (i in s.indices) {
                val h = hour0 + (f + i).toLong() * 24 / perDay
                if (h / 24 != lastDay) { if (lastDay >= 0) m.compact(h); lastDay = h / 24 }
                m.observe(s[i], s.getOrNull(i - 1), s.getOrNull(i - 2), h)
            }
        }
        return m
    }
    val geometry = KeyboardGeometry.standard()
    val touch = TouchModel.simple(geometry, (a["sd"] ?: "0.30").toDouble())
    val sim = Simulator(geometry, touch, SimRates(), lex)
    val rnd = Random(seed * 7919 + 17)
    val toks = test.map { s -> sim.type(s, BooleanArray(s.size) { lex.indexOf(s[it]) < 0 }, rnd) }
    // the phone's operating point with the bundled n-gram (LiveDecoder: ALPHA, MARGIN_NGRAM, APOSTROPHE_MARGIN, UNKNOWN_MARGIN_NGRAM, short-unknown bonus)
    fun params() = DecoderParams(alpha = 1.6, margin = 3.5, apostropheMargin = 2.0, beam = 32, spelling = SpellingModel.default(0.03),
        shortUnknownBonus = 2.5, shortUnknownMaxLen = 3, unknownMargin = 2.0)
    class Sys(val hist: Int, val dec: Decoder, val m: PersonalModel?)
    val systems = hists.map { h ->
        if (h == 0) Sys(0, Decoder(lex, touch, bgLm, params()), null)
        else {
            val m = train(h)
            val plm = PersonalLm(bgLm, { w -> uniLm.lp(w) }, lex) { m }
            val d = Decoder(lex, touch, plm, params())
            val ents = ArrayList<Pair<String, Int>>(); m.forEachWord { w, f -> if (w.all { it in 'a'..'z' || it == '\'' }) ents.add(w to f) }
            d.userWords = UserWords.build(lex, ents)
            Sys(h, d, m)
        }
    }
    fun norm(s: String) = s.replace("'", "")
    val total = toks.sumOf { it.size }
    var done = 0; val t0 = System.nanoTime()
    for (sToks in toks) {
        val ctx = ArrayList<String>()
        for (tok in sToks) {
            val lit = Literal.printed(geometry, tok.xs, tok.ys)
            val res = systems.map { sy ->
                val litLp = sy.m?.let { m -> if (lex.indexOf(lit) < 0) m.userF(lit).takeIf { it >= 1 }?.let { UserWords.lpOf(lex, it) } else null }
                sy.dec.decode(tok.xs, tok.ys, ctx.takeLast(2), litLp)
            }
            // the model's scores for every text of every set (one call per context; the adapter caches)
            val sets = res.map { CascadeRule.candidateSet(it) }
            val singles = sets.flatten().filter { it.words == 1 }.map { it.text }.distinct()
            val ms = HashMap<String, Double>()
            if (singles.isNotEmpty()) { val s = model.score(ctx, singles); for ((j, w) in singles.withIndex()) ms[w] = s[j] }
            for (h in sets.flatten()) if (h.words == 2 && h.text !in ms) {
                val (x, y) = h.text.split(' ')
                ms[h.text] = model.score(ctx, listOf(x))[0] + model.score(ctx + x, listOf(y))[0]
            }
            val typedCorrect = tok.hiddenSpaces == 0 && norm(lit) == norm(tok.text)
            for ((k, sy) in systems.withIndex()) {
                val r = res[k]; val set = sets[k]
                if (set.isEmpty()) continue
                val lm = DoubleArray(set.size) { ms[set[it].text] ?: Double.NaN }
                val li = set.indexOfFirst { it.isLiteral }
                val target = set.indexOfFirst { it.text == tok.text }.let { t -> if (li >= 0 && set[li].text == tok.text) li else t }
                val di = if (r.output == r.literal) li else set.indexOfFirst { it.text == r.output }
                val now = CascadeRule.decide(set, r.literal, lm)
                val ni = when (now) { null -> -9; r.literal -> li; else -> set.indexOfFirst { it.text == now } }
                val sb = StringBuilder()
                sb.append(sy.hist).append('\t').append(done).append('\t').append(if (tok.oolWords > 0) 1 else 0).append('\t').append(tok.hiddenSpaces).append('\t')
                    .append(if (typedCorrect) 1 else 0).append('\t').append(r.literal.count { it.isLetter() }).append('\t').append(li).append('\t').append(di).append('\t')
                    .append(ni).append('\t').append(target)
                for (x in set) {
                    val apos = !x.isLiteral && x.text != r.literal && norm(x.text) == norm(r.literal)
                    sb.append('\t').append("%.3f,%.3f,%.3f,%.3f,%d,%d,%d,%d,%d,%d".format(x.touchLogLik, x.lmLogProb, x.lmBase, ms[x.text] ?: Double.NaN, x.words,
                        if (apos) 1 else 0, if (x.isLiteral) 1 else 0, if (!x.isLiteral && x.text == r.literal) 1 else 0, if (x.userWord) 1 else 0,
                        if (x.words == 1 && lex.indexOf(x.text) >= 0) 1 else 0))
                }
                out.println(sb)
            }
            ctx.addAll(tok.intended)
            done++
            if (status != null && done % 50 == 0) {
                val el = (System.nanoTime() - t0) / 1e9
                File(status).writeText("tokens $done of $total, ${"%.1f".format(done / el)}/s, model words ${real.scoredWords}\n")
            }
        }
    }
    out.flush(); out.close()
    if (status != null) File(status).writeText("DONE tokens $done of $total\n")
    System.out.flush(); System.err.flush()
}
