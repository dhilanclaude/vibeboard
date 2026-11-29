// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import java.io.File
import java.util.Random

/** One line of an `hwsclass` dump (SwipeClassify.kt). */
class ClassRow(f: List<String>) {
    class Cand(val word: String, val ll: Double, val ng: Double, val ng0: Double, val uni: Double, val m: Double, val m0: Double)

    val split = f[0]; val user = f[1]; val group = f[2]; val status = f[4]; val word = f[5]; val context = f[6]
    val npts = f[7].toInt(); val dur = f[8].toInt(); val len = num(f[9]); val pathLen = num(f[10]); val speed = num(f[11])
    val turn = num(f[12]); val pathTurn = num(f[13]); val sx = num(f[14]); val sy = num(f[15]); val ex = num(f[16]); val ey = num(f[17])
    val startKey = f[18]; val endKey = f[19]; val dStart = num(f[20]); val dEnd = num(f[21]); val ms = num(f[22])
    val inList = f[24].toInt(); val tLL = num(f[25]); val tNg = num(f[26]); val tNg0 = num(f[27]); val tUni = num(f[28]); val tM = num(f[29]); val tM0 = num(f[30])
    val cands: List<Cand> = if (f.size < 32 || f[31].isEmpty()) emptyList() else f[31].split(';').map { c ->
        val p = c.split(':'); Cand(p[0], num(p[1]), num(p[2]), num(p[3]), num(p[4]), num(p[5]), num(p[6]))
    }
    val keys: IntArray? = SwipeKeys.pathKeys(word)

    companion object {
        fun num(s: String): Double = when (s) { "nan" -> Double.NaN; "-inf" -> Double.NEGATIVE_INFINITY; "inf" -> Double.POSITIVE_INFINITY; else -> s.toDouble() }
        fun read(file: String): List<ClassRow> = File(file).useLines { ls -> ls.filter { it.isNotEmpty() }.map { ClassRow(it.split('\t')) }.toList() }
    }
}

/** A ranking rule over a row's candidates: returns the candidate words best first. */
fun interface Ranker { fun rank(r: ClassRow): List<String> }

/**
 * `classtab`: the failure table and the systems' top-1 / top-3 with 95% intervals (bootstrap over users) from `hwsclass` dumps.
 * Keys: dir (the dump directory), splits (dev,test), alpha (0.5), wn / wm (the model mixture's n-gram and model weights; 0.4 / 1.0), sys (the
 * system the failure table classifies; ngram), boot (1000).
 */
class SwipeClassTab(val a: Map<String, String>) {
    val alpha = (a["alpha"] ?: "0.5").toDouble()
    val wn = (a["wn"] ?: "0.4").toDouble(); val wm = (a["wm"] ?: "1.0").toDouble()
    val boot = (a["boot"] ?: "1000").toInt()

    fun byScore(r: ClassRow, s: (ClassRow.Cand) -> Double): List<String> =
        r.cands.withIndex().sortedWith(compareByDescending<IndexedValue<ClassRow.Cand>> { s(it.value) }.thenBy { it.index }).map { it.value.word }

    /** the decoder's best [SwipeMix.CANDIDATES] by n-gram order re-ranked with the model (SwipeMix), the rest in the decoder's order */
    fun mixed(r: ClassRow, ctx: Boolean, wn: Double, wm: Double): List<String> {
        val base = r.cands.withIndex().sortedWith(compareByDescending<IndexedValue<ClassRow.Cand>> { (if (ctx) it.value.ng else it.value.ng0) + alpha * it.value.ll }.thenBy { it.index }).map { it.value }
        val head = base.take(SwipeMix.CANDIDATES)
        if (head.any { (if (ctx) it.m else it.m0).isNaN() }) return base.map { it.word }
        val re = head.withIndex().sortedWith(compareByDescending<IndexedValue<ClassRow.Cand>> { val c = it.value; c.ll + wn * (if (ctx) c.ng else c.ng0) + wm * (if (ctx) c.m else c.m0) }.thenBy { it.index }).map { it.value.word }
        return re + base.drop(SwipeMix.CANDIDATES).map { it.word }
    }

    val systems: LinkedHashMap<String, Ranker> = linkedMapOf(
        "shape" to Ranker { r -> byScore(r) { it.ll } },
        "unigram" to Ranker { r -> byScore(r) { it.uni + alpha * it.ll } },
        "ngram_noctx" to Ranker { r -> byScore(r) { it.ng0 + alpha * it.ll } },
        "ngram" to Ranker { r -> byScore(r) { it.ng + alpha * it.ll } },
        "ngram+model" to Ranker { r -> mixed(r, true, wn, wm) },
        "ngram+model_noctx" to Ranker { r -> mixed(r, false, wn, wm) },
    )

    fun rankOf(r: ClassRow, s: Ranker): Int = s.rank(r).indexOf(r.word)

    /** top-1 and top-3 (percent) with a 95% bootstrap interval over users; [d] = per-row (top1, top3) as 0/1 */
    fun ci(rows: List<ClassRow>, d: (ClassRow) -> Pair<Double, Double>): String {
        val users = rows.groupBy { it.user }.values.toList()
        val sums = users.map { u -> var a1 = 0.0; var a3 = 0.0; for (r in u) { val (x, y) = d(r); a1 += x; a3 += y }; doubleArrayOf(a1, a3, u.size.toDouble()) }
        fun pct(s: List<DoubleArray>, k: Int) = 100 * s.sumOf { it[k] } / s.sumOf { it[2] }
        val rnd = Random(7)
        val b1 = DoubleArray(boot); val b3 = DoubleArray(boot)
        for (b in 0 until boot) {
            var a1 = 0.0; var a3 = 0.0; var n = 0.0
            repeat(sums.size) { val s = sums[rnd.nextInt(sums.size)]; a1 += s[0]; a3 += s[1]; n += s[2] }
            b1[b] = 100 * a1 / n; b3[b] = 100 * a3 / n
        }
        b1.sort(); b3.sort()
        val lo = (boot * 0.025).toInt(); val hi = (boot * 0.975).toInt().coerceAtMost(boot - 1)
        return "%.2f [%.2f, %.2f]\t%.2f [%.2f, %.2f]".format(pct(sums, 0), b1[lo], b1[hi], pct(sums, 1), b3[lo], b3[hi])
    }

    fun systemTable(rows: List<ClassRow>, names: Collection<String> = systems.keys) {
        println("system\tn\ttop-1 [95%]\ttop-3 [95%]")
        for (nm in names) {
            val s = systems[nm]!!
            if (nm.contains("model") && rows.none { r -> r.cands.any { !it.m.isNaN() } }) continue
            println("$nm\t${rows.size}\t" + ci(rows) { r -> val k = rankOf(r, s); Pair(if (k == 0) 1.0 else 0.0, if (k in 0..2) 1.0 else 0.0) })
        }
    }

    /** paired difference of top-1 and top-3 (points) between two rankers, 95% bootstrap interval over users */
    fun diff(rows: List<ClassRow>, s1: Ranker, s0: Ranker): String = ci(rows) { r ->
        val k1 = rankOf(r, s1); val k0 = rankOf(r, s0)
        Pair((if (k1 == 0) 1.0 else 0.0) - (if (k0 == 0) 1.0 else 0.0), (if (k1 in 0..2) 1.0 else 0.0) - (if (k0 in 0..2) 1.0 else 0.0))
    }

    val CLASSES = listOf("tap", "unalignable", "search_would_win", "search_would_lose", "rank_twin", "rank_lm_over_shape", "rank_shape_over_lm", "rank_both_prefer_other")

    /** the primary failure class of a row the ranker [s] gets wrong at top-1 (null when it is right) */
    fun failClass(r: ClassRow, s: Ranker, lmOf: (ClassRow.Cand) -> Double, tLm: Double): String? {
        val order = s.rank(r)
        if (order.isNotEmpty() && order[0] == r.word) return null
        if (r.inList == -1 || order.isEmpty()) return "tap"
        if (r.inList == 0 || r.cands.none { it.word == r.word }) {
            if (r.tLL == Double.NEGATIVE_INFINITY || r.tLL.isNaN()) return "unalignable"
            val best = r.cands.maxOf { lmOf(it) + alpha * it.ll }
            return if (tLm + alpha * r.tLL >= best) "search_would_win" else "search_would_lose"
        }
        val w = r.cands.first { it.word == order[0] }; val t = r.cands.first { it.word == r.word }
        if (SwipeKeys.pathKeys(w.word)?.contentEquals(r.keys) == true) return "rank_twin"
        return if (w.ll > t.ll && lmOf(w) >= lmOf(t)) "rank_both_prefer_other" else if (w.ll <= t.ll) "rank_lm_over_shape" else "rank_shape_over_lm"
    }

    fun quint(rows: List<ClassRow>, v: (ClassRow) -> Double): (ClassRow) -> String {
        val xs = rows.map(v).filter { it.isFinite() }.sorted()
        val cuts = (1..4).map { xs[(xs.size * it / 5).coerceAtMost(xs.size - 1)] }
        return { r -> val x = v(r); if (!x.isFinite()) "nan" else { val q = cuts.count { x > it }; "Q${q + 1}(${if (q == 0) "<" else ">"}%.2f)".format(if (q == 0) cuts[0] else cuts[q - 1]) } }
    }

    fun attrs(rows: List<ClassRow>): LinkedHashMap<String, (ClassRow) -> String> {
        val first = { r: ClassRow -> r.word.first { it != '\'' } }
        val last = { r: ClassRow -> r.word.last { it != '\'' } }
        return linkedMapOf(
            "all" to { _ -> "all" },
            "letters" to { r -> val n = r.word.count { it != '\'' }; when { n <= 2 -> "2"; n == 3 -> "3"; n <= 5 -> "4-5"; n <= 8 -> "6-8"; else -> "9+" } },
            "doubled_letter" to { r -> if (r.word.zipWithNext().any { (x, y) -> x == y }) "yes" else "no" },
            "loop_revisit" to { r -> val k = r.keys!!; if (k.indices.any { i -> (i + 2 until k.size).any { j -> k[j] == k[i] } }) "yes" else "no" },
            "start_key" to { r -> if (r.startKey == first(r).toString()) "right" else if (r.dStart < 1.0) "wrong<1key" else "wrong>=1key" },
            "end_key" to { r -> if (r.endKey == last(r).toString()) "right" else if (r.dEnd < 1.0) "wrong<1key" else "wrong>=1key" },
            "speed_keys_per_s" to quint(rows) { it.speed },
            "wiggle_turn_minus_path" to quint(rows) { it.turn - it.pathTurn },
            "len_ratio_trace_over_path" to quint(rows) { if (it.pathLen > 0) it.len / it.pathLen else Double.NaN },
            "finger" to { r -> r.group },
            "start_column" to { r -> when { r.sx < 1.0 -> "left_edge"; r.sx > 9.0 -> "right_edge"; else -> "inner" } },
            "end_column" to { r -> when { r.ex < 1.0 -> "left_edge"; r.ex > 9.0 -> "right_edge"; else -> "inner" } },
            "end_row" to { r -> val row = Math.round((r.ey * 108 - 229) / 142.5).toInt(); when { row < 0 -> "above_top"; row <= 2 -> "row${row + 1}"; else -> "below_letters" } },
        )
    }

    fun failTable(rows: List<ClassRow>, sysName: String) {
        val s = systems[sysName]!!
        val ctx = !sysName.contains("noctx")
        val lmOf: (ClassRow.Cand) -> Double = when (sysName) { "unigram" -> { c -> c.uni }; "ngram_noctx" -> { c -> c.ng0 }; "shape" -> { _ -> 0.0 }; else -> { c -> if (ctx) c.ng else c.ng0 } }
        val cls = rows.map { r -> failClass(r, s, lmOf, when (sysName) { "unigram" -> r.tUni; "ngram_noctx" -> r.tNg0; "shape" -> 0.0; else -> if (ctx) r.tNg else r.tNg0 }) }
        val nf = cls.count { it != null }
        println("FAILURE TABLE ($sysName): ${rows.size} swipes, $nf wrong at top-1")
        println("attribute\tvalue\tn\ttop-1%\twrong\tshare_of_wrong%\t" + CLASSES.joinToString("\t"))
        for ((an, af) in attrs(rows)) {
            val g = rows.indices.groupBy { af(rows[it]) }.toSortedMap()
            for ((v, idx) in g) {
                val wrong = idx.filter { cls[it] != null }
                val by = CLASSES.map { c -> wrong.count { cls[it] == c } }
                println("$an\t$v\t${idx.size}\t%.1f\t${wrong.size}\t%.1f\t".format(100.0 * (idx.size - wrong.size) / idx.size, 100.0 * wrong.size / maxOf(1, nf)) + by.joinToString("\t"))
            }
        }
        // ranking faults: by how much, and would the model with the context have fixed it
        val mix = systems["ngram+model"]!!
        val hasModel = rows.any { r -> r.cands.any { !it.m.isNaN() } }
        println("RANK FAULTS ($sysName): margin (nats of the system's score, winner minus true word) / true word's rank / fixed by the model mixture with context")
        val marg = HashMap<String, Int>(); val rk = HashMap<String, Int>(); var fixed = 0; var nr = 0; var fixedNoTwin = 0; var nrNoTwin = 0
        for ((i, r) in rows.withIndex()) {
            val c = cls[i] ?: continue
            if (!c.startsWith("rank")) continue
            nr++
            val order = s.rank(r); val w = r.cands.first { it.word == order[0] }; val t = r.cands.first { it.word == r.word }
            val m = (lmOf(w) + alpha * w.ll) - (lmOf(t) + alpha * t.ll)
            val mb = when { m < 0.5 -> "<0.5"; m < 1 -> "0.5-1"; m < 2 -> "1-2"; m < 4 -> "2-4"; m < 8 -> "4-8"; else -> ">=8" }
            marg[mb] = (marg[mb] ?: 0) + 1
            val k = order.indexOf(r.word); val kb = when (k) { 1 -> "2"; 2 -> "3"; in 3..4 -> "4-5"; else -> ">5" }
            rk[kb] = (rk[kb] ?: 0) + 1
            if (hasModel && rankOf(r, mix) == 0) fixed++
            if (c != "rank_twin") { nrNoTwin++; if (hasModel && rankOf(r, mix) == 0) fixedNoTwin++ }
        }
        println("margin\t" + listOf("<0.5", "0.5-1", "1-2", "2-4", "4-8", ">=8").joinToString("\t") { "$it=${marg[it] ?: 0}" })
        println("true_rank\t" + listOf("2", "3", "4-5", ">5").joinToString("\t") { "$it=${rk[it] ?: 0}" })
        if (hasModel) println("fixed_by_model_mixture\t$fixed of $nr rank faults ($fixedNoTwin of $nrNoTwin without twins)")
    }

    fun statusTable(all: List<ClassRow>) {
        println("STATUS (rows the other modes skip): status\tn\tdecoded(not tap)\ttop-1 where the word is a candidate")
        for ((st, g) in all.groupBy { it.status }.toSortedMap()) {
            val dec = g.count { it.inList != -1 }
            val ok = g.count { r -> r.cands.isNotEmpty() && byScore(r) { it.ng + alpha * it.ll }.firstOrNull() == r.word.lowercase() }
            println("$st\t${g.size}\t$dec\t$ok")
        }
    }

    /** per-swipe weight of the shape term: alpha x (speed / 10 keys/s)^g1 x (trace length / 5 keys)^g2 (only what the trace itself tells) */
    fun alphaOf(r: ClassRow, a0: Double, g1: Double, g2: Double): Double =
        a0 * Math.pow((r.speed / 10).coerceIn(0.2, 5.0), g1) * Math.pow((r.len / 5).coerceIn(0.1, 10.0), g2)

    fun alphaRanker(a0: Double, g1: Double, g2: Double, ctx: Boolean = true) = Ranker { r -> val al = alphaOf(r, a0, g1, g2); byScore(r) { (if (ctx) it.ng else it.ng0) + al * it.ll } }

    fun top1(rows: List<ClassRow>, s: Ranker): Int = rows.count { r -> s.rank(r).firstOrNull() == r.word }

    /** grid fit of (a0, g1, g2) for the most top-1 on [rows] */
    fun fitAlpha(rows: List<ClassRow>): DoubleArray {
        var best = doubleArrayOf(alpha, 0.0, 0.0); var bestN = top1(rows, alphaRanker(alpha, 0.0, 0.0))
        println("fit alpha: base a0=$alpha g1=0 g2=0 top-1 $bestN of ${rows.size}")
        for (a0 in listOf(0.35, 0.4, 0.45, 0.5, 0.55, 0.6, 0.7)) for (g1 in listOf(-0.75, -0.5, -0.25, 0.0, 0.25)) for (g2 in listOf(-0.5, -0.25, 0.0, 0.25, 0.5)) {
            val n = top1(rows, alphaRanker(a0, g1, g2))
            if (n > bestN) { bestN = n; best = doubleArrayOf(a0, g1, g2) }
        }
        println("fit alpha: best a0=${best[0]} g1=${best[1]} g2=${best[2]} top-1 $bestN of ${rows.size}")
        return best
    }

    /** fitted model mixture weights (ngram weight, model weight) over the decoder's best [k] for the most top-1 on [rows] */
    fun fitMix(rows: List<ClassRow>): DoubleArray {
        var best = doubleArrayOf(wn, wm); var bestN = top1(rows, Ranker { r -> mixed(r, true, wn, wm) })
        println("fit mix: base wn=$wn wm=$wm top-1 $bestN of ${rows.size}")
        for (x in listOf(0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.8, 1.0, 1.3)) for (y in listOf(0.4, 0.6, 0.8, 1.0, 1.2, 1.4, 1.7, 2.0, 2.5)) {
            val n = top1(rows, Ranker { r -> mixed(r, true, x, y) })
            if (n > bestN) { bestN = n; best = doubleArrayOf(x, y) }
        }
        println("fit mix: best wn=${best[0]} wm=${best[1]} top-1 $bestN of ${rows.size}")
        return best
    }

    /** `fit=1`: fit on fitsplits (fit,dev), report on the other splits against the base rule */
    fun fitAndReport(dir: String) {
        val fitRows = (a["fitsplits"] ?: "fit,dev").split(',').flatMap { ClassRow.read("$dir/$it.tsv").filter { r -> r.status == "ok" } }
        val al = fitAlpha(fitRows)
        val hasModel = fitRows.any { r -> r.cands.any { !it.m.isNaN() } }
        val mx = if (hasModel) fitMix(fitRows) else null
        for (sp in (a["splits"] ?: "test").split(',')) {
            val rows = ClassRow.read("$dir/$sp.tsv").filter { it.status == "ok" }
            println("==== report $sp (${rows.size})")
            val base = systems["ngram"]!!; val sa = alphaRanker(al[0], al[1], al[2])
            println("ngram base\t" + ci(rows) { r -> val k = rankOf(r, base); Pair(if (k == 0) 1.0 else 0.0, if (k in 0..2) 1.0 else 0.0) })
            println("ngram per-swipe alpha\t" + ci(rows) { r -> val k = rankOf(r, sa); Pair(if (k == 0) 1.0 else 0.0, if (k in 0..2) 1.0 else 0.0) })
            println("diff per-swipe alpha - base\t" + diff(rows, sa, base))
            if (mx != null) {
                val m0 = Ranker { r -> mixed(r, true, wn, wm) }; val m1 = Ranker { r -> mixed(r, true, mx[0], mx[1]) }
                println("model mix generic\t" + ci(rows) { r -> val k = rankOf(r, m0); Pair(if (k == 0) 1.0 else 0.0, if (k in 0..2) 1.0 else 0.0) })
                println("model mix fitted\t" + ci(rows) { r -> val k = rankOf(r, m1); Pair(if (k == 0) 1.0 else 0.0, if (k in 0..2) 1.0 else 0.0) })
                println("diff fitted mix - generic\t" + diff(rows, m1, m0))
                println("diff fitted mix - ngram base\t" + diff(rows, m1, base))
            }
        }
    }

    /** [ci] over aligned row pairs (the same swipes decoded by two systems), grouped by user */
    fun ciPairs(pairs: List<Pair<ClassRow, ClassRow>>, d: (ClassRow, ClassRow) -> Pair<Double, Double>): String {
        val idx = HashMap<ClassRow, Pair<ClassRow, ClassRow>>(); for (p in pairs) idx[p.first] = p
        return ci(pairs.map { it.first }) { r -> val p = idx[r]!!; d(p.first, p.second) }
    }

    /**
     * `compare=A,B,...` (dump directories under root, default ~/sw2/out): each system on the same swipes, with the paired difference from the
     * first; csys = the ranking (ngram, unigram, ngram+model with wn / wm; wn2 / wm2 for the other directories); also the single-thread decode
     * time (median and 90th percentile after 300 warm-up swipes) when the dump was made with threads=1. alpha2: the other directories' alpha.
     */
    fun compareRun() {
        val root = a["root"] ?: "${System.getProperty("user.home")}/sw2/out"
        val dirs = a["compare"]!!.split(',')
        val sys0 = a["csys"] ?: "ngram"
        val wn2 = (a["wn2"] ?: "$wn").toDouble(); val wm2 = (a["wm2"] ?: "$wm").toDouble()
        for (sp in (a["splits"] ?: "test").split(',')) {
            val base = ClassRow.read("$root/${dirs[0]}/$sp.tsv")
            println("==== compare $sp ($sys0; first = ${dirs[0]})")
            println("system\tn\ttop-1 [95%]\ttop-3 [95%]\tdiff top-1 [95%]\tdiff top-3 [95%]\tempty\tms_median\tms_p90")
            val s0: Ranker = if (sys0 == "ngram+model") Ranker { r -> mixed(r, true, wn, wm) } else systems[sys0]!!
            for ((di, d) in dirs.withIndex()) {
                val rows = ClassRow.read("$root/$d/$sp.tsv")
                require(rows.size == base.size) { "$d has ${rows.size} rows, ${dirs[0]} ${base.size}" }
                val pairs = base.indices.filter { base[it].status == "ok" }.map { base[it] to rows[it] }
                require(pairs.all { it.first.word == it.second.word && it.first.user == it.second.user }) { "$d is not aligned with ${dirs[0]}" }
                // the other directories may come from a decoder with another alpha (alpha2): their rankings use it
                val o = if (di == 0 || a["alpha2"] == null) this else SwipeClassTab(a + ("alpha" to a["alpha2"]!!))
                val s1: Ranker = if (sys0 == "ngram+model") (if (di == 0) s0 else Ranker { r -> o.mixed(r, true, wn2, wm2) }) else o.systems[sys0]!!
                fun hit(r: ClassRow, s: Ranker): Pair<Double, Double> { val k = rankOf(r, s); return Pair(if (k == 0) 1.0 else 0.0, if (k in 0..2) 1.0 else 0.0) }
                val own = ci(pairs.map { it.second }) { r -> hit(r, s1) }
                val df = ciPairs(pairs) { r0, r1 -> val h1 = hit(r1, s1); val h0 = hit(r0, s0); Pair(h1.first - h0.first, h1.second - h0.second) }
                val ms = pairs.map { it.second.ms }.drop(300).sorted()
                val empty = pairs.count { it.second.cands.isEmpty() }
                println("$d\t${pairs.size}\t$own\t$df\t$empty\t%.2f\t%.2f".format(if (ms.isEmpty()) 0.0 else ms[ms.size / 2], if (ms.isEmpty()) 0.0 else ms[ms.size * 9 / 10]))
            }
        }
    }

    fun run() {
        if (a["compare"] != null) { compareRun(); return }
        val dir = a["dir"] ?: error("dir=")
        if (a["fit"] == "1") { fitAndReport(dir); return }
        for (sp in (a["splits"] ?: "dev,test").split(',')) {
            val all = ClassRow.read("$dir/$sp.tsv")
            val rows = all.filter { it.status == "ok" }
            println("==== split $sp: ${rows.size} usable swipes (${all.size} with the skipped ones)")
            statusTable(all)
            systemTable(rows)
            println("mean decode ms (shortlist + rescoring, shared machine): %.2f".format(rows.map { it.ms }.average()))
            failTable(rows, a["sys"] ?: "ngram")
        }
    }
}
