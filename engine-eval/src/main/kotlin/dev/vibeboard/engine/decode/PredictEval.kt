// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.engine.predict.AssetFollowers
import dev.vibeboard.engine.predict.HbCand
import dev.vibeboard.engine.predict.PredictConfig
import dev.vibeboard.engine.predict.PredictIndex
import dev.vibeboard.engine.predict.betaFor
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.engine.predict.TokenLp
import dev.vibeboard.llm.NativeLlm
import java.io.File

/**
 * `EvalMain predict`: next-word hit rates on held-out sentences, with the real model through the host library.
 * For every word of a sentence the context is the true words before it (the sentence only, as a text field would have it); the target is the true next
 * word. Systems: pairs (the n-gram asset's bigram followers of the previous word, the stand-in for the keyboard's dictionary pairs), trigram (the asset
 * with both previous words, interpolated as the decoder uses it, over the same candidates), noc (pairs and trigram candidates only, rescored by the
 * model: the pipeline without the model's own next tokens), pipe (the pipeline as built: pairs as the keyboard's list, trigram followers, the model's
 * best 50 next tokens, cheap score, model scoring of 24 as whole words). Keys: data=DIR (lexicon.tsv, test.txt), asset=FILE, lib=, model=, shard=I/N,
 * sentences=N (per shard), seed=S, threads=T, out=FILE (default stdout), aw=assetWeight, keep=N, minwords=N.
 * Output lines: `HIT system bucket n hit1 hit3 in_lexicon`, `DIFF kind bucket n differing`, `TIME stage n total_ms`.
 */
fun predictEval(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dir = a["data"] ?: error("data=DIR needed")
    val lexicon = Lexicon.load("$dir/lexicon.tsv", maxWords = (a["lexicon"] ?: "150000").toInt())
    val asset = NgramAsset.read(File(a["asset"] ?: error("asset=FILE needed")).readBytes())
    val (shard, shards) = (a["shard"] ?: "0/1").split('/').map { it.toInt() }
    val maxSentences = (a["sentences"] ?: "400").toInt()
    val seed = (a["seed"] ?: "1").toLong()
    val cfg = PredictConfig(assetWeight = (a["aw"] ?: "0.4").toDouble(), keep = (a["keep"] ?: "24").toInt(),
        assetBeta = a["beta"]?.split(",")?.map { it.toDouble() }?.toDoubleArray() ?: PredictConfig().assetBeta)
    val sweep = (a["sweep"] ?: "0,0.25,0.5,1,2").split(",").map { it.toDouble() }

    System.load(a["lib"] ?: error("lib=libvb_llm.so needed"))
    check(NativeLlm.init("").isNotEmpty()) { "no usable CPU backend" }
    val err = NativeLlm.load(a["model"] ?: error("model=GGUF needed"), 512, (a["threads"] ?: "1").toInt())
    check(err.isEmpty()) { "model load failed: $err" }
    NativeLlm.setStrategy(1)

    // the first-token indexes: mid-sentence words (lead " ", lower case) and sentence-start words (no lead, capitalised)
    fun disp(key: String, cap: Boolean): String = iForm(key) ?: if (cap) key.replaceFirstChar { it.uppercaseChar() } else key
    fun index(lead: String, cap: Boolean): PredictIndex {
        val shown = Array(lexicon.size) { disp(lexicon.words[it], cap) }
        val first = IntArray(lexicon.size)
        var from = 0
        while (from < shown.size) {
            val to = minOf(shown.size, from + 20000)
            val t = NativeLlm.firstTokens(shown.copyOfRange(from, to), lead)
            System.arraycopy(t, 0, first, from, t.size); from = to
        }
        return PredictIndex(lexicon, first, perToken = cfg.perToken)
    }
    val t0 = System.nanoTime()
    val chars = CharModel(lexicon.words)
    val lm = AssetLm(asset, lexicon, chars)
    val followers = AssetFollowers(asset)
    val mid = Predictor(index(" ", false), lm, followers, cfg) { disp(it, false) }
    val start = Predictor(index("", true), lm, followers, cfg) { disp(it, true) }
    val midNoC = Predictor(PredictIndex(lexicon, IntArray(lexicon.size) { -1 }), lm, followers, cfg) { disp(it, false) }
    val startNoC = Predictor(PredictIndex(lexicon, IntArray(lexicon.size) { -1 }), lm, followers, cfg) { disp(it, true) }
    System.err.println("indexes built in ${(System.nanoTime() - t0) / 1_000_000} ms")

    val sentences = File("$dir/${a["split"] ?: "test"}.txt").readLines().map { it.trim().split(' ').filter(String::isNotEmpty) }
        .filter { it.size >= (a["minwords"] ?: "3").toInt() }
    val rnd = java.util.Random(seed)
    val mine = sentences.indices.filter { it % shards == shard }.shuffled(rnd).take(maxSentences)

    class Acc { var n = 0; var h1 = 0; var h3 = 0; var inLex = 0 }
    val acc = HashMap<String, Acc>()
    val diff = HashMap<String, IntArray>()   // kind|bucket -> n, differing
    fun bucket(l: Int) = when { l == 0 -> "0"; l == 1 -> "1"; l <= 3 -> "2-3"; l <= 7 -> "4-7"; l <= 15 -> "8-15"; else -> "16+" }
    fun record(sys: String, l: Int, target: String, top: List<String>, inLex: Boolean) {
        for (b in listOf(bucket(l), "all")) {
            val c = acc.getOrPut("$sys|$b") { Acc() }
            c.n++; if (inLex) c.inLex++
            if (top.firstOrNull() == target) c.h1++
            if (target in top.take(3)) c.h3++
        }
    }
    fun note(kind: String, l: Int, differs: Boolean) {
        for (b in listOf(bucket(l), "all")) { val d = diff.getOrPut("$kind|$b") { IntArray(2) }; d[0]++; if (differs) d[1]++ }
    }
    val time = HashMap<String, DoubleArray>()
    fun tick(stage: String, ms: Double) { val t = time.getOrPut(stage) { DoubleArray(2) }; t[0]++; t[1] += ms }

    var done = 0
    for (si in mine) {
        val words = sentences[si]
        val shown = ArrayList<String>()
        for (i in 0 until words.size) {
            val target = words[i]
            val ctxWords = words.subList(0, i)
            val lmCtx = ctxWords.takeLast(2)
            val text = if (ctxWords.isEmpty()) "" else truecase(ctxWords).joinToString(" ") + " "
            val pm = if (i == 0) start else mid
            val pmNoC = if (i == 0) startNoC else midNoC
            val inLex = lexicon.indexOf(target) >= 0
            // pairs only: the bigram followers of the previous word, best first
            val pairs = pairFollowers(asset, followers, lexicon, lmCtx.takeLast(1), 3)
            record("pairs", i, target, pairs, inLex)
            // trigram: the asset's followers of both words, ranked by its interpolated estimate
            val fol = followers.top(lmCtx, cfg.assetTrigram, cfg.assetBigram)
            val triRank = if (fol.isEmpty()) emptyList() else { val s = lm.score(lmCtx, fol); fol.indices.sortedByDescending { s[it] }.map { fol[it] } }
            record("trigram", i, target, triRank.take(3), inLex)
            // the model
            val tm = System.nanoTime()
            val st = NativeLlm.setContext(text)
            val ok = st.isNotEmpty() && st[0].toInt() == 0
            val tc = System.nanoTime()
            val tt = if (ok) NativeLlm.topTokens(cfg.topTokens, true) else DoubleArray(1) { 2.0 }
            val top = if (tt[0].toInt() == 0) List((tt.size - 1) / 2) { TokenLp(tt[1 + 2 * it].toInt(), tt[2 + 2 * it].toFloat()) } else emptyList()
            tick("context", (tc - tm) / 1e6); tick("toptokens", (System.nanoTime() - tc) / 1e6)
            fun scored(p: Predictor, withModelTokens: Boolean): Pair<List<dev.vibeboard.engine.predict.Cand>, DoubleArray>? {
                if (!ok) return null
                val g = p.gather(lmCtx, pairs.map { HbCand(it, false) }, if (withModelTokens) top else emptyList())
                if (g.isEmpty()) return null
                val ts = System.nanoTime()
                val sc = NativeLlm.scoreWords(g.map { it.display }.toTypedArray())
                tick(if (withModelTokens) "score" else "score_noc", (System.nanoTime() - ts) / 1e6)
                if (withModelTokens) { tick("candidates", g.size.toDouble()); tick("gathered", p.lastGathered.toDouble()) }
                if (sc.size != 10 + 3 * g.size || sc[0].toInt() != 0) return null
                return g to DoubleArray(g.size) { val v = sc[11 + 3 * it]; if (v.isFinite()) v else Double.NEGATIVE_INFINITY }
            }
            fun ranked(s: Pair<List<dev.vibeboard.engine.predict.Cand>, DoubleArray>?, p: Predictor, beta: Double) =
                s?.let { p.rank(it.first, it.second, 3, beta).map { r -> r.display.lowercase() } } ?: emptyList()
            val nocS = scored(pmNoC, false)
            record("noc", i, target, ranked(nocS, pmNoC, 0.0), inLex)
            val pipeS = scored(pm, true)
            for (b in sweep) record("pipe_b$b", i, target, ranked(pipeS, pm, b), inLex)
            val pipe = ranked(pipeS, pm, cfg.betaFor(i))
            record("pipe", i, target, pipe, inLex)
            note("pipe_vs_pairs_set", i, pipe.toSet() != pairs.toSet())
            note("pipe_vs_pairs_top1", i, pipe.firstOrNull() != pairs.firstOrNull())
            note("pipe_vs_trigram_set", i, pipe.toSet() != triRank.take(3).toSet())
            note("pipe_vs_trigram_top1", i, pipe.firstOrNull() != triRank.firstOrNull())
            // the middle slot the strip would show (best in the middle) against the table's best: how often the eye is sent elsewhere
            note("pipe_vs_pairs_best_new", i, pipe.firstOrNull()?.let { it !in pairs } ?: false)
        }
        done++
        if (done % 20 == 0) System.err.println("sentences $done/${mine.size}")
    }
    val out = a["out"]?.let { java.io.PrintWriter(File(it)) } ?: java.io.PrintWriter(System.out)
    for ((k, c) in acc) { val (s, b) = k.split('|'); out.println("HIT\t$s\t$b\t${c.n}\t${c.h1}\t${c.h3}\t${c.inLex}") }
    for ((k, d) in diff) { val (s, b) = k.split('|'); out.println("DIFF\t$s\t$b\t${d[0]}\t${d[1]}") }
    for ((k, t) in time) out.println("TIME\t$k\t${t[0].toLong()}\t${"%.1f".format(t[1])}")
    out.flush(); out.close()
    System.out.flush(); System.err.flush()
    Runtime.getRuntime().halt(0)   // the native library crashes in its exit handlers
}


private fun iForm(key: String): String? =
    if (key == "i" || key.startsWith("i'") && key.substring(1) in setOf("'m", "'ll", "'ve", "'d")) "I" + key.substring(1) else null

/** What the keyboard's Truecase does to a sentence typed in lower case: its first word capitalised, I forms. */
private fun truecase(words: List<String>): List<String> =
    words.mapIndexed { i, w -> iForm(w) ?: if (i == 0) w.replaceFirstChar { it.uppercaseChar() } else w }

/** The words that most often followed [prev] (empty: the sentence start) in the asset's pairs, best first. */
private fun pairFollowers(asset: NgramAsset, followers: AssetFollowers, lexicon: Lexicon, prev: List<String>, n: Int): List<String> =
    followers.top(prev, 0, 60).let { all ->
        // followers.top orders by count within the bigram row already (it sorts by count): the first n are the table's best pairs
        all.take(n)
    }
