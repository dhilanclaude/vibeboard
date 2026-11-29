// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import dev.vibeboard.engine.decode.LanguageModel
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * `hwsclass`: the replay harness behind the failure table (docs/engine-swipe.md, section 10). For every How-We-Swipe swipe of a split (also the ones
 * the other modes skip: marked as errors by the data set, words outside the lexicon, single-key words; column status) one TSV line to out=FILE with
 * the trace's features, the true word's own scores and the decoder's whole shortlist with every score a re-ranking needs, so that the failure classes
 * and any re-ranking rule can be computed offline (SwipeClassTab.kt; engine-eval/tools/swipe-replay.sh runs it all). Columns:
 *   split user group order status word context(space separated) npts dur_ms len path_len speed turn path_turn sx sy ex ey start_key end_key
 *   d_start d_end ms tokens inlist  tLL tNg tNg0 tUni tM tM0  candidates
 * Lengths in key pitches, speed in pitches per second, turn = summed absolute turning of the resampled trace (radians), path_turn = the same for the
 * word's key path; sx..ey = touch-down and lift-off points; start_key / end_key = the key under them; d_start / d_end = their distance from the
 * word's first / last key center. tLL = log P(trace | true word) whether or not the search found it; tNg / tNg0 = n-gram log P(word | context /
 * empty context); tUni = unigram; tM / tM0 = the model (nan without one). candidates = word:shape:ngram:ngram0:unigram:model:model0 joined by ';'
 * (model nan where it was not asked: it scores the best [top] by n-gram with and without the context and by unigram, and the true word).
 * Keys: split (test), shard=i/n, max, top (8), model=0 (no model), threads (ignored with a model), plus the usual system keys.
 */
fun SwipeEval.hwsClass() {
    val split = a["split"] ?: "test"
    val sh = (a["shard"] ?: "0/1").split('/').map { it.toInt() }
    var items = hwsItems(split, keepAll = true).filterIndexed { i, _ -> i % sh[1] == sh[0] }
    val max = (a["max"] ?: "0").toInt()
    if (max > 0 && items.size > max) items = items.take(max)
    val p = params()
    val model: LanguageModel? = if (a["model"] == "0") null else lm("real")
    val top = (a["top"] ?: "8").toInt()
    val nt = if (model != null) 1 else threads
    val rows = arrayOfNulls<String>(items.size)
    val next = AtomicInteger(0); val done = AtomicInteger(0)
    val t0 = System.currentTimeMillis()
    val pool = Executors.newFixedThreadPool(nt)
    val fs = (0 until nt).map {
        pool.submit {
            val dec = SwipeDecoder(lex, geo, p); val ng = lm("asset"); val un = lm("uni")
            while (true) {
                val i = next.getAndIncrement(); if (i >= items.size) break
                rows[i] = try { classRow(split, items[i], dec, ng, un, model, top, p) } catch (e: Exception) { e.printStackTrace(); null }
                val d = done.incrementAndGet()
                if (d % 200 == 0) { val s = (System.currentTimeMillis() - t0) / 1000.0; status("$d/${items.size} swipes, ${"%.1f".format(d / s)}/s, eta ${"%.0f".format((items.size - d) / (d / s))} s") }
            }
        }
    }
    for (f in fs) f.get()
    pool.shutdown()
    File(a["out"] ?: "hwsclass-$split.tsv").bufferedWriter().use { out -> for (r in rows) if (r != null) out.write(r) }
    status("done ${items.size} swipes")
}

private fun f4(v: Double) = if (v.isNaN()) "nan" else if (v == Double.NEGATIVE_INFINITY) "-inf" else "%.4f".format(v)

/** Summed absolute turning angle of a polyline (radians); steps shorter than [minStep] are merged into the next. */
internal fun turning(xs: DoubleArray, ys: DoubleArray, n: Int, minStep: Double = 0.0): Double {
    var tot = 0.0; var px = xs[0]; var py = ys[0]; var prevA = Double.NaN
    for (i in 1 until n) {
        val dx = xs[i] - px; val dy = ys[i] - py
        if (hypot(dx, dy) <= minStep) continue
        val ang = atan2(dy, dx)
        if (!prevA.isNaN()) { var d = abs(ang - prevA); if (d > PI) d = 2 * PI - d; tot += d }
        prevA = ang; px = xs[i]; py = ys[i]
    }
    return tot
}

private fun SwipeEval.classRow(split: String, it: Item, dec: SwipeDecoder, ng: LanguageModel, un: LanguageModel, model: LanguageModel?, top: Int, p: SwipeParams): String {
    val w = it.word
    val t = it.trace; val pitch = geo.pitch
    val sb = StringBuilder()
    sb.append(split).append('\t').append(it.user).append('\t').append(groupOf(it.user)).append('\t').append(it.order).append('\t').append(it.status)
        .append('\t').append(w).append('\t').append(it.context.joinToString(" "))
    // trace features
    val len = t.lengthPx() / pitch
    val dur = t.durationMs
    val ks = SwipeKeys.pathKeys(w)
    var pathLen = 0.0; var pathTurn = 0.0
    if (ks != null && ks.size >= 2) {
        val kx = DoubleArray(ks.size) { j -> geo.byCode['a'.code + ks[j]]!!.cx / pitch }; val ky = DoubleArray(ks.size) { j -> geo.byCode['a'.code + ks[j]]!!.cy / pitch }
        for (j in 1 until ks.size) pathLen += hypot(kx[j] - kx[j - 1], ky[j] - ky[j - 1])
        pathTurn = turning(kx, ky, ks.size)
    }
    val r = Resampled.of(t, pitch, p.step, p.minPoints, p.maxPoints, p.minLength)
    val turn = if (r == null) 0.0 else turning(r.x, r.y, r.n, 0.05)
    val sx = t.xs[0] / pitch; val sy = t.ys[0] / pitch; val ex = t.xs[t.size - 1] / pitch; val ey = t.ys[t.size - 1] / pitch
    val skey = geo.printedKey(t.xs[0].toDouble(), t.ys[0].toDouble()); val ekey = geo.printedKey(t.xs[t.size - 1].toDouble(), t.ys[t.size - 1].toDouble())
    fun kc(c: Int) = if (c in 33..126) c.toChar().toString() else "_$c"
    var dS = Double.NaN; var dE = Double.NaN
    if (ks != null && ks.isNotEmpty()) {
        val f = geo.byCode['a'.code + ks[0]]!!; val l = geo.byCode['a'.code + ks[ks.size - 1]]!!
        dS = hypot(sx - f.cx / pitch, sy - f.cy / pitch); dE = hypot(ex - l.cx / pitch, ey - l.cy / pitch)
    }
    sb.append('\t').append(t.size).append('\t').append(dur).append('\t').append(f4(len)).append('\t').append(f4(pathLen)).append('\t')
        .append(f4(if (dur > 0) len / dur * 1000 else 0.0)).append('\t').append(f4(turn)).append('\t').append(f4(pathTurn))
        .append('\t').append(f4(sx)).append('\t').append(f4(sy)).append('\t').append(f4(ex)).append('\t').append(f4(ey))
        .append('\t').append(kc(skey.code)).append('\t').append(kc(ekey.code)).append('\t').append(f4(dS)).append('\t').append(f4(dE))
    // the decoder
    val t0 = System.nanoTime()
    val sl = dec.shortlist(t)
    val ll = if (sl == null) DoubleArray(0) else dec.rescore(sl)
    val ms = (System.nanoTime() - t0) / 1e6
    val inLex = ks != null && ks.size >= 2 && lex.indexOf(w) >= 0
    val inList = sl != null && w in sl.words
    sb.append('\t').append(f4(ms)).append('\t').append(sl?.tokens ?: 0).append('\t').append(if (sl == null) -1 else if (inList) 1 else 0)
    val words = sl?.words ?: emptyList()
    val ctx = it.context
    val ngC = if (words.isEmpty()) DoubleArray(0) else ng.score(ctx, words)
    val ng0 = if (words.isEmpty()) DoubleArray(0) else ng.score(emptyList(), words)
    val uni = if (words.isEmpty()) DoubleArray(0) else un.score(emptyList(), words)
    // true word
    var tLL = Double.NaN; var tNg = Double.NaN; var tNg0 = Double.NaN; var tUni = Double.NaN
    if (inLex) {
        tLL = if (sl != null) dec.scorer.logLik(sl.trace, ks!!) else Double.NaN
        tNg = ng.score(ctx, listOf(w))[0]; tNg0 = ng.score(emptyList(), listOf(w))[0]; tUni = un.score(emptyList(), listOf(w))[0]
    }
    // model on the best by each order, plus the true word
    val ok = words.indices.filter { j -> ll[j] > Double.NEGATIVE_INFINITY }
    val ask = LinkedHashSet<String>()
    for (lmv in listOf(ngC, ng0, uni)) ok.sortedByDescending { j -> lmv[j] + p.alpha * ll[j] }.take(top).forEach { j -> ask += words[j] }
    if (inLex) ask += w
    val askL = ask.toList()
    val mC = HashMap<String, Double>(); val m0 = HashMap<String, Double>()
    if (model != null && askL.isNotEmpty()) {
        val a1 = model.score(ctx, askL); val a0 = model.score(emptyList(), askL)
        for ((j, x) in askL.withIndex()) { mC[x] = a1[j]; m0[x] = a0[j] }
    }
    sb.append('\t').append(f4(tLL)).append('\t').append(f4(tNg)).append('\t').append(f4(tNg0)).append('\t').append(f4(tUni))
        .append('\t').append(f4(mC[w] ?: Double.NaN)).append('\t').append(f4(m0[w] ?: Double.NaN)).append('\t')
    var first = true
    for (j in ok) {
        if (!first) sb.append(';'); first = false
        val x = words[j]
        sb.append(x).append(':').append(f4(ll[j])).append(':').append(f4(ngC[j])).append(':').append(f4(ng0[j])).append(':').append(f4(uni[j]))
            .append(':').append(f4(mC[x] ?: Double.NaN)).append(':').append(f4(m0[x] ?: Double.NaN))
    }
    return sb.append('\n').toString()
}
