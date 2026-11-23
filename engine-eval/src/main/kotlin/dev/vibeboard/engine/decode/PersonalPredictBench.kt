// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.personal.PersonalParams
import dev.vibeboard.engine.predict.AssetFollowers
import dev.vibeboard.engine.predict.ContextWords
import dev.vibeboard.engine.predict.HbCand
import dev.vibeboard.engine.predict.PersonalPredict
import java.io.File
import java.lang.management.ManagementFactory

/**
 * `EvalMain ppbench`: the cost of the personal predictions without the model (what PredictController.personalWithoutModel runs for each space:
 * ContextWords.last, PersonalPredict.rankTable, replacesStrip) on one thread, with a store trained on [train] (text files, oldest first, every word kept;
 * [trainWords] words at most, compaction once a simulated day unless compact=0). Positions: every word of [test]. [passes] passes, the last one measured.
 * Output: lines BENCH name value. Keys: data=DIR asset=FILE train=F1,F2.. trainWords=N test=FILE testWords=4000 passes=3 compact=1 perDay=1500.
 */
fun ppredBench(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val lex = Lexicon.load("${a["data"] ?: error("data=DIR")}/lexicon.tsv", maxWords = 150_000)
    val asset = NgramAsset.read(File(a["asset"] ?: error("asset=FILE")).readBytes())
    val lm = AssetLm(asset, lex, CharModel(lex.words))
    var t = System.nanoTime()
    val followers = AssetFollowers(asset)
    println("BENCH followers_build_ms ${"%.1f".format((System.nanoTime() - t) / 1e6)}")
    val trainWords = (a["trainWords"] ?: "45000").toInt()
    val compact = a["compact"] != "0"
    val perDay = (a["perDay"] ?: "1500").toInt()
    val m = PersonalModel(PersonalParams())
    var n = 0; var lastDay = -1L
    t = System.nanoTime()
    outer@ for (f in (a["train"] ?: error("train=FILES")).split(",")) for (line in File(f).readLines()) for (s in sentencesOf(line)) {
        for (i in s.indices) {
            if (n >= trainWords) break@outer
            val h = 480_000L + n.toLong() * 24 / perDay
            if (compact && h / 24 != lastDay) { if (lastDay >= 0) m.compact(h); lastDay = h / 24 }
            m.observe(s[i], s.getOrNull(i - 1), s.getOrNull(i - 2), h); n++
        }
    }
    val c = m.counts()
    println("BENCH store kept=$n words=${c.words} pairs=${c.pairs} triples=${c.triples} bytes=${m.encode(false).size} train_s=${"%.1f".format((System.nanoTime() - t) / 1e9)}")
    // the test text as the keyboard reads it: the sentence so far and a space; HeliBoard's list stand-in: the n-gram's pair followers (8)
    val texts = ArrayList<String>()
    var tw = 0
    for (line in File(a["test"] ?: error("test=FILE")).readLines().takeLast(3000)) for (s in sentencesOf(line)) {
        for (i in s.indices) { if (tw < (a["testWords"] ?: "4000").toInt()) { texts.add(s.subList(0, i).joinToString(" ") + (if (i > 0) " " else "")); tw++ } }
    }
    val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    val tid = Thread.currentThread().id
    val pp = PersonalPredict.WITHOUT_MODEL
    val passes = (a["passes"] ?: "3").toInt()
    val ns = LongArray(texts.size); val alloc = LongArray(texts.size); val cands = IntArray(texts.size); var replaced = 0
    val fNs = LongArray(texts.size)
    for (pass in 1..passes) {
        replaced = 0
        for ((k, text) in texts.withIndex()) {
            val ctx0 = ContextWords.last(text)
            val hb = followers.top(ctx0.takeLast(1), 0, 40).take(8).map { HbCand(it, false) }
            val b0 = mx.getThreadAllocatedBytes(tid)
            val t0 = System.nanoTime()
            val ctx = ContextWords.last(text)
            val stats = IntArray(1)
            val r = PersonalPredict.rankTable(ctx, hb, followers, lm, lex, m, pp, stats = stats)
            val rep = PersonalPredict.replacesStrip(r)
            val t1 = System.nanoTime()
            ns[k] = t1 - t0; alloc[k] = mx.getThreadAllocatedBytes(tid) - b0; cands[k] = stats[0]; if (rep) replaced++
            val t2 = System.nanoTime(); followers.top(ctx, 15, 25); fNs[k] = System.nanoTime() - t2
        }
    }
    fun pct(x: LongArray, p: Double): Double { val s = x.sortedArray(); return s[((s.size - 1) * p).toInt()].toDouble() }
    println("BENCH positions ${texts.size} replaced=$replaced")
    println("BENCH rank_us p50=${"%.0f".format(pct(ns, 0.5) / 1e3)} p95=${"%.0f".format(pct(ns, 0.95) / 1e3)} p99=${"%.0f".format(pct(ns, 0.99) / 1e3)} max=${"%.0f".format(pct(ns, 1.0) / 1e3)} mean=${"%.0f".format(ns.average() / 1e3)}")
    println("BENCH followers_top_us p50=${"%.0f".format(pct(fNs, 0.5) / 1e3)} p95=${"%.0f".format(pct(fNs, 0.95) / 1e3)} max=${"%.0f".format(pct(fNs, 1.0) / 1e3)}")
    println("BENCH alloc_kb p50=${"%.0f".format(pct(alloc, 0.5) / 1024)} p95=${"%.0f".format(pct(alloc, 0.95) / 1024)} max=${"%.0f".format(pct(alloc, 1.0) / 1024)}")
    println("BENCH candidates mean=${"%.1f".format(cands.average())} max=${cands.max()}")
}
