// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

private fun lab(c: Int) = if (c == Int.MIN_VALUE) "-" else if (c == 32) "_" else if (c in 33..126) c.toChar().toString() else "#$c"

/**
 * `regionslivers`: decision maps of a long-learned state (export=PATH: the learned centers and widths, as `regionlearned`) over many priors, looking for thin
 * pieces of a key's region (slivers) and second pieces (islands). A sliver width W mm: a connected piece of region cells that no disk of diameter W mm inside
 * the region covers, with a longest side of at least `minext` mm (default 3). Pixels per mm: `ppmm` (default 16.85, a 428 ppi phone), the map's cell `step` px.
 * Arguments: export=, data=, asset= (as priorFor), text=FILE (public sentences, one per line), sentences=N, seed=, mode=free|balanced|protected, gamma=G[,G2..],
 * slip=S, rest=0|1 (the Free mode's limits at rest), widths=1,2,3 (mm), minext=3, peaked=1 (also priors that are sure of one letter: confidence 0.5,0.8,0.95,0.99 for each of the 26),
 * nocontext=1 (also the map without a prior), png=DIR (crops of the first flagged maps, device scale 1), pngmax=N, list=N (print the first N pieces), step=2.
 * Prints counts only (and, with list=, the position and the context of the first pieces: contexts are public text).
 */
fun regionSlivers(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val ex = ExportReader.read(a["export"] ?: error("export=PATH"))
    val ref = ex.referenceProfile(); val geo = ref.geometry(); val sums = ex.modelSums(ref)
    val slip = (a["slip"] ?: "0.015").toDouble()
    val tm = TouchModel.fit(geo, sums, FitOptions(slip = slip))
    val sg = TapField.sharedSigmas(tm); val off = TapField.offsetsOf(tm)
    val step = (a["step"] ?: "2").toInt()
    val ppmm = (a["ppmm"] ?: "16.85").toDouble()
    val gammas = (a["gamma"] ?: "1.233").split(',').map { it.toDouble() }
    val modeName = a["mode"] ?: "free"
    val rest = a["rest"] == "1"
    val widths = (a["widths"] ?: "1,2,3").split(',').map { it.toDouble() }
    val minExtMm = (a["minext"] ?: "3").toDouble()
    val sliverArg = a["sliver"]?.toDouble()   // sliver=0: the decision before the sliver guard; sliver=W: another least width (key pitches); none: the mode's own
    fun paramsOf(g: Double): TapFieldParams = when (modeName) {
        "balanced" -> TapFieldParams.balanced(g)
        "protected" -> TapFieldParams.protected(g)
        else -> TapFieldParams.free(g, restLimits = rest)
    }.let { if (sliverArg != null) it.withSliverMin(sliverArg) else it }
    println("export: ${geo.keys.size} keys, width ${geo.widthPx} px, pitch ${"%.1f".format(geo.pitch)}; shared widths ${"%.3f".format(sg[0])}, ${"%.3f".format(sg[1])}; mode $modeName gammas $gammas slip $slip rest $rest step $step; $ppmm px/mm")
    // contexts: (label, prior)
    class Job(val name: String, val prior: KeyPrior?, val gamma: Double)
    val priors = ArrayList<Pair<String, KeyPrior?>>()
    val aims = ArrayList<Int>()   // the letter aimed at in each context (-1: none)
    if (a["nocontext"] == "1") { priors += "nocontext" to null; aims += -1 }
    val rnd = java.util.Random((a["seed"] ?: "1").toLong())
    val sents = File(a["text"] ?: error("text=FILE")).readLines().map { it.trim().split(Regex(" +")) }.filter { ws -> ws.size >= 2 && ws.all { w -> w.isNotEmpty() && w.all { it in 'a'..'z' } } }.shuffled(rnd).take((a["sentences"] ?: "100").toInt())
    val t0 = System.currentTimeMillis()
    var wordStart: KeyPrior? = null
    for (ws in sents) for (j in ws.indices) {
        val ctx = ws.subList(maxOf(0, j - 2), j).joinToString(",")
        for (k in 0..ws[j].length) {
            val pr = priorFor(a + mapOf("ctx" to ctx, "typed" to ws[j].substring(0, k)), geo)
            if (wordStart == null) wordStart = pr
            priors += "[$ctx] ${ws[j].substring(0, k)}|" to pr
            aims += if (k < ws[j].length) ws[j][k].code else -1
        }
    }
    val nReal = priors.size
    if (a["peaked"] == "1") {
        val base = priorFor(a + mapOf("ctx" to "", "typed" to ""), geo)
        for (c in 'a'..'z') for (q in listOf(0.5, 0.8, 0.95, 0.99)) {
            val arr = DoubleArray(KeyPrior.CODES.size) { i -> (1 - q) * base.prob(KeyPrior.CODES[i]) + (if (KeyPrior.CODES[i] == c.code) q else 0.0) }
            priors += "peaked $c $q" to KeyPrior(arr, base.unknownShare * (1 - q), 1); aims += -1
        }
    }
    println("priors ${priors.size} (${nReal} from ${sents.size} public sentences) in ${(System.currentTimeMillis() - t0) / 1000} s")
    val jobs = if (a["maps"] == "0") emptyList() else priors.flatMap { (n, p) -> if (p == null) listOf(Job(n, null, gammas[0])) else gammas.map { Job(n, p, it) } }.filter { a["onlyctx"] == null || it.name.startsWith(a["onlyctx"]!!) }   // maps=0: only the replay; onlyctx=PREFIX: only the contexts whose name starts so
    val minExt = Math.round(minExtMm * ppmm / step).toInt()
    val minWidthCells = Math.round(1.0 * ppmm / step).toInt()   // a region must hold a 1 mm square somewhere
    class Res(val job: Job, val pieces: List<List<Thin.Piece>>, val problems: List<String>, val w: Int, val h: Int, val topY: Double, val radii: Map<Int, Double>)
    val topY = geo.keys.minOf { it.cy - it.h / 2 }
    fun field(j: Job) = TapField(geo, TapField.candidates(geo), off, sg[0], j.prior, if (j.prior == null) TapFieldParams.protected() else paramsOf(j.gamma), sigmaYP = sg[1], slip = slip)
    val t1 = System.currentTimeMillis()
    val res = jobs.parallelStream().map { j ->
        val rm = regionMap(geo, field(j), step.toDouble())
        // only=letters: pieces of a letter's region (and inside the printed cell of a letter) count: the number row, the space bar and the marks have their own rules
        fun letterOnly(p: Thin.Piece) = a["only"] != "letters" || (p.label in 'a'.code..'z'.code && geo.printedKey(p.cx * step, topY + p.cy * step).code in 'a'.code..'z'.code)
        val ps = widths.map { wm -> Thin.pieces(rm.owner, rm.w, rm.h, wm * ppmm / step / 2, minExt, Int.MIN_VALUE).filter { letterOnly(it) } }
        val chk = RegionCheck.check(rm.owner, rm.w, rm.h, minWidthCells, tipPx = 3, ignore = Int.MIN_VALUE)
        Res(j, ps, chk.problems.filter { a["only"] != "letters" || it.substringAfter("label ").substringBefore(':').toInt() in 'a'.code..'z'.code }, rm.w, rm.h, topY, Thin.inradii(rm.owner, rm.w, rm.h, Int.MIN_VALUE).filter { it.key in 'a'.code..'z'.code })
    }.collect(java.util.stream.Collectors.toList())
    println("maps ${res.size} in ${(System.currentTimeMillis() - t1) / 1000} s")
    fun pct(n: Int) = "%.2f%%".format(100.0 * n / res.size)
    for ((wi, wm) in widths.withIndex()) {
        val with = res.filter { it.pieces[wi].isNotEmpty() }
        println("width <= $wm mm, length >= $minExtMm mm: maps with a thin piece ${with.size} (${pct(with.size)}); pieces ${res.sumOf { it.pieces[wi].size }}")
        val byLabel = res.flatMap { r -> r.pieces[wi].map { lab(it.label) } }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(14)
        println("   by label: " + byLabel.joinToString(" ") { "${it.key}:${it.value}" })
        val byG = res.filter { it.pieces[wi].isNotEmpty() }.groupingBy { it.job.gamma }.eachCount()
        val totG = res.groupingBy { it.job.gamma }.eachCount()
        println("   by gamma: " + totG.keys.sorted().joinToString(" ") { "$it: ${byG[it] ?: 0}/${totG[it]}" })
        // by position of the sliver: the printed key under its center
        val byPos = res.flatMap { r -> r.pieces[wi].map { p -> val k = geo.printedKey(p.cx * step, topY + p.cy * step); "${lab(p.label)}@${lab(k.code)}" } }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(12)
        println("   label@printed-cell: " + byPos.joinToString(" ") { "${it.key}:${it.value}" })
    }
    a["box"]?.let { bx ->
        val b = bx.split(',').map { it.toDouble() }
        for ((wi, wm) in widths.withIndex()) {
            val inBox = res.filter { r -> r.pieces[wi].any { p -> p.cx * step in b[0]..b[2] && topY + p.cy * step in b[1]..b[3] } }
            println("box ${bx}: width <= $wm mm: maps with a piece centered there ${inBox.size} (${pct(inBox.size)}); labels " + inBox.flatMap { r -> r.pieces[wi].filter { p -> p.cx * step in b[0]..b[2] && topY + p.cy * step in b[1]..b[3] }.map { lab(it.label) } }.groupingBy { it }.eachCount().entries.joinToString(" ") { "${it.key}:${it.value}" })
        }
    }
    for (wm in widths) {
        // a letter whose whole region is narrower than wm mm (no disk of that diameter fits in it): the key is a sliver
        fun slim(r: Res) = r.radii.filter { 2 * it.value * step / ppmm < wm }.keys
        val with = res.filter { slim(it).isNotEmpty() }
        println("KEYS whose whole region is narrower than $wm mm: maps ${with.size} (${pct(with.size)}); by letter: " + with.flatMap { slim(it) }.map { lab(it) }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(12).joinToString(" ") { "${it.key}:${it.value}" })
    }
    val keyFiles = ArrayList<File>(); val keyCaps = ArrayList<String>()
    (a["keylist"] ?: "0").toInt().let { kl ->
        var shown = 0
        for (r in res) {
            if (shown >= kl) break
            val slimK = r.radii.filter { 2 * it.value * step / ppmm < 1.0 }
            if (slimK.isEmpty()) continue
            val f = field(r.job)
            println("KEYLIST ${r.job.name} gamma ${r.job.gamma} sliver guard ${f.slivers}: " + slimK.entries.joinToString(" ") { "${lab(it.key)} ${"%.2f".format(2 * it.value * step / ppmm)}mm term ${"%.1f".format(f.term(it.key))} lnP ${"%.1f".format(f.lnPrior(it.key))}" })
            a["pngkeys"]?.let { dir ->
                File(dir).mkdirs()
                val k = slimK.keys.first(); val gk = geo.byCode[k]!!
                val file = File(dir, "key-$shown.png"); cropPng(geo, f, gk.cx.toInt() - 130, gk.cy.toInt() - 130, 260, 260, file)
                keyFiles += file; keyCaps += "$shown ${r.job.name.take(28)} ${lab(k)} ${"%.1f".format(2 * slimK[k]!! * step / ppmm)}mm term${"%.1f".format(f.term(k))}"
            }
            shown++
        }
    }
    if (keyFiles.isNotEmpty()) { montage(keyFiles, keyCaps, 3, File(a["pngkeys"]!!, "montage.png")); println("KEYMONTAGE " + keyCaps.joinToString(" | ")) }
    val withProb = res.filter { it.problems.isNotEmpty() }
    println("disconnected or thin regions (RegionCheck, 1 mm square): maps ${withProb.size} (${pct(withProb.size)})")
    val second = withProb.flatMap { it.problems }.filter { "second piece" in it }
    fun sizeOf(s: String) = s.substringAfter("piece of ").substringBefore(" px").toInt()
    println("   second pieces: ${second.size}; of 1-10 cells ${second.count { sizeOf(it) <= 10 }}, 11-50 ${second.count { sizeOf(it) in 11..50 }}, 51-200 ${second.count { sizeOf(it) in 51..200 }}, over 200 ${second.count { sizeOf(it) > 200 }}; largest ${second.maxOfOrNull { sizeOf(it) } ?: 0} cells (cell = $step px); no-square regions ${withProb.sumOf { r -> r.problems.count { "no " in it } }}")
    println("   second pieces over 10 cells by label: " + second.filter { sizeOf(it) > 10 }.groupingBy { lab(it.substringAfter("label ").substringBefore(':').toInt()) }.eachCount().entries.sortedByDescending { it.value }.take(14).joinToString(" ") { "${it.key}:${it.value}" })
    val per = (a["replay"] ?: "0").toInt()
    if (per > 0) {
        // taps drawn from the fitted model aimed at each letter of the public text, decided with the guard off (sliver 0) and on: wrong letters and decisions changed, per 1,000 taps
        val rr = java.util.Random(7)
        val before = { g: Double -> paramsOf(g).withSliverMin(0.0) }
        var taps = 0L; var wrongOld = 0L; var wrongNew = 0L; var changed = 0L; var changedToAim = 0L; var changedFromAim = 0L; var maps = 0L; var deadMaps = 0L; var deadKeys = 0L; var lens = 0L
        for ((ii, pp) in priors.withIndex()) {
            val aim = aims[ii]; val pr = pp.second
            if (aim < 0 || pr == null) continue
            for (g in gammas) {
                val fo = TapField(geo, TapField.candidates(geo), off, sg[0], pr, before(g), sigmaYP = sg[1], slip = slip)
                val fn = TapField(geo, TapField.candidates(geo), off, sg[0], pr, paramsOf(g), sigmaYP = sg[1], slip = slip)
                maps++; if (fn.slivers > 0) { deadMaps++; deadKeys += fn.slivers }
                repeat(per) {
                    val pt = tm.sample(aim, rr); val pk = geo.printedKey(pt[0], pt[1]).code
                    val dO = fo.decide(pt[0], pt[1], pk); val dN = fn.decide(pt[0], pt[1], pk)
                    taps++; if (dO != aim) wrongOld++; if (dN != aim) wrongNew++
                    if (dO != dN) { changed++; if (dN == aim) changedToAim++; if (dO == aim) changedFromAim++ }
                }
            }
        }
        fun pm(n: Long) = "%.3f".format(1000.0 * n / maxOf(1L, taps))
        println("REPLAY mode $modeName, taps drawn from the fitted model at the letters of the public text: contexts $maps, taps $taps; wrong per 1000 without the guard ${pm(wrongOld)}, with ${pm(wrongNew)}; decisions changed per 1000 ${pm(changed)} (to the aimed letter ${pm(changedToAim)}, from it ${pm(changedFromAim)}); contexts where a letter got no region $deadMaps (${"%.2f".format(100.0 * deadMaps / maxOf(1L, maps))}%), letters ${deadKeys}")
    }
    val nl = (a["list"] ?: "0").toInt()
    if (nl > 0) {
        var shown = 0
        for (r in res.sortedBy { r -> -(r.pieces[0].size * 100 + r.pieces[1].size) }) {
            if (shown >= nl) break
            for ((wi, wm) in widths.withIndex()) for (p in r.pieces[wi]) if (shown < nl && wi == 0) {
                val x = p.cx * step; val y = topY + p.cy * step
                println("PIECE w<=$wm ${r.job.name} gamma ${r.job.gamma} label ${lab(p.label)} printed ${lab(geo.printedKey(x, y).code)} at (${x.toInt()}, ${y.toInt()}) px, length ${"%.1f".format(p.ext * step / ppmm)} mm, width ${"%.2f".format(2 * p.halfW * step / ppmm)} mm")
                shown++
            }
        }
    }
    a["png"]?.let { dir ->
        File(dir).mkdirs()
        val max = (a["pngmax"] ?: "4").toInt()
        var n = 0
        val pb = a["pngbox"]?.split(',')?.map { it.toDouble() }
        val pw = (a["pngwidth"] ?: "1").toInt().coerceIn(1, widths.size) - 1
        fun inPb(p: Thin.Piece) = pb == null || (p.cx * step in pb[0]..pb[2] && topY + p.cy * step in pb[1]..pb[3])
        val seenKinds = HashSet<String>(); val files = ArrayList<File>(); val caps = ArrayList<String>()
        for (r in res.filter { r -> (a["pngreal"] != "1" || !r.job.name.startsWith("peaked")) && r.pieces[pw].any { p -> inPb(p) } }.sortedBy { -it.pieces[pw].filter { p -> inPb(p) }.maxOf { p -> p.ext } }) {
            if (n >= max) break
            val p = r.pieces[pw].filter { inPb(it) }.maxByOrNull { it.ext }!!
            val cx = (p.cx * step).toInt(); val cy = (topY + p.cy * step).toInt()
            val kind = "${lab(p.label)}@${lab(geo.printedKey(cx.toDouble(), cy.toDouble()).code)}"
            if (a["pngdistinct"] == "1" && !seenKinds.add(kind)) continue
            val f = File(dir, "sliver-${n}.png")
            cropPng(geo, field(r.job), cx - 130, cy - 130, 260, 260, f)
            println("PNG sliver-$n.png ${r.job.name} gamma ${r.job.gamma} label ${lab(p.label)} at ($cx, $cy)")
            files += f; caps += "$n ${r.job.name.take(26)} $kind (${cx},${cy}) w${"%.2f".format(2 * p.halfW * step / ppmm)}mm"
            n++
        }
        if (files.isNotEmpty()) montage(files, caps, (a["cols"] ?: "3").toInt(), File(dir, "montage.png"))
    }
    if (a["trace"] == "1") {
        val every = (a["traceevery"] ?: "10").toInt()
        val sel = res.filterIndexed { i, r -> i % every == 0 || r.pieces[0].isNotEmpty() && i % 2 == 0 }
        val tc = sel.parallelStream().map { r -> r to traceCheck(geo, field(r.job), maxY = (a["tracey"] ?: "560").toDouble()) }.collect(java.util.stream.Collectors.toList())
        println("TRACE the app's tracer vs the exact map at scale 1 (tolerance 3 px, runs of 8 px) on ${tc.size} maps: incomplete ${tc.count { !it.second.complete }}; maps with a phantom run ${tc.count { it.second.phantomRuns > 0 }}; with a missed run ${tc.count { it.second.missedRuns > 0 }}; lines per map mean ${"%.1f".format(tc.map { it.second.lines }.average())}")
        for ((r, c) in tc.filter { it.second.phantomRuns + it.second.missedRuns > 0 }.take((a["tracelist"] ?: "10").toInt())) println("TRACE ${r.job.name} gamma ${r.job.gamma}: ${c.where}")
    }
    a["pngsecond"]?.let { dir ->
        // crops at second pieces (islands) of at least 11 cells, one per label@printed kind
        File(dir).mkdirs()
        val seenKinds = HashSet<String>(); val files = ArrayList<File>(); val caps = ArrayList<String>()
        for (r in res) for (pr in r.problems) {
            if ("second piece" !in pr || files.size >= (a["pngmax"] ?: "9").toInt()) continue
            val size = pr.substringAfter("piece of ").substringBefore(" px").toInt(); if (size <= 10) continue
            val xy = pr.substringAfter(" at ").split(','); val px = xy[0].toInt() * step; val py = (topY + xy[1].toInt() * step).toInt()
            val label = pr.substringAfter("label ").substringBefore(':').toInt()
            val kind = "${lab(label)}@${lab(geo.printedKey(px.toDouble(), py.toDouble()).code)}"
            if (!seenKinds.add(kind)) continue
            val f = File(dir, "second-${files.size}.png"); cropPng(geo, field(r.job), px - 130, py - 130, 260, 260, f)
            files += f; caps += "${files.size - 1} ${r.job.name.take(26)} $kind ($px,$py) ${size}c"
        }
        if (files.isNotEmpty()) montage(files, caps, 3, File(dir, "montage.png"))
        println("SECOND montage of ${files.size} kinds: " + caps.joinToString(" | "))
    }
    a["cropat"]?.let { ca ->
        val (cx, cy) = ca.split(',').map { it.toInt() }
        val dir = File(a["png"] ?: "."); dir.mkdirs()
        val pre = a["cropctx"]
        for ((i, r) in res.filter { rr -> pre == null || rr.job.name.startsWith(pre) }.take((a["cropn"] ?: "4").toInt()).withIndex()) {
            cropPng(geo, field(r.job), cx - 130, cy - 130, 260, 260, File(dir, "crop-$i.png"))
            println("CROP crop-$i.png ${r.job.name} gamma ${r.job.gamma}")
        }
    }
    System.out.flush(); Runtime.getRuntime().halt(0)
}

/** a crop of the decision map at device scale 1 (one decision per pixel): borders in gray on black, each region's letter at its center of mass within the crop */
fun cropPng(geo: KeyboardGeometry, f: TapField, x0: Int, y0: Int, w: Int, h: Int, out: File) {
    val owner = IntArray(w * h) { Int.MIN_VALUE }
    for (j in 0 until h) for (i in 0 until w) {
        val x = x0 + i + 0.5; val y = y0 + j + 0.5
        val k = geo.keyAt(x, y) ?: continue
        owner[j * w + i] = if (f.isCandidate(k.code)) f.decide(x, y, k.code) else k.code
    }
    val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    for (j in 0 until h) for (i in 0 until w) {
        val o = owner[j * w + i]
        val edge = (i + 1 < w && owner[j * w + i + 1] != o) || (j + 1 < h && owner[(j + 1) * w + i] != o)
        img.setRGB(i, j, if (edge) 0x909090 else 0x000000)
    }
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.font = Font(Font.SANS_SERIF, Font.PLAIN, 30)
    g.color = Color.WHITE
    val acc = HashMap<Int, DoubleArray>()
    for (j in 0 until h) for (i in 0 until w) { val o = owner[j * w + i]; if (o == Int.MIN_VALUE) continue; val s = acc.getOrPut(o) { DoubleArray(3) }; s[0] += i.toDouble(); s[1] += j.toDouble(); s[2] += 1.0 }
    for ((c, s) in acc) { if (c < 33 || s[2] < 400) continue; val t = c.toChar().toString(); g.drawString(t, (s[0] / s[2]).toInt() - g.fontMetrics.stringWidth(t) / 2, (s[1] / s[2]).toInt() + g.fontMetrics.ascent / 3) }
    g.dispose()
    ImageIO.write(img, "png", out)
}

/** the traced picture against the exact map of the same function (scale 1): line points far from every border of the map (phantom), borders of the map far from every line (missed), runs of at least [minRun] px */
class TraceCheck(val lines: Int, val phantomRuns: Int, val phantomPx: Int, val missedRuns: Int, val missedPx: Int, val complete: Boolean, val where: String)

fun traceCheck(geo: KeyboardGeometry, f: TapField, tol: Double = 3.0, minRun: Int = 8, maxY: Double = 1e9): TraceCheck {
    val topY = geo.keys.minOf { it.cy - it.h / 2 }; val botY = geo.keys.maxOf { it.cy + it.h / 2 }
    val w = geo.widthPx.toInt(); val h = (botY - topY).toInt()
    val g = IntArray(w * h)
    for (j in 0 until h) for (i in 0 until w) {
        val x = i + 0.5; val y = topY + j + 0.5
        val k = geo.keyAt(x, y)
        g[j * w + i] = if (k == null) 0 else if (f.isCandidate(k.code)) f.decide(x, y, k.code) else k.code
    }
    val sx = IntArray(geo.keys.size) { geo.keys[it].cx.toInt().coerceIn(0, w - 1) }; val sy = IntArray(geo.keys.size) { (geo.keys[it].cy - topY).toInt().coerceIn(0, h - 1) }
    val b = RegionBorders.trace(w, h, sx, sy, { a, c -> a != 0 && c != 0 }, 48) { x, y -> g[y * w + x] }
    val exact = BooleanArray(w * h); val traced = BooleanArray(w * h)
    for (j in 0 until h) for (i in 0 until w) {
        val l = g[j * w + i]; if (l == 0) continue
        val r = if (i + 1 < w) g[j * w + i + 1] else l; val d = if (j + 1 < h) g[(j + 1) * w + i] else l
        if ((r != l && r != 0) || (d != l && d != 0)) exact[j * w + i] = true
    }
    for (l in b.lines) for (s in 0 until l.size - 1) {
        val x0 = l.xs[s].toDouble(); val y0 = l.ys[s].toDouble(); val x1 = l.xs[s + 1].toDouble(); val y1 = l.ys[s + 1].toDouble()
        val n = maxOf(1, (Math.hypot(x1 - x0, y1 - y0) * 2).toInt())
        for (t in 0..n) { val x = (x0 + (x1 - x0) * t / n).toInt(); val y = (y0 + (y1 - y0) * t / n).toInt(); if (x in 0 until w && y in 0 until h) traced[y * w + x] = true }
        if (l.size == 1) { val x = x0.toInt(); val y = y0.toInt(); if (x in 0 until w && y in 0 until h) traced[y * w + x] = true }
    }
    val dE = Thin.edt2(exact, w, h); val dT = Thin.edt2(traced, w, h)
    val phantom = BooleanArray(w * h) { traced[it] && dE[it] > tol * tol && topY + it / w < maxY }
    val missed = BooleanArray(w * h) { exact[it] && dT[it] > tol * tol && topY + it / w < maxY }
    fun runs(m: BooleanArray): List<IntArray> {
        val seen = BooleanArray(w * h); val out = ArrayList<IntArray>(); val st = IntArray(w * h)
        for (p0 in 0 until w * h) {
            if (!m[p0] || seen[p0]) continue
            var sp = 0; st[sp++] = p0; seen[p0] = true; var n = 0; var sxx = 0L; var syy = 0L
            while (sp > 0) {
                val p = st[--sp]; n++; sxx += p % w; syy += p / w
                val x = p % w; val y = p / w
                for (dy in -1..1) for (dx in -1..1) { val xx = x + dx; val yy = y + dy; if (xx in 0 until w && yy in 0 until h) { val q = yy * w + xx; if (m[q] && !seen[q]) { seen[q] = true; st[sp++] = q } } }
            }
            if (n >= minRun) out += intArrayOf(n, (sxx / n).toInt(), (syy / n + topY).toInt())
        }
        return out
    }
    val pr = runs(phantom); val mr = runs(missed)
    val where = (pr.map { "phantom ${it[0]}px at ${it[1]},${it[2]}" } + mr.map { "missed ${it[0]}px at ${it[1]},${it[2]}" }).take(4).joinToString("; ")
    return TraceCheck(b.lines.size, pr.size, pr.sumOf { it[0] }, mr.size, mr.sumOf { it[0] }, b.complete, where)
}

/** the crops of [files] side by side (columns of [cols]) with a caption each, one image */
fun montage(files: List<File>, captions: List<String>, cols: Int, out: File) {
    val imgs = files.map { ImageIO.read(it) }
    val tw = imgs.maxOf { it.width }; val th = imgs.maxOf { it.height } + 16
    val rows = (imgs.size + cols - 1) / cols
    val m = BufferedImage(tw * cols, th * rows, BufferedImage.TYPE_INT_RGB)
    val g = m.createGraphics(); g.font = Font(Font.SANS_SERIF, Font.PLAIN, 11)
    for ((i, im) in imgs.withIndex()) {
        val x = (i % cols) * tw; val y = (i / cols) * th
        g.drawImage(im, x, y + 16, null)
        g.color = Color(255, 220, 120); g.drawString(captions.getOrElse(i) { "" }, x + 3, y + 12)
        g.color = Color(70, 70, 70); g.drawRect(x, y + 16, im.width - 1, im.height - 1)
    }
    g.dispose(); ImageIO.write(m, "png", out)
}
