// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import java.io.File
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.ln

/**
 * `shapefit`: discriminative fit of the swipe likelihood's global parameters (docs/engine-swipe.md, section 10.2). The population fit (`hwsfit`,
 * [SwipeFit]) maximizes the likelihood of each trace under its own word; what decides a swipe is how the true word compares with the words next
 * to it. Here the parameters are chosen to maximize the number of swipes whose true word ranks first among the decoder's shortlist (n-gram with the
 * sentence context + alpha x shape), by coordinate search, on How-We-Swipe fit users; the dev users are reported alongside, the test users never.
 * (Maximizing the mean log posterior instead flattens the model: it trades top-1 for the hopeless swipes, alpha 0.3 and sX 1.5 after one round.)
 * The shortlist comes once from the start parameters with a wide beam (fitbeam, 1000) plus the true word, so the search is not part of the fit.
 * Keys: max (20000 fit swipes), devmax (6000), rounds (3), fitbeam (1000), names (the parameters to fit, comma separated), out (params file),
 * threads, plus the usual system keys (params=FILE start, set.K=V).
 */
fun SwipeEval.shapeFit() {
    val p0 = params()
    val names = (a["names"] ?: "alpha,sX,sY,sbX,sbY,sStart,sAlong,sPerp,endShift,muY,stay,speedExp,tailEps,endEps").split(',')
    val pool = Executors.newFixedThreadPool(threads)

    class Pre(val r: Resampled, val keys: Array<IntArray>, val lm: DoubleArray, val found: Boolean)

    fun prepare(items: List<Item>): List<Pre> {
        val sp = p0.copy(); sp.beam = (a["fitbeam"] ?: "1000").toInt()
        val chunks = items.chunked((items.size + threads - 1) / threads)
        return chunks.map { ch -> pool.submit(Callable {
            val dec = SwipeDecoder(lex, geo, sp); val ng = lm("asset")
            ch.mapNotNull { it ->
                val sl = dec.shortlist(it.trace) ?: return@mapNotNull null
                val ws = ArrayList<String>(sl.words.distinct())
                val found = it.word in ws
                ws.remove(it.word); ws.add(0, it.word)                       // index 0 = the true word
                val ks = ws.mapNotNull { w -> SwipeKeys.pathKeys(w)?.takeIf { k -> k.size >= 2 }?.let { k -> w to k } }
                if (ks.isEmpty() || ks[0].first != it.word) return@mapNotNull null
                Pre(sl.trace, ks.map { k -> k.second }.toTypedArray(), ng.score(it.context, ks.map { k -> k.first }), found)
            }
        }) }.flatMap { it.get() }
    }

    /** mean -log posterior of the true word, and top-1 counted only where the search found it */
    fun eval(pre: List<Pre>, p: SwipeParams): Pair<Double, Int> {
        val chunks = pre.chunked((pre.size + threads - 1) / threads)
        val res = chunks.map { ch -> pool.submit(Callable {
            val sc = SwipeScorer(SwipeKeys(geo, p), p)
            var nll = 0.0; var top = 0
            for (x in ch) {
                val s = DoubleArray(x.keys.size) { j -> val l = sc.logLik(x.r, x.keys[j]); if (l == Double.NEGATIVE_INFINITY) l else x.lm[j] + p.alpha * l }
                val mx = s.maxOrNull()!!
                if (s[0] == Double.NEGATIVE_INFINITY || mx == Double.NEGATIVE_INFINITY) { nll += 20.0; continue }
                var z = 0.0; for (v in s) if (v > Double.NEGATIVE_INFINITY) z += exp(v - mx)
                nll += minOf(20.0, -(s[0] - mx - ln(z)))
                if (x.found && (1 until s.size).all { s[it] < s[0] }) top++
            }
            Pair(nll, top)
        }) }.map { it.get() }
        return Pair(res.sumOf { it.first } / pre.size, res.sumOf { it.second })
    }

    fun get(p: SwipeParams, k: String): Double = when (k) { "stay" -> p.trans[0]; else -> p.toText().lines().first { it.startsWith("$k=") }.substringAfter('=').toDouble() }
    fun withValue(p: SwipeParams, k: String, v: Double): SwipeParams {
        val q = p.copy()
        if (k == "stay") { val s = v.coerceIn(0.02, 0.6); q.trans = doubleArrayOf(s, 1 - s - q.trans[2] - q.trans[3], q.trans[2], q.trans[3]) } else require(q.set(k, v.toString()))
        return q
    }
    /** candidate values for one coordinate step of size [st] (relative for the sds, absolute for the others) */
    fun steps(k: String, v: Double, st: Double): List<Double> = when (k) {
        "endShift", "muY", "muX", "speedExp", "stay" -> listOf(v - st * 0.5, v + st * 0.5)
        "tailEps", "endEps" -> if (v <= 0) listOf(0.003, 0.01, 0.03) else listOf(v / (1 + 2 * st), v * (1 + 2 * st))
        else -> listOf(v / (1 + st), v * (1 + st))
    }

    val all = hwsItems("fit")
    val fitItems = all.shuffled(Random(11)).take((a["max"] ?: "20000").toInt())
    val devItems = hwsItems("dev").shuffled(Random(12)).take((a["devmax"] ?: "6000").toInt())
    status("preparing shortlists")
    val fitPre = prepare(fitItems); val devPre = prepare(devItems)
    var p = p0
    var (best, bt) = eval(fitPre, p)
    val (d0, dt0) = eval(devPre, p)
    println("start: fit nll %.4f top-1 %d/%d (found %d); dev nll %.4f top-1 %d/%d".format(best, bt, fitPre.size, fitPre.count { it.found }, d0, dt0, devPre.size))
    var st = 0.3
    for (round in 1..(a["rounds"] ?: "3").toInt()) {
        for (k in names) {
            val v = get(p, k)
            var moved = true; var guard = 0
            while (moved && guard++ < 6) {
                moved = false
                for (nv in steps(k, get(p, k), st)) {
                    val q = withValue(p, k, nv); val (e, t) = eval(fitPre, q)
                    if (t > bt) { best = e; bt = t; p = q; moved = true }
                }
            }
            println("round $round $k: %.4f -> %.4f   fit nll %.4f top-1 %d".format(v, get(p, k), best, bt))
            status("round $round $k nll %.4f".format(best))
        }
        val (d, dt) = eval(devPre, p)
        println("after round $round: fit nll %.4f top-1 %d; dev nll %.4f top-1 %d/%d".format(best, bt, d, dt, devPre.size))
        st /= 2
    }
    File(a["out"] ?: "shapefit-params.txt").writeText("# shapefit on ${fitPre.size} How-We-Swipe fit swipes: mean -log posterior %.4f\n".format(best) + p.toText())
    pool.shutdown()
    status("done shapefit")
}
