// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import java.util.Random
import java.util.concurrent.Executors

/**
 * Per-word swipe checks (SwipeEvalKt simwords / hwswords): how often a chosen list of words is ranked first (and in the best three) when swiped
 * by the simulated swiper (simwords) or when the public How-We-Swipe traces contain them (hwswords), with the words that win instead.
 * Keys: wordlist=a,b,c  n=per word  noise=1.0,1.5  ctx="";"that is so"  seed  explain=K (print the first K traces' candidates per word)  split=test|dev|fit (hwswords)
 * Output lines: SW noise ctx word n top1 top3 inlist tap  wrong=w:c,w:c  (a paired comparison needs the same seed: the traces depend on seed, word and noise only).
 */
class SwipeWords(val ev: SwipeEval) {
    private val a = ev.a
    private fun list(k: String, def: String, sep: Char = ',') = (a[k] ?: def).split(sep).map { it.trim() }

    private class Tally {
        var n = 0; var top1 = 0; var top3 = 0; var inlist = 0; var tap = 0; val wrong = HashMap<String, Int>()
        var llSum = 0.0; var llN = 0
        fun ll(r: Ranked, w: String) { val j = r.words.indexOf(w); if (j >= 0 && r.ll[j].isFinite()) { llSum += r.ll[j]; llN++ } }
        fun llMean() = "%.2f".format(if (llN > 0) llSum / llN else Double.NaN)
    }

    /** ranks one trace: index of the word in the final order (-1 = absent), the order and the scores */
    private class Ranked(val order: List<String>, val ll: DoubleArray, val lp: DoubleArray, val words: List<String>, val inList: Boolean)

    private fun rank(dec: SwipeDecoder, lm: dev.vibeboard.engine.decode.LanguageModel, alpha: Double, trace: SwipeTrace, ctx: List<String>): Ranked? {
        val sl = dec.shortlist(trace) ?: return null
        val ll = dec.rescore(sl)
        val lp = lm.score(ctx, sl.words)
        var idx = sl.words.indices.filter { ll[it] > Double.NEGATIVE_INFINITY }.sortedByDescending { lp[it] + alpha * ll[it] }
        val m = model
        if (m != null && idx.isNotEmpty()) {
            // the keyboard's model re-ranking (SwipeMix): the best five of the decoder by shape + wn n-gram + wm model
            val wn = (a["wn"] ?: "0.3").toDouble(); val wm = (a["wm"] ?: "1.4").toDouble()
            val top = idx.take(5)
            val ms = m.score(ctx, top.map { sl.words[it] })
            idx = top.indices.sortedByDescending { ll[top[it]] + wn * lp[top[it]] + wm * ms[it] }.map { top[it] } + idx.drop(top.size)
        }
        return Ranked(idx.map { sl.words[it] }, ll, lp, sl.words, true)
    }

    /** mix=1: the small keyboard model re-ranks the best five (one thread: the model is not shared across threads) */
    private val model: dev.vibeboard.engine.decode.LanguageModel? by lazy { if (a["mix"] == "1") ev.lm("real") else null }

    fun run() {
        val words = list("wordlist", "").filter { it.isNotEmpty() }
        val n = (a["n"] ?: "300").toInt(); val seed = (a["seed"] ?: "1").toLong()
        val noises = list("noise", "1.0").map { it.toDouble() }
        val ctxs = list("ctx", "", '|').map { c -> c.split(' ').filter { it.isNotEmpty() } }
        val explain = (a["explain"] ?: "0").toInt()
        val p = ev.params()
        val out = java.util.concurrent.ConcurrentHashMap<String, String>()
        val pool = Executors.newFixedThreadPool(ev.threads)
        val jobs = ArrayList<java.util.concurrent.Future<*>>()
        for ((ni, noise) in noises.withIndex()) for ((wi, w) in words.withIndex()) jobs += pool.submit {
            try {
                val dec = SwipeDecoder(ev.lex, ev.geo, p.copy())
                val lm = ev.lm(a["lm"] ?: "asset")
                val sw = SimSwiper().scaled(noise)
                a["cutmax"]?.let { sw.cutMax = it.toDouble() }
                val rnd = Random(seed * 1_000_003L + w.hashCode() * 31L + (noise * 100).toLong())
                val tally = Array(ctxs.size) { Tally() }
                val sb = StringBuilder()
                for (i in 0 until n) {
                    val t = sw.swipe(w, ev.geo, rnd) ?: continue
                    for ((ci, ctx) in ctxs.withIndex()) {
                        val ty = tally[ci]; ty.n++
                        val r = rank(dec, lm, p.alpha, t, ctx)
                        if (r == null) { ty.tap++; continue }
                        if (w in r.words) ty.inlist++
                        ty.ll(r, w)
                        val k = r.order.indexOf(w)
                        if (k == 0) ty.top1++ else ty.wrong.merge(r.order.firstOrNull() ?: "-", 1, { x, y -> x + y })
                        if (k in 0..2) ty.top3++
                        if (explain > i && ni == 0) {
                            sb.append("EXPLAIN\t$w\tctx=${ctx.joinToString(" ")}\ttrace $i len=${"%.2f".format(t.lengthPx() / ev.geo.pitch)} pts=${t.size} rank=$k\n")
                            val tot = DoubleArray(r.words.size) { r.lp[it] + p.alpha * r.ll[it] }
                            for (j in r.words.indices.sortedByDescending { tot[it] }.take(6))
                                sb.append("  ${r.words[j]}\tll=${"%.1f".format(r.ll[j])}\tlp=${"%.1f".format(r.lp[j])}\ttotal=${"%.1f".format(tot[j])}\n")
                            val tj = r.words.indexOf(w)
                            if (tj >= 0 && r.order.indexOf(w) >= 6) sb.append("  [true] $w\tll=${"%.1f".format(r.ll[tj])}\tlp=${"%.1f".format(r.lp[tj])}\ttotal=${"%.1f".format(tot[tj])}\n")
                        }
                    }
                }
                for ((ci, ty) in tally.withIndex()) {
                    val wr = ty.wrong.entries.sortedByDescending { it.value }.take(4).joinToString(",") { "${it.key}:${it.value}" }
                    sb.append("SW\tnoise=$noise\tctx=${ctxs[ci].joinToString(" ")}\t$w\tn=${ty.n}\ttop1=${ty.top1}\ttop3=${ty.top3}\tinlist=${ty.inlist}\ttap=${ty.tap}\tllTrue=${ty.llMean()}\twrong=$wr\n")
                }
                out["%d-%05d".format(ni, wi)] = sb.toString()
            } catch (e: Throwable) { e.printStackTrace() }
        }
        for (j in jobs) j.get()
        pool.shutdown()
        for (k in out.keys.sorted()) print(out[k])
        // class totals
        for ((ni, noise) in noises.withIndex()) for ((ci, ctx) in ctxs.withIndex()) {
            var n1 = 0; var t1 = 0; var t3 = 0
            for (k in out.keys) if (k.startsWith("$ni-")) for (l in out[k]!!.lines()) {
                if (!l.startsWith("SW\t") || l.split('\t')[2] != "ctx=${ctx.joinToString(" ")}") continue
                val f = l.split('\t').associate { it.substringBefore('=') to it.substringAfter('=', "") }
                n1 += f["n"]!!.toInt(); t1 += f["top1"]!!.toInt(); t3 += f["top3"]!!.toInt()
            }
            println("CLASS\tnoise=$noise\tctx=${ctx.joinToString(" ")}\tn=$n1\ttop1=$t1 (${"%.1f".format(100.0 * t1 / n1)}%)\ttop3=$t3 (${"%.1f".format(100.0 * t3 / n1)}%)")
        }
    }

    /** lmprobe: the language model's ln probability of each word, alone and in the given contexts (ctx=|a b|c), next to the lexicon's unigram */
    fun probe() {
        val words = list("wordlist", "").filter { it.isNotEmpty() }
        val ctxs = list("ctx", "", '|').map { c -> c.split(' ').filter { it.isNotEmpty() } }
        val lm = ev.lm(a["lm"] ?: "asset"); val uni = ev.lm("uni")
        println("word\tin_lexicon\tlex_lp\tuni_lm\t" + ctxs.joinToString("\t") { "asset_lp[" + it.joinToString(" ") + "]" })
        for (w in words) {
            val li = ev.lex.indexOf(w)
            val row = ctxs.joinToString("\t") { "%.2f".format(lm.score(it, listOf(w))[0]) }
            println("$w\t${li >= 0}\t${if (li >= 0) ev.lex.lp[li].let { "%.2f".format(it) } else "-"}\t${"%.2f".format(uni.score(emptyList(), listOf(w))[0])}\t$row")
        }
    }

    /** the public traces of the wordlist (every split named in split=, default all three) ranked like the app's no-model path */
    fun runHws() {
        val words = list("wordlist", "").filter { it.isNotEmpty() }.toSet()
        val p = ev.params()
        val tallies = java.util.concurrent.ConcurrentHashMap<String, Tally>()
        val pool = Executors.newFixedThreadPool(ev.threads)
        for (split in list("split", "test,dev,fit")) {
            val items = ev.hwsItems(split).filter { it.word in words && it.status == "ok" }
            val futures = items.chunked(maxOf(1, items.size / ev.threads + 1)).map { chunk ->
                pool.submit {
                    val dec = SwipeDecoder(ev.lex, ev.geo, p.copy())
                    val lm = ev.lm(a["lm"] ?: "asset")
                    for (item in chunk) {
                        val ty = tallies.getOrPut(item.word) { Tally() }
                        val r = rank(dec, lm, p.alpha, item.trace, item.context)
                        synchronized(ty) {
                            ty.n++
                            if (r == null) { ty.tap++; return@synchronized }
                            if (item.word in r.words) ty.inlist++
                            ty.ll(r, item.word)
                            val k = r.order.indexOf(item.word)
                            if (k == 0) ty.top1++ else ty.wrong.merge(r.order.firstOrNull() ?: "-", 1, { x, y -> x + y })
                            if (k in 0..2) ty.top3++
                        }
                    }
                }
            }
            for (f in futures) f.get()
        }
        pool.shutdown()
        var n = 0; var t1 = 0; var t3 = 0
        for (w in words.sorted()) {
            val ty = tallies[w] ?: continue
            val wr = ty.wrong.entries.sortedByDescending { it.value }.take(4).joinToString(",") { "${it.key}:${it.value}" }
            println("HW\t$w\tn=${ty.n}\ttop1=${ty.top1}\ttop3=${ty.top3}\tinlist=${ty.inlist}\ttap=${ty.tap}\tllTrue=${ty.llMean()}\twrong=$wr")
            n += ty.n; t1 += ty.top1; t3 += ty.top3
        }
        println("HWCLASS\tn=$n\ttop1=$t1 (${"%.1f".format(100.0 * t1 / maxOf(1, n))}%)\ttop3=$t3 (${"%.1f".format(100.0 * t3 / maxOf(1, n))}%)")
    }
}
