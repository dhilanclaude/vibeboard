// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.personal.PersonalParams
import dev.vibeboard.engine.predict.AssetFollowers
import dev.vibeboard.engine.predict.HbCand
import dev.vibeboard.engine.predict.LogBuckets
import dev.vibeboard.engine.predict.PersonalPredict
import dev.vibeboard.engine.predict.PersonalPredictParams
import dev.vibeboard.engine.predict.PredictConfig
import dev.vibeboard.engine.predict.PredictIndex
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.engine.predict.TokenLp
import dev.vibeboard.llm.NativeLlm
import java.io.File
import java.util.Random

/**
 * `EvalMain ppred`: personal next-word predictions for one writer standing in for a user ([user]: that writer's messages, oldest first; public text, never
 * part of the repository). The test text is [test] words from word [start] on; the personal store (shipped parameters) and a stand-in of the keyboard's
 * own history dictionary learn the [hist] words right before it. At every word of the test text (true previous words of the sentence as context):
 *  without the model
 *   hb       the keyboard's own predictions, stand-in: the words the writer typed after the last word (or at a sentence start) in the history, most
 *            often first (also words typed once), then the n-gram's pair followers of the last word;
 *   tab      the n-gram ranking of hb's words and the n-gram's followers;
 *   tab+pp:C tab with the store blended in (PersonalPredict.rankTable);
 *   hbpp:C   hb, unless tab+pp:C has a word the store lifted among its three: then tab+pp:C (PersonalPredict.replacesStrip, the rule of the keyboard);
 *   hbps:C   hb, unless the store changed the n-gram's best three: then tab+pp:C;
 *  with the model (model= and lib= given; positions with a word of context, every [pipeEvery]-th; at a sentence start the strip is the one without it)
 *   pipe     PredictCore as shipped: hb as the keyboard's list, the store's personal weight and continuations;
 *   pipe+pp:C the same with the personal predictions instead of the weight.
 * C = lambdaMax:k:lambdaWords:cands:topWords. One model scoring call per position for all systems and history sizes.
 * Output: R label hist system bucket(0|1|2+|all) n hit1 hit3 keysSaved keysTotal (a hit among the three saves the word's letters; total = letters + space).
 */
fun ppredEval(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dir = a["data"] ?: error("data=DIR")
    val lex = Lexicon.load("$dir/lexicon.tsv", maxWords = (a["lexicon"] ?: "150000").toInt())
    val asset = NgramAsset.read(File(a["asset"] ?: error("asset=FILE")).readBytes())
    val chars = CharModel(lex.words)
    val bgLm = AssetLm(asset, lex, chars)
    val followers = AssetFollowers(asset)
    val label = a["label"] ?: "u"
    val start = (a["start"] ?: "10000").toInt()
    val testN = (a["test"] ?: "4000").toInt()
    val hists = (a["hist"] ?: "0,100,1000,10000").split(",").map { it.toInt() }
    val perDay = (a["perDay"] ?: "1500").toInt()
    val pipeEvery = (a["pipeEvery"] ?: "1").toInt()
    val maxPos = (a["maxPos"] ?: "1000000").toInt()
    val cfgs = (a["pp"] ?: "0.7:2:0:6:0").split(",").map { s ->
        val f = s.split(":").map { it.toDouble() }
        s to PersonalPredictParams(lambdaMax = f[0], k = f[1], lambdaWords = f[2], cands = f[3].toInt(), topWords = f.getOrElse(4) { 0.0 }.toInt())
    }
    // mix=L:K:B,...: the one ranking with the model (PersonalPredictParams.mix): lambda = L c / (c + K), background B (0 with the personal weight, 1 without), T 1: lambda = L c / (c + K t), t the different followers
    val mixes = (a["mix"] ?: "").split(",").filter { it.isNotEmpty() }.map { s -> val f = s.split(":").map { it.toDouble() }
        // optional fields 5 to 7: LS:KS the lambda and k for a word after at most SB (default 1) words of its sentence (LogBuckets.words; negative: as L, K)
        s to PersonalPredictParams(lambdaMax = f[0], k = f[1], blend = false, mix = true, mixBg = f.getOrElse(2) { 0.0 }.toInt(), mixPerType = f.getOrElse(3) { 0.0 } > 0,
            lambdaMaxShort = f.getOrElse(4) { -1.0 }, kShort = f.getOrElse(5) { -1.0 }, shortBucket = f.getOrElse(6) { 1.0 }.toInt()) }
    val out = a["out"]?.let { java.io.PrintWriter(File(it)) } ?: java.io.PrintWriter(System.out)
    val status = a["status"]?.let { File(it) }

    val sents = ArrayList<List<String>>(); val firstIdx = ArrayList<Int>()
    var n = 0
    for (line in File(a["user"] ?: error("user=FILE")).readLines()) for (s in sentencesOf(line)) { sents.add(s); firstIdx.add(n); n += s.size }
    require(n >= start + testN) { "the writer has $n words, $start + $testN needed" }
    val test = sents.indices.filter { firstIdx[it] >= start && firstIdx[it] + sents[it].size <= start + testN }.map { sents[it] }

    class Hist(val m: PersonalModel, val uhd: HashMap<String, LinkedHashMap<String, IntArray>>, val top: List<String>)
    val bos = "\u0000"
    fun train(hist: Int): Hist {
        val m = PersonalModel(PersonalParams())
        val uhd = HashMap<String, LinkedHashMap<String, IntArray>>()
        val hour0 = 480_000L
        var lastDay = -1L; var t = 0
        for (si in sents.indices) {
            val f = firstIdx[si]
            if (f < start - hist || f + sents[si].size > start) continue
            val s = sents[si]
            for (i in s.indices) {
                val h = hour0 + (f + i).toLong() * 24 / perDay
                if (h / 24 != lastDay) { if (lastDay >= 0) m.compact(h); lastDay = h / 24 }
                m.observe(s[i], s.getOrNull(i - 1), s.getOrNull(i - 2), h)
                val e = uhd.getOrPut(if (i == 0) bos else s[i - 1]) { LinkedHashMap() }.getOrPut(s[i]) { IntArray(2) }
                e[0]++; e[1] = ++t
            }
        }
        return Hist(m, uhd, m.topWords(10))
    }
    val hs = hists.associateWith { train(it) }
    // the keyboard's own list: history followers (count, then most recent), then the n-gram's pair followers
    fun hbList(h: Hist, ctx: List<String>): List<HbCand> {
        val prev = ctx.lastOrNull() ?: bos
        val hist = h.uhd[prev]?.entries?.sortedWith(compareByDescending<Map.Entry<String, IntArray>> { it.value[0] }.thenByDescending { it.value[1] })?.take(3)?.map { HbCand(it.key, true) } ?: emptyList()
        val pairs = followers.top(ctx.takeLast(1), 0, 40).take(6).map { HbCand(it, false) }
        val seen = HashSet<String>(); val l = ArrayList<HbCand>()
        for (c in hist + pairs) if (seen.add(c.word)) l.add(c)
        return l.take(8)
    }

    class Acc { var n = 0; var h1 = 0; var h3 = 0; var ks = 0L; var kt = 0L }
    val acc = HashMap<String, Acc>()
    // the store's evidence for the context at this position: c = the count of the last word as a context (e0: none, e1: under 3, e3: 3 or more)
    var curCtx: List<String> = emptyList()
    val evCache = HashMap<Int, String>()
    fun evOf(hist: Int): String = evCache.getOrPut(hist) {
        val l = hs[hist]?.m?.userNext(curCtx, listOf("the"), 1.0, 1.0, 0.0, -1.0)?.lambda ?: 0.0
        val c = if (l >= 1.0) 1e9 else l / (1 - l)
        if (c <= 0.0) "e0" else if (c < 3.0) "e1" else "e3"
    }
    fun rec(hist: Int, sys: String, i: Int, target: String, top: List<String>) {
        for (b in listOf(if (i == 0) "0" else if (i == 1) "1" else "2+", "all", evOf(hist))) {
            val x = acc.getOrPut("$hist\t$sys\t$b") { Acc() }
            x.n++; x.kt += target.length + 1
            if (top.firstOrNull() == target) x.h1++
            if (target in top.take(3)) { x.h3++; x.ks += target.length }
        }
    }

    // the model, if given
    val useModel = a["model"] != null
    val pcfg = PredictConfig()
    fun disp(key: String, cap: Boolean): String = if (key == "i" || key.startsWith("i'")) "I" + key.substring(1) else if (cap) key.replaceFirstChar { it.uppercaseChar() } else key
    var idx: PredictIndex? = null
    if (useModel) {
        System.load(a["lib"] ?: error("lib=libvb_llm.so needed"))
        check(NativeLlm.init("").isNotEmpty()) { "no usable CPU backend" }
        val err = NativeLlm.load(a["model"]!!, 512, (a["threads"] ?: "1").toInt())
        check(err.isEmpty()) { "model load failed: $err" }
        NativeLlm.setStrategy(1)
        val shown = Array(lex.size) { disp(lex.words[it], false) }
        val first = IntArray(lex.size)
        var from = 0
        while (from < shown.size) { val to = minOf(shown.size, from + 20000); val t = NativeLlm.firstTokens(shown.copyOfRange(from, to), " "); System.arraycopy(t, 0, first, from, t.size); from = to }
        idx = PredictIndex(lex, first, perToken = pcfg.perToken)
    }

    val total = test.sumOf { it.size }.coerceAtMost(maxPos)
    var done = 0; var piped = 0; val t0 = System.nanoTime(); var unionSum = 0L; var scoreNs = 0L
    loop@ for (s in test) for (i in s.indices) {
        if (done >= maxPos) break@loop
        done++
        val target = s[i]
        val ctx = s.subList(maxOf(0, i - 2), i)
        curCtx = ctx; evCache.clear()
        if (useModel) for ((hist, h) in hs) rec(hist, "hist", i, target, h.m.continuations(ctx, 3, knownOnly = true))   // the store alone
        // without the model
        val noModel = HashMap<String, List<String>>()   // hist\tsys -> top
        for ((hist, h) in hs) {
            val hb = hbList(h, ctx)
            val hbTop = hb.map { it.word }.take(3)
            rec(hist, "hb", i, target, hbTop); noModel["$hist\thb"] = hbTop
            rec(hist, "tab", i, target, PersonalPredict.rankTable(ctx, hb, followers, bgLm, lex, null, null).map { it.key })
            for ((name, pp) in cfgs) {
                val r = PersonalPredict.rankTable(ctx, hb, followers, bgLm, lex, h.m, pp, top = { h.top.take(pp.topWords) })
                val top = r.map { it.key }
                rec(hist, "tab+pp:$name", i, target, top)
                val hp = if (r.any { it.lifted }) top else hbTop
                rec(hist, "hbpp:$name", i, target, hp); noModel["$hist\thbpp:$name"] = hp
                val hs2 = if (r.any { it.byStore }) top else hbTop
                rec(hist, "hbps:$name", i, target, hs2); noModel["$hist\thbps:$name"] = hs2
            }
        }
        // with the model
        if (useModel && done % pipeEvery == 0) {
            if (i == 0) {
                for (hist in hists) { rec(hist, "pipe", i, target, noModel["$hist\thb"]!!); for ((name, _) in cfgs) rec(hist, "pipe+pp:$name", i, target, noModel["$hist\thbpp:$name"]!!); rec(hist, "model", i, target, noModel["$hist\thb"]!!); for ((name, _) in mixes) rec(hist, "mix:$name", i, target, noModel["$hist\thbpp:${cfgs.first().first}"]!!) }
            } else {
                val text = s.subList(0, i).mapIndexed { k, w -> if (w == "i" || w.startsWith("i'")) "I" + w.substring(1) else if (k == 0) w.replaceFirstChar { it.uppercaseChar() } else w }.joinToString(" ") + " "
                val st = NativeLlm.setContext(text)
                if (st.isNotEmpty() && st[0].toInt() == 0) {
                    val tt = NativeLlm.topTokens(pcfg.topTokens, true)
                    val top = if (tt[0].toInt() == 0) List((tt.size - 1) / 2) { TokenLp(tt[1 + 2 * it].toInt(), tt[2 + 2 * it].toFloat()) } else emptyList()
                    class Job(val hist: Int, val sys: String, val p: Predictor, val g: List<dev.vibeboard.engine.predict.Cand>)
                    val jobs = ArrayList<Job>()
                    for ((hist, h) in hs) {
                        val hb = hbList(h, ctx)
                        val p0 = Predictor(idx!!, bgLm, followers, pcfg, { h.m }) { disp(it, false) }
                        jobs.add(Job(hist, "pipe", p0, p0.gather(ctx, hb, top)))
                        val pm0 = Predictor(idx, bgLm, followers, pcfg) { disp(it, false) }
                        jobs.add(Job(hist, "model", pm0, pm0.gather(ctx, emptyList(), top)))   // the model and the n-gram alone
                        for ((name, mp) in mixes) {
                            val p = Predictor(idx, bgLm, followers, pcfg, { h.m }, { mp }) { disp(it, false) }
                            jobs.add(Job(hist, "mix:$name", p, p.gather(ctx, hb, top)))
                        }
                        for ((name, pp) in cfgs) {
                            val p = Predictor(idx, bgLm, followers, pcfg, { h.m }, { pp }) { disp(it, false) }
                            jobs.add(Job(hist, "pipe+pp:$name", p, p.gather(ctx, hb, top)))
                        }
                    }
                    val union = LinkedHashSet<String>(); for (j in jobs) for (c in j.g) union.add(c.display)
                    val ul = union.toList()
                    val ts = System.nanoTime(); val sc = NativeLlm.scoreWords(ul.toTypedArray()); scoreNs += System.nanoTime() - ts; unionSum += ul.size
                    if (ScoreLayout.valid(sc, ul.size)) {
                        val lpOf = HashMap<String, Double>(ul.size * 2)
                        for ((k, w) in ul.withIndex()) { val v = ScoreLayout.logProb(sc, k); lpOf[w] = if (v.isFinite()) v else Double.NEGATIVE_INFINITY }
                        for (j in jobs) {
                            val lp = DoubleArray(j.g.size) { lpOf[j.g[it].display] ?: Double.NEGATIVE_INFINITY }
                            rec(j.hist, j.sys, i, target, j.p.rankByBucket(j.g, lp, LogBuckets.words(i), 3).map { it.display.lowercase() })
                        }
                        piped++
                    }
                }
            }
        }
        if (done % 10 == 0) status?.writeText("$label $done/$total positions, $piped with model, ${"%.1f".format(done / ((System.nanoTime() - t0) / 1e9))}/s, union ${if (piped > 0) unionSum / piped else 0}, score ${if (piped > 0) scoreNs / 1_000_000 / piped else 0} ms\n")
    }
    for ((k, x) in acc.toSortedMap()) out.println("R\t$label\t$k\t${x.n}\t${x.h1}\t${x.h3}\t${x.ks}\t${x.kt}")
    out.flush(); out.close()
    status?.writeText("$label DONE $done positions, $piped with model\n")
    System.out.flush(); System.err.flush()
    if (useModel) Runtime.getRuntime().halt(0)   // the native library crashes in its exit handlers
}
