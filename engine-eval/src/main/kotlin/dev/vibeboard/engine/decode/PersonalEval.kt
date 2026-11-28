// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.engine.personal.PersonalLm
import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.personal.PersonalParams
import dev.vibeboard.engine.personal.PersonalWeigher
import dev.vibeboard.engine.predict.AssetFollowers
import dev.vibeboard.engine.predict.HbCand
import dev.vibeboard.engine.predict.PredictConfig
import dev.vibeboard.engine.predict.PredictIndex
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.engine.predict.TokenLp
import dev.vibeboard.llm.NativeLlm
import java.io.File
import java.util.Random
import kotlin.math.ln

/**
 * `EvalMain personal`: what the personal store does for one writer standing in for a user. [user] is a text file of that writer's messages, oldest first
 * (public text; never part of the repository). The test text is the [test] words from word [start] on; the store learns the [hist] words right before it
 * (whole sentences; every word counts as kept; a simulated [perDay] words a day for the one-off rule and compaction). Systems:
 *  next-word (on the bundled trigram asset, candidates = the asset's followers + the store's continuations):
 *   tri = the asset alone; boost = the store's continuations ranked like the keyboard's history today (x64, x32 ... floor x0.5); pw:CFG = the personal weight;
 *  tap decoder (the live decoder's operating point, the asset as its language model, a simulated typist on the standard geometry with a generic touch model,
 *   no personal touch data): dec = without the store; dec-pw:CFG = PersonalLm, the store's words in the user-word trie and protected as typed.
 *  pipe (mode pipe, real model through the host library on a sample of positions): PredictCore with the store's continuations as history candidates and the
 *   boost (pipe-boost) or with the personal weight (pipe-pw:CFG).
 * CFG = cap:floor:halfLife:prior. Keys: data=DIR (lexicon.tsv) asset=FILE user=FILE label=NAME start=10000 test=4000 hist=0,100,1000,10000 cfg=50:0.5:20000:1,...
 * mode=next,dec[,pipe] seed=1 sd=0.30 perDay=1500 pipeN=300 lib= model=. Output: NEXT label hist system bucket n hit1 hit3 | DEC label hist system <Eval.row>
 * | SIZE label hist halfLife words pairs triples bytes_tables bytes_with_buckets encode_ms.
 */
fun personalEval(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dir = a["data"] ?: error("data=DIR")
    val lex = Lexicon.load("$dir/lexicon.tsv", maxWords = (a["lexicon"] ?: "150000").toInt())
    val asset = NgramAsset.read(File(a["asset"] ?: error("asset=FILE")).readBytes())
    val chars = CharModel(lex.words)
    val bgLm = AssetLm(asset, lex, chars)
    val uniLm = UnigramLm(lex, chars)
    val followers = AssetFollowers(asset)
    val label = a["label"] ?: "u"
    val start = (a["start"] ?: "10000").toInt()
    val testN = (a["test"] ?: "4000").toInt()
    val hists = (a["hist"] ?: "0,100,1000,10000").split(",").map { it.toInt() }
    val modes = (a["mode"] ?: "next,dec").split(",").toSet()
    val perDay = (a["perDay"] ?: "1500").toInt()
    val seed = (a["seed"] ?: "1").toLong()
    class Cfg(val name: String, val p: PersonalParams)
    val cfgs = (a["cfg"] ?: "50:0.5:20000:1").split(",").map { s ->
        val f = s.split(":")
        Cfg(s, PersonalParams(cap = f[0].toDouble(), floor = f[1].toDouble(), halfLifeWords = if (f[2] == "inf") Double.POSITIVE_INFINITY else f[2].toDouble(), prior = f[3].toDouble(),
            pseudoWords = f.getOrNull(4)?.toDouble() ?: 0.0, pseudoContext = f.getOrNull(5)?.toDouble() ?: 0.0))
    }
    val out = a["out"]?.let { java.io.PrintWriter(File(it)) } ?: java.io.PrintWriter(System.out)

    // the writer's sentences with the index of their first word
    val sents = ArrayList<List<String>>(); val firstIdx = ArrayList<Int>()
    var n = 0
    for (line in File(a["user"] ?: error("user=FILE")).readLines()) for (s in sentencesOf(line)) { sents.add(s); firstIdx.add(n); n += s.size }
    require(n >= start + testN) { "the writer has $n words, $start + $testN needed" }
    val test = sents.indices.filter { firstIdx[it] >= start && firstIdx[it] + sents[it].size <= start + testN }.map { sents[it] }

    fun train(hist: Int, p: PersonalParams): PersonalModel {
        val m = PersonalModel(p)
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

    fun boostLn(rank: Int) = if (rank < 0) 0.0 else ln((64.0 * Math.pow(0.5, rank.toDouble())).coerceIn(0.5, 64.0))

    for (hist in hists) {
        val models = HashMap<Double, PersonalModel>()
        for (c in cfgs) models.getOrPut(c.p.halfLifeWords) { train(hist, c.p) }
        for ((hl, m) in models) {
            val c = m.counts()
            val t0 = System.nanoTime(); val withB = m.encode(true); val ms = (System.nanoTime() - t0) / 1e6
            out.println("SIZE\t$label\t$hist\t$hl\t${c.words}\t${c.pairs}\t${c.triples}\t${m.encode(false).size}\t${withB.size}\t${"%.1f".format(ms)}")
        }
        val any = models.values.first()
        if ("next" in modes) {
            class Acc { var n = 0; var h1 = 0; var h3 = 0 }
            val acc = HashMap<String, Acc>()
            fun rec(sys: String, i: Int, target: String, top: List<String>) {
                for (b in listOf(if (i == 0) "0" else if (i == 1) "1" else "2+", "all")) {
                    val x = acc.getOrPut("$sys\t$b") { Acc() }; x.n++
                    if (top.firstOrNull() == target) x.h1++
                    if (target in top.take(3)) x.h3++
                }
            }
            for (s in test) for (i in s.indices) {
                val target = s[i]
                val ctx = s.subList(maxOf(0, i - 2), i)
                val fol = followers.top(ctx, 15, 25)
                val bgF = if (fol.isEmpty()) DoubleArray(0) else bgLm.score(ctx, fol)
                rec("tri", i, target, fol.indices.sortedByDescending { bgF[it] }.map { fol[it] })
                val pc = any.continuations(ctx, 4)
                val cands = (fol + pc).distinct()
                if (cands.isEmpty()) { rec("boost", i, target, emptyList()); for (cf in cfgs) rec("pw:${cf.name}", i, target, emptyList()); continue }
                val bg = bgLm.score(ctx, cands)
                val boost = DoubleArray(cands.size) { bg[it] + boostLn(pc.indexOf(cands[it])) }
                rec("boost", i, target, cands.indices.sortedByDescending { boost[it] }.map { cands[it] })
                val uni = DoubleArray(cands.size) { uniLm.lp(cands[it]) }
                for (cf in cfgs) {
                    val m = models[cf.p.halfLifeWords]!!; m.params = cf.p
                    val w = PersonalWeigher.weigh(m, ctx, cands, bg, uni, lex)
                    val sc = DoubleArray(cands.size) { if (w == null) bg[it] else w.bg[it] + w.lnW[it] }
                    rec("pw:${cf.name}", i, target, cands.indices.sortedByDescending { sc[it] }.map { cands[it] })
                }
            }
            for ((k, x) in acc.toSortedMap()) out.println("NEXT\t$label\t$hist\t$k\t${x.n}\t${x.h1}\t${x.h3}")
            out.flush()
        }
        if ("dec" in modes) {
            val geometry = KeyboardGeometry.standard()
            val sd = (a["sd"] ?: "0.30").toDouble()
            val touch = TouchModel.simple(geometry, sd)
            val sim = Simulator(geometry, touch, SimRates(), lex)
            val rnd = Random(seed * 7919 + 17)
            val toks = test.map { s -> sim.type(s, BooleanArray(s.size) { lex.indexOf(s[it]) < 0 }, rnd) }
            // the live decoder's options (LiveParams, shared with LiveDecoder), with the n-gram
            fun params() = LiveParams.decoderParams(ngram = true, channel = if (a["channel"] == "0") null else SpellingChannel.DEFAULT)
            class Sys(val name: String, val dec: Decoder, val m: PersonalModel?, val cfg: PersonalParams?)
            val systems = ArrayList<Sys>()
            systems.add(Sys("dec", Decoder(lex, touch, bgLm, params()), null, null))
            for (cf in cfgs) {
                val m = models[cf.p.halfLifeWords]!!
                val plm = PersonalLm(bgLm, { w -> uniLm.lp(w) }, lex) { m.params = cf.p; m }
                val d = Decoder(lex, touch, plm, params())
                val ents = ArrayList<Pair<String, Int>>(); m.forEachWord { w, f -> if (w.all { it in 'a'..'z' || it == '\'' }) ents.add(w to f) }
                d.userWords = UserWords.build(lex, ents)
                systems.add(Sys("dec-pw:${cf.name}", d, m, cf.p))
            }
            for (sy in systems) {
                val met = Metrics()
                for (sToks in toks) {
                    val ctx = ArrayList<String>()
                    for (tok in sToks) {
                        val lit = Literal.printed(geometry, tok.xs, tok.ys)
                        val t0 = System.nanoTime()
                        val litLp = sy.m?.let { m -> m.params = sy.cfg!!; if (lex.indexOf(lit) < 0) m.userF(lit).takeIf { it >= 1 }?.let { UserWords.lpOf(lex, it) } else null }
                        val r = sy.dec.decode(tok.xs, tok.ys, ctx.takeLast(2), litLp)
                        Eval.score(met, tok, lit, r.output, r.top(3), System.nanoTime() - t0, true)
                        ctx.addAll(r.output.split(' ').filter { it.isNotEmpty() })
                    }
                }
                out.println("DEC\t$label\t$hist\t" + Eval.row(sy.name, met))
                out.flush()
            }
        }
        if ("pipe" in modes) pipeEval(a, lex, bgLm, followers, test, models, cfgs.map { it.name to it.p }, label, hist, out, seed)
    }
    out.flush(); out.close()
    System.out.flush(); System.err.flush()
    if ("pipe" in modes) Runtime.getRuntime().halt(0)   // the native library crashes in its exit handlers
}

/** PredictCore with the real model on a sample of test positions: history boost of the store's continuations vs the personal weight. */
private fun pipeEval(a: Map<String, String>, lex: Lexicon, bgLm: LanguageModel, followers: AssetFollowers, test: List<List<String>>,
                     models: Map<Double, PersonalModel>, cfgs: List<Pair<String, PersonalParams>>, label: String, hist: Int, out: java.io.PrintWriter, seed: Long) {
    if (!pipeReady) {
        System.load(a["lib"] ?: error("lib=libvb_llm.so needed"))
        check(NativeLlm.init("").isNotEmpty()) { "no usable CPU backend" }
        val err = NativeLlm.load(a["model"] ?: error("model=GGUF needed"), 512, (a["threads"] ?: "1").toInt())
        check(err.isEmpty()) { "model load failed: $err" }
        NativeLlm.setStrategy(1)
        pipeReady = true
    }
    val cfg = PredictConfig()
    fun disp(key: String, cap: Boolean): String = if (key == "i" || key.startsWith("i'")) "I" + key.substring(1) else if (cap) key.replaceFirstChar { it.uppercaseChar() } else key
    val idx = pipeIndex ?: run {
        fun index(lead: String, cap: Boolean): PredictIndex {
            val shown = Array(lex.size) { disp(lex.words[it], cap) }
            val first = IntArray(lex.size)
            var from = 0
            while (from < shown.size) { val to = minOf(shown.size, from + 20000); val t = NativeLlm.firstTokens(shown.copyOfRange(from, to), lead); System.arraycopy(t, 0, first, from, t.size); from = to }
            return PredictIndex(lex, first, perToken = cfg.perToken)
        }
        Pair(index(" ", false), index("", true)).also { pipeIndex = it }
    }
    val positions = ArrayList<Pair<Int, Int>>()
    for ((si, s) in test.withIndex()) for (i in 1 until s.size) positions.add(si to i)   // with a word of context, as the keyboard asks the model
    val pick = positions.shuffled(Random(seed)).take((a["pipeN"] ?: "300").toInt())
    val any = models.values.first()
    class Acc { var n = 0; var h1 = 0; var h3 = 0 }
    val acc = LinkedHashMap<String, Acc>()
    fun rec(sys: String, target: String, top: List<String>) { val x = acc.getOrPut(sys) { Acc() }; x.n++; if (top.firstOrNull() == target) x.h1++; if (target in top.take(3)) x.h3++ }
    for ((si, i) in pick) {
        val words = test[si]; val target = words[i]
        val ctx = words.subList(maxOf(0, i - 2), i)
        val text = words.subList(0, i).mapIndexed { k, w -> if (w == "i" || w.startsWith("i'")) "I" + w.substring(1) else if (k == 0) w.replaceFirstChar { it.uppercaseChar() } else w }.joinToString(" ") + " "
        val st = NativeLlm.setContext(text)
        if (st.isEmpty() || st[0].toInt() != 0) continue
        val tt = NativeLlm.topTokens(cfg.topTokens, true)
        val top = if (tt[0].toInt() == 0) List((tt.size - 1) / 2) { TokenLp(tt[1 + 2 * it].toInt(), tt[2 + 2 * it].toFloat()) } else emptyList()
        val pairs = followers.top(ctx.takeLast(1), 0, 60).take(3).map { HbCand(it, false) }
        fun run(sys: String, p: Predictor, hb: List<HbCand>) {
            val g = p.gather(ctx, hb, top)
            if (g.isEmpty()) { rec(sys, target, emptyList()); return }
            val sc = NativeLlm.scoreWords(g.map { it.display }.toTypedArray())
            if (!ScoreLayout.valid(sc, g.size)) { rec(sys, target, emptyList()); return }
            val lp = DoubleArray(g.size) { val v = ScoreLayout.logProb(sc, it); if (v.isFinite()) v else Double.NEGATIVE_INFINITY }
            rec(sys, target, p.rankByBucket(g, lp, dev.vibeboard.engine.predict.LogBuckets.words(i), 3).map { it.display.lowercase() })
        }
        run("pipe-boost", Predictor(idx.first, bgLm, followers, cfg) { disp(it, false) }, any.continuations(ctx, 4).map { HbCand(it, true) } + pairs)
        for ((name, pp) in cfgs) {
            val m = models[pp.halfLifeWords]!!
            run("pipe-pw:$name", Predictor(idx.first, bgLm, followers, cfg, { m.params = pp; m }) { disp(it, false) }, pairs)
        }
    }
    for ((k, x) in acc) out.println("PIPE\t$label\t$hist\t$k\t${x.n}\t${x.h1}\t${x.h3}")
    out.flush()
}

@Volatile private var pipeReady = false
private var pipeIndex: Pair<PredictIndex, PredictIndex>? = null

private val PLAIN_WORD = Regex("^[a-z]+('[a-z]+)?$")

/** The sentences of a message: lower case, cut at . ! ? and at any token that is not a plain word (as the keyboard's context is cut). */
internal fun sentencesOf(line: String): List<List<String>> {
    val out = ArrayList<List<String>>()
    var cur = ArrayList<String>()
    fun flush() { if (cur.isNotEmpty()) out.add(cur); cur = ArrayList() }
    for (raw in line.trim().split(Regex("\\s+"))) {
        if (raw.isEmpty()) continue
        val ends = raw.last() in ".!?"
        val w = raw.lowercase().replace('’', '\'').trim('"', '(', ')', ',', ';', ':', '.', '!', '?', '*')
        if (w.isNotEmpty() && PLAIN_WORD.matches(w)) cur.add(w) else flush()
        if (ends) flush()
    }
    flush()
    return out
}
