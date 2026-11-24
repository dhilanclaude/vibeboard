// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import java.io.File

/**
 * `hwsdump`: for each How-We-Swipe swipe of a split, the decoder's best candidates with the features of a re-ranking, for fitting and judging a
 * mixture offline (docs/engine-swipe.md, "The model re-ranks swipes"). One TSV line per swipe to out=FILE:
 *   split, user, order, context words, word, inlist (0/1), today's rank with the context, today's rank without it (-1: not in the list), then per
 *   candidate word,shape,ngramCtx,ngram0,modelCtx,model0 (shape = log P(trace | word); n-gram and model = log P(word | context), "0" = empty context).
 * Candidates: the union of today's best [top] with and without the context (today = n-gram + alpha x shape). Keys: split, top (8), shard=i/n,
 * max, model=0 (no model scores), plus the usual system keys (params, set.K=V, asset, lexicon; -Dvb.llm.lib/-Dvb.llm.model for the model).
 */
fun SwipeEval.hwsDump() {
    val split = a["split"] ?: "dev"
    val sh = (a["shard"] ?: "0/1").split('/').map { it.toInt() }
    var items = hwsItems(split).filterIndexed { i, _ -> i % sh[1] == sh[0] }
    val max = (a["max"] ?: "0").toInt()
    if (max > 0 && items.size > max) items = items.take(max)
    val p = params()
    val dec = SwipeDecoder(lex, geo, p)
    val ng = lm("asset")
    val model = if (a["model"] == "0") null else lm("real")
    val top = (a["top"] ?: "8").toInt()
    val t0 = System.currentTimeMillis()
    File(a["out"] ?: "hwsdump-$split.tsv").bufferedWriter().use { out ->
        for ((k, it) in items.withIndex()) {
            val head = "$split\t${it.user}\t${it.order}\t${it.context.size}\t${it.word}"
            val sl = dec.shortlist(it.trace)
            if (sl == null) { out.write("$head\t0\t-1\t-1\n"); continue }
            val ll = dec.rescore(sl)
            val ctxs = listOf(it.context, emptyList())
            val ngs = ctxs.map { c -> ng.score(c, sl.words) }
            val ok = sl.words.indices.filter { i -> ll[i] > Double.NEGATIVE_INFINITY }
            val orders = ngs.map { g -> ok.sortedByDescending { i -> g[i] + p.alpha * ll[i] } }
            val ranks = orders.map { o -> o.indexOfFirst { i -> sl.words[i] == it.word } }
            val idx = LinkedHashSet<Int>()
            for (o in orders) o.take(top).forEach { i -> idx += i }
            val cand = idx.toList()
            val words = cand.map { i -> sl.words[i] }
            val ms = ctxs.map { c -> model?.score(c, words) ?: DoubleArray(words.size) }
            val sb = StringBuilder(head).append('\t').append(if (it.word in sl.words) 1 else 0).append('\t').append(ranks[0]).append('\t').append(ranks[1])
            for ((j, i) in cand.withIndex())
                sb.append('\t').append(words[j]).append(',').append("%.4f".format(ll[i])).append(',').append("%.4f".format(ngs[0][i])).append(',')
                    .append("%.4f".format(ngs[1][i])).append(',').append("%.4f".format(ms[0][j])).append(',').append("%.4f".format(ms[1][j]))
            out.write(sb.append('\n').toString())
            if (k % 100 == 99) { val s = (System.currentTimeMillis() - t0) / 1000.0; status("${k + 1}/${items.size} swipes, ${"%.1f".format((k + 1) / s)}/s, eta ${"%.0f".format((items.size - k - 1) / ((k + 1) / s))} s") }
        }
    }
    status("done ${items.size} swipes")
}

/**
 * `spacetail`: what ending a word swipe on the space bar does to the decoder, on real How-We-Swipe traces with a synthetic run-on: from the trace's last
 * point the finger keeps its direction a little, then bends down on to the space bar (quadratic curve, the trace's own end speed, 3 px noise, a few points
 * on the bar). Counts top-1 for the trace alone, with the run-on as it is, cut at the bar (SwipeEnds.trimSpace) and cut back to where the run-on starts
 * (SwipeEnds.trimRunOn). Keys: split, max (2000), seed, plus the system keys.
 */
fun SwipeEval.spaceTail() {
    val split = a["split"] ?: "dev"
    val rnd = java.util.Random((a["seed"] ?: "9").toLong())
    val items = hwsItems(split).shuffled(java.util.Random(5)).take((a["max"] ?: "2000").toInt())
    val p = params()
    val dec = SwipeDecoder(lex, geo, p)
    val ng = lm("asset")
    val space = geo.byCode[32]!!
    val acc = Acc()
    fun top1(t: SwipeTrace?, it: Item): Boolean = t != null && dec.decode(t, it.context, ng, 1).firstOrNull()?.word == it.word
    fun best(it: Item, vararg ts: SwipeTrace?): Boolean {
        var bp = -1.0; var bw: String? = null
        for (t in ts) { if (t == null) continue; val c = dec.decode(t, it.context, ng, 1).firstOrNull() ?: continue; if (c.posterior > bp) { bp = c.posterior; bw = c.word } }
        return bw == it.word
    }
    for ((k, it) in items.withIndex()) {
        val t = it.trace; val n = t.size
        if (n < 4) continue
        val x0 = t.xs[n - 1].toDouble(); val y0 = t.ys[n - 1].toDouble()
        val m = maxOf(0, n - 1 - maxOf(2, n / 4))
        val seg = Math.hypot(x0 - t.xs[m], y0 - t.ys[m]); val dt = (t.times[n - 1] - t.times[m]).coerceAtLeast(1)
        val speed = (seg / dt).coerceIn(0.3, 3.0)                                  // px per ms
        val ux = if (seg > 0) (x0 - t.xs[m]) / seg else 0.0; val uy = if (seg > 0) (y0 - t.ys[m]) / seg else 1.0
        val tx = space.cx + (rnd.nextDouble() - 0.5) * 0.6 * space.w; val ty = space.cy + (rnd.nextDouble() - 0.5) * 0.4 * space.h
        val dist = Math.hypot(tx - x0, ty - y0)
        val cx = x0 + ux * 0.35 * dist; val cy = y0 + uy * 0.35 * dist
        val steps = maxOf(3, (dist / (speed * 8)).toInt())
        val xs = t.xs.toMutableList(); val ys = t.ys.toMutableList(); val ts = t.times.toMutableList()
        var time = t.times[n - 1]
        for (s in 1..steps + 2) {
            val f = minOf(1.0, s.toDouble() / steps)
            val bx = (1 - f) * (1 - f) * x0 + 2 * f * (1 - f) * cx + f * f * tx; val by = (1 - f) * (1 - f) * y0 + 2 * f * (1 - f) * cy + f * f * ty
            time += 8
            xs += Math.round(bx + 3 * rnd.nextGaussian()).toInt(); ys += Math.round(by + 3 * rnd.nextGaussian()).toInt(); ts += time
        }
        val tt = SwipeTrace(xs.toIntArray(), ys.toIntArray(), ts.toIntArray())
        val tags = listOf("all", if (geo.printedKey(x0, y0).cy > geo.byCode['a'.code]!!.cy + 1) "lastrow3" else "lastrow12")
        val r = listOf("alone" to top1(t, it), "cut_at_bar" to top1(SwipeEnds.trimSpace(tt, geo), it),
            "cut_runon" to top1(SwipeEnds.trimRunOn(tt, geo), it)) + listOf(0.25, 0.3, 0.4).map { tol -> "cut_runon_tol$tol" to top1(SwipeEnds.trimRunOn(tt, geo, tol), it) } +
            listOf(0.0 to 0.3, 0.08 to 0.3, 0.08 to 0.4, 0.15 to 0.4).map { (lo, hi) -> "post_${lo}_$hi" to best(it, if (lo == 0.0) SwipeEnds.trimSpace(tt, geo) else SwipeEnds.trimRunOn(tt, geo, lo), SwipeEnds.trimRunOn(tt, geo, hi)) }
        for (tag in tags) for ((nm, ok) in r) { acc.add("$tag $nm", "n"); if (ok) acc.add("$tag $nm", "top1") }
        if (k % 100 == 99) status("${k + 1}/${items.size}")
    }
    acc.print()
}
