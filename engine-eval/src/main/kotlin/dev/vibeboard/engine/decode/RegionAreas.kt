// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * `regions`: what each key owns under the tap decision ([TapField.decide]) at one context, for the key-target modes and variants of them: per key the
 * share of its printed cell it keeps ("own") and the area it owns anywhere ("area"), both relative to its printed cell, on [KeyboardGeometry.standard]
 * (number row on) and, with `numrow=0`, the same layout without the number row. With `png=DIR` a picture per configuration (one color per key,
 * borders white, the label at the region's center of mass, as "Show key shapes" with "Move key labels" draws it).
 *
 * Arguments: data=DIR (lexicon.tsv), asset=PATH (the n-gram asset), sigma=S[,SY] (the shared touch widths, letter pitches; 0.30 is what a touch model
 * without taps gives), ctx=w1,w2 (the previous words; none: the start of a field), typed=PREFIX (taps at the printed centers), step=PX, slip=S,
 * configs=a,b,... (names below; default all).
 */
fun regionAreas(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val numRow = a["numrow"] != "0"
    val geo = if (numRow) KeyboardGeometry.standard() else withoutNumberRow(KeyboardGeometry.standard())
    val sg = (a["sigma"] ?: "0.30").split(',').map { it.toDouble() }
    val sx = sg[0]; val sy = sg.getOrElse(1) { sx }
    val step = (a["step"] ?: "2").toDouble()
    val slip = (a["slip"] ?: "0.01").toDouble()
    val prior = priorFor(a, geo)
    val top = prior.let { p -> KeyPrior.CODES.sortedByDescending { p.prob(it) }.take(8).joinToString(" ") { c -> "${label(c)}=${f3(p.prob(c))}" } }
    println("prior: unknown share ${f3(prior.unknownShare)}; top $top; each digit ${String.format(java.util.Locale.ROOT, "%.2e", prior.prob('5'.code))}")
    val wanted = a["configs"]?.split(',')
    for ((name, params) in regionConfigs()) {
        if (wanted != null && name !in wanted) continue
        val f = TapField(geo, TapField.candidates(geo), { null }, sx, if (params == null) null else prior, params ?: TapFieldParams.protected(), sigmaYP = sy, slip = slip)
        val r = regionMap(geo, f, step)
        println(r.summary(name, geo))
        a["png"]?.let { dir -> File(dir).mkdirs(); r.png(geo, File(dir, "$name.png")) }
    }
}

/** the configurations compared: the two releases' Balanced, then one thing changed at a time from 0.3.1-rc2's */
fun regionConfigs(): List<Pair<String, TapFieldParams?>> = listOf(
    "nocontext" to null,
    "rc030-bal" to TapFieldParams.balanced(0.5, false).withTail(true),
    "rc031-bal" to TapFieldParams.balanced(1.0, false).withTail(true),
    "tailoff" to TapFieldParams.balanced(0.5, false),
    "w05" to TapFieldParams.balanced(0.5, false).withTail(true),
    "prot" to TapFieldParams.protected(0.75, false).withTail(true),
    "cap5" to TapFieldParams.balanced(1.0, false).withTail(true).withCap(5.0),
    "free" to TapFieldParams.free(1.0, false, false).withTail(true),
    "free-g05-notail" to TapFieldParams.free(0.5, false, false),
    "fix-bal" to TapFieldParams.balanced(1.0, true).withTail(true).withDigitLead(0.0),
    "fix-bal-L1" to TapFieldParams.balanced(1.0, true).withTail(true).withDigitLead(1.0),
    "fix-bal-L2" to TapFieldParams.balanced(1.0, true).withTail(true).withDigitLead(2.0),
    "fix-bal-L3" to TapFieldParams.balanced(1.0, true).withTail(true).withDigitLead(3.0),
    "fix-bal-L4" to TapFieldParams.balanced(1.0, true).withTail(true).withDigitLead(4.0),
    "fix-prot-L2" to TapFieldParams.protected(0.75, true).withTail(true).withDigitLead(2.0),
    "fix-free-L2" to TapFieldParams.free(1.0, true).withTail(true).withDigitLead(2.0),
    "fix-free-g05-notail-L2" to TapFieldParams.free(0.5, true).withDigitLead(2.0),
    "fix-prot" to TapFieldParams.protected(0.75, true).withTail(true).withDigitLead(0.0),
    "fix-free" to TapFieldParams.free(1.0, true).withTail(true).withDigitLead(0.0),
    "fix-free-g05-notail" to TapFieldParams.free(0.5, true).withDigitLead(0.0),
)

fun withoutNumberRow(g: KeyboardGeometry): KeyboardGeometry {
    val dy = g.keys.filter { it.isDigit }.maxOf { it.h }
    return KeyboardGeometry(g.widthPx, g.pitch, g.keys.filter { !it.isDigit }.map { Key(it.code, it.cx, it.cy - dy, it.w, it.h) })
}

private val lmCache = HashMap<String, Pair<Decoder, SubtreeMass>>()

/** the key prior of the context in [a] (ctx=, typed=) from the lexicon and the n-gram asset, as the keyboard computes it */
fun priorFor(a: Map<String, String>, geo: KeyboardGeometry): KeyPrior {
    val key = a["data"] + "|" + a["asset"]
    val (dec, mass) = lmCache.getOrPut(key) {
        val lex = Lexicon.load((a["data"] ?: error("data=DIR")) + "/lexicon.tsv", Int.MAX_VALUE, 0.02)
        val chars = CharModel(lex.words, 1.0, 3)
        val lm: LanguageModel = a["asset"]?.let { AssetLm(NgramAsset.read(File(it).readBytes()), lex, chars) } ?: UnigramLm(lex, chars)
        val tm = TouchModel.fit(geo, emptyMap(), FitOptions(tailWeight = TapFieldParams.TOUCH_TAIL_WEIGHT, tailScale = TapFieldParams.TOUCH_TAIL_SCALE))
        Decoder(lex, tm, lm, LiveParams.decoderParams(ngram = a["asset"] != null)) to SubtreeMass.of(lm, lex, chars)
    }
    val ctx = a["ctx"]?.split(',')?.filter { it.isNotEmpty() } ?: emptyList()
    val typed = a["typed"] ?: ""
    val xs = DoubleArray(typed.length) { geo.byCode[typed[it].code]!!.cx }
    val ys = DoubleArray(typed.length) { geo.byCode[typed[it].code]!!.cy }
    return dec.keyPrior(xs, ys, ctx, mass, KeyPriorParams(unknownFloor = 0.05))
}

private fun label(c: Int) = if (c == 32) "_" else c.toChar().toString()
private fun f3(v: Double) = String.format(java.util.Locale.ROOT, "%.3f", v)
private fun f2(v: Double) = String.format(java.util.Locale.ROOT, "%.2f", v)

class RegionMap(val w: Int, val h: Int, val step: Double, val owner: IntArray, val cellPix: Map<Int, Int>, val ownPix: Map<Int, Int>, val areaPix: Map<Int, Int>) {
    fun own(c: Int) = (ownPix[c] ?: 0).toDouble() / (cellPix[c] ?: 1)
    fun area(c: Int) = (areaPix[c] ?: 0).toDouble() / (cellPix[c] ?: 1)

    fun summary(name: String, geo: KeyboardGeometry): String {
        val groups = listOf("digits" to "1234567890", "top" to "qwertyuiop", "home" to "asdfghjkl", "bottom" to "zxcvbnm", "row5" to ", .")
        val sb = StringBuilder("== $name\n")
        for ((g, ks) in groups) {
            val cs = ks.map { it.code }.filter { geo.byCode.containsKey(it) && cellPix.containsKey(it) }
            if (cs.isEmpty()) continue
            val own = cs.map { own(it) }; val ar = cs.map { area(it) }
            sb.append("  $g own min ${f2(own.min())} mean ${f2(own.average())} | area min ${f2(ar.min())} (${label(cs[ar.indexOf(ar.min())])}) mean ${f2(ar.average())} max ${f2(ar.max())} (${label(cs[ar.indexOf(ar.max())])})\n")
        }
        sb.append("  per key own/area: ")
        sb.append(groups.flatMap { it.second.toList() }.map { it.code }.filter { cellPix.containsKey(it) }.joinToString(" ") { "${label(it)}:${f2(own(it))}/${f2(area(it))}" })
        return sb.toString()
    }

    fun png(geo: KeyboardGeometry, out: File) {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (j in 0 until h) for (i in 0 until w) {
            val o = owner[j * w + i]
            val edge = (i + 1 < w && owner[j * w + i + 1] != o) || (j + 1 < h && owner[(j + 1) * w + i] != o)
            img.setRGB(i, j, if (o == Int.MIN_VALUE) 0x000000 else if (edge) 0xFFFFFF else colorOf(o))
        }
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = Font(Font.SANS_SERIF, Font.BOLD, (geo.pitch / step * 0.32).toInt())
        g.color = Color.WHITE
        val sx = HashMap<Int, DoubleArray>()
        for (j in 0 until h) for (i in 0 until w) { val o = owner[j * w + i]; if (o == Int.MIN_VALUE) continue; val s = sx.getOrPut(o) { DoubleArray(3) }; s[0] += i.toDouble(); s[1] += j.toDouble(); s[2] += 1.0 }
        for ((c, s) in sx) { if (c < 32 || s[2] < 1) continue; val t = if (c == 32) "space" else c.toChar().toString(); g.drawString(t, (s[0] / s[2]).toInt() - g.fontMetrics.stringWidth(t) / 2, (s[1] / s[2]).toInt() + g.fontMetrics.ascent / 3) }
        g.dispose()
        ImageIO.write(img, "png", out)
    }

    private fun colorOf(c: Int): Int {
        // dark, distinct shades (the picture is about borders, not colors)
        val hsh = (c * 0x9E3779B1.toInt()) ushr 8
        val r = 40 + (hsh and 0x3F); val gg = 40 + ((hsh ushr 6) and 0x3F); val b = 40 + ((hsh ushr 12) and 0x3F)
        return (r shl 16) or (gg shl 8) or b
    }
}

/** the decision at every grid point of the keyboard (a point in a gap: no owner; a point on a key that is not a candidate: that key) */
fun regionMap(geo: KeyboardGeometry, f: TapField, step: Double): RegionMap {
    val topY = geo.keys.minOf { it.cy - it.h / 2 }; val botY = geo.keys.maxOf { it.cy + it.h / 2 }
    val w = (geo.widthPx / step).toInt(); val h = ((botY - topY) / step).toInt()
    val owner = IntArray(w * h) { Int.MIN_VALUE }
    val cell = HashMap<Int, Int>(); val own = HashMap<Int, Int>(); val area = HashMap<Int, Int>()
    for (j in 0 until h) for (i in 0 until w) {
        val x = (i + 0.5) * step; val y = topY + (j + 0.5) * step
        val k = geo.keyAt(x, y) ?: continue
        val d = if (f.isCandidate(k.code)) f.decide(x, y, k.code) else k.code
        owner[j * w + i] = d
        cell.merge(k.code, 1, Int::plus); area.merge(d, 1, Int::plus)
        if (d == k.code) own.merge(k.code, 1, Int::plus)
    }
    return RegionMap(w, h, step, owner, cell, own, area)
}

/**
 * `regioncost`: what the decision does to taps, by configuration ([regionConfigs]). Taps are aimed at printed centers and land with the residuals of
 * public typists (rows=FILE: typist, row 0/1/2, dx, dy in letter pitches: How We Type, taps aimed at a letter row, from the per-letter median
 * centers; a typist's taps aimed at a digit are drawn from that typist's top-row residuals, since the public data has no digit taps). Contexts and
 * aims come from public text (text=FILE, one sentence per line): digits are aimed at word starts (the previous two words as context) and at the start of
 * an empty field; letters at their positions in words, with the prefix tapped at the printed centers. Outputs per configuration: taps aimed at a
 * digit decided as a letter (per 1,000), at q, z, x decided as another key, every letter decided wrongly, letters decided as a digit.
 * Arguments as [regionAreas] plus rows=, text=, letters=N (sampled letter positions), starts=N (word starts), seed=.
 */
fun regionCost(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val geo = KeyboardGeometry.standard()
    val p = geo.pitch
    val sg = (a["sigma"] ?: "0.30").split(',').map { it.toDouble() }
    val slip = (a["slip"] ?: "0.01").toDouble()
    val rnd = java.util.Random((a["seed"] ?: "1").toLong())
    // residuals per typist and row
    val res = HashMap<String, Array<ArrayList<DoubleArray>>>()
    File(a["rows"] ?: error("rows=FILE")).forEachLine { l ->
        val f = l.split('\t'); if (f.size < 4) return@forEachLine
        res.getOrPut(f[0]) { Array(3) { ArrayList() } }[f[1].toInt()].add(doubleArrayOf(f[2].toDouble(), f[3].toDouble()))
    }
    val typists = res.keys.sorted()
    val sents = File(a["text"] ?: error("text=FILE")).readLines().map { it.trim().split(Regex(" +")) }.filter { ws -> ws.size >= 2 && ws.all { w -> w.isNotEmpty() && w.all { it in 'a'..'z' } } }
    // positions: (context, prefix, aimed code)
    class Pos(val ctx: List<String>, val prefix: String, val aim: Int)
    val starts = ArrayList<Pos>(); val letters = ArrayList<Pos>(); val rare = ArrayList<Pos>()
    for (ws in sents) for (j in ws.indices) {
        val ctx = ws.subList(maxOf(0, j - 2), j)
        starts += Pos(ctx, "", -1)
        for (k in ws[j].indices) { val ps = Pos(ctx, ws[j].substring(0, k), ws[j][k].code); letters += ps; if (ws[j][k] in "qzx") rare += ps }
    }
    fun <T> sample(l: List<T>, n: Int): List<T> = if (l.size <= n) l else l.indices.shuffled(rnd).take(n).sorted().map { l[it] }
    val st = listOf(Pos(emptyList(), "", -1)) + sample(starts, (a["starts"] ?: "400").toInt())
    val le = sample(letters, (a["letters"] ?: "3000").toInt())
    val ra = sample(rare.filter { it.aim == 'q'.code }, 400) + sample(rare.filter { it.aim == 'z'.code }, 400) + sample(rare.filter { it.aim == 'x'.code }, 400)
    val priorCache = HashMap<String, KeyPrior>()
    fun prior(ps: Pos): KeyPrior = priorCache.getOrPut(ps.ctx.joinToString(",") + "|" + ps.prefix) { priorFor(a + mapOf("ctx" to ps.ctx.joinToString(","), "typed" to ps.prefix), geo) }
    val t0 = System.currentTimeMillis()
    (st + le + ra).forEach { prior(it) }
    println("priors ${priorCache.size} in ${(System.currentTimeMillis() - t0) / 1000} s; typists ${typists.size}; word starts ${st.size} (incl. the empty field), letters ${le.size}, rare ${ra.size}")
    val rowOf = HashMap<Int, Int>().also { m -> "qwertyuiop".forEach { m[it.code] = 0 }; "asdfghjkl".forEach { m[it.code] = 1 }; "zxcvbnm".forEach { m[it.code] = 2 } }
    val draws = (a["draws"] ?: "1").toInt()
    val topY = geo.keys.minOf { it.cy - it.h / 2 }
    val wanted = a["configs"]?.split(',')
    val cfgs = regionConfigs().filter { wanted == null || it.first in wanted }
    val out = cfgs.parallelStream().map { (name, params) ->
        val r = java.util.Random(99)   // the same taps for every configuration
        val c = LongArray(16)   // 0 digit taps, 1 as letter, 2 as other digit, 3 as other; 4 empty-field digit taps, 5 as letter; 6 letter taps, 7 wrong, 8 as digit, 9 top-row taps, 10 wrong; 11.. rare q z x: taps, wrong per letter (11,12 q; 13,14 z; 15 x wrong) ; outside counted apart
        val rare = LongArray(6)
        var outside = 0L
        fun fieldOf(pr: KeyPrior) = TapField(geo, TapField.candidates(geo), { null }, sg[0], if (params == null) null else pr, params ?: TapFieldParams.protected(), sigmaYP = sg.getOrElse(1) { sg[0] }, slip = slip)
        fun land(aim: Int, row: Int, typ: String): DoubleArray? {
            val k = geo.byCode[aim]!!; val rs = res[typ]!![row]; val d = rs[r.nextInt(rs.size)]
            val x = k.cx + d[0] * p; val y = k.cy + d[1] * p
            return if (y < topY || x < 0 || x >= geo.widthPx) null else doubleArrayOf(x, y)
        }
        for ((si, ps) in st.withIndex()) {
            val f = fieldOf(prior(ps))
            for (typ in typists) for (dch in "1234567890") repeat(draws) {
                val pt = land(dch.code, 0, typ) ?: run { outside++; return@repeat }
                val pk = geo.printedKey(pt[0], pt[1]).code
                val d = f.decide(pt[0], pt[1], pk)
                c[0]++; if (si == 0) c[4]++
                if (d in 'a'.code..'z'.code) { c[1]++; if (si == 0) c[5]++ } else if (d != dch.code && d in '0'.code..'9'.code) c[2]++ else if (d != dch.code) c[3]++
            }
        }
        for (ps in le) {
            val f = fieldOf(prior(ps))
            for (typ in typists) repeat(draws) {
                val pt = land(ps.aim, rowOf[ps.aim]!!, typ) ?: run { outside++; return@repeat }
                val d = f.decide(pt[0], pt[1], geo.printedKey(pt[0], pt[1]).code)
                c[6]++; if (d != ps.aim) c[7]++; if (d in '0'.code..'9'.code) c[8]++
                if (rowOf[ps.aim] == 0) { c[9]++; if (d != ps.aim) c[10]++ }
            }
        }
        for (ps in ra) {
            val f = fieldOf(prior(ps))
            val j = when (ps.aim) { 'q'.code -> 0; 'z'.code -> 2; else -> 4 }
            for (typ in typists) repeat(draws) {
                val pt = land(ps.aim, rowOf[ps.aim]!!, typ) ?: run { outside++; return@repeat }
                val d = f.decide(pt[0], pt[1], geo.printedKey(pt[0], pt[1]).code)
                rare[j]++; if (d != ps.aim) rare[j + 1]++
            }
        }
        fun pm(n: Long, d: Long) = String.format(java.util.Locale.ROOT, "%6.1f", if (d == 0L) Double.NaN else 1000.0 * n / d)
        String.format(java.util.Locale.ROOT, "%-20s digits->letter %s (empty field %s) digit->digit %s | letters wrong %s, as digit %s, top row wrong %s | q %s z %s x %s | n digit %d letter %d q/z/x %d/%d/%d outside %d",
            name, pm(c[1], c[0]), pm(c[5], c[4]), pm(c[2], c[0]), pm(c[7], c[6]), pm(c[8], c[6]), pm(c[10], c[9]), pm(rare[1], rare[0]), pm(rare[3], rare[2]), pm(rare[5], rare[4]), c[0], c[6], rare[0], rare[2], rare[4], outside)
    }.collect(java.util.stream.Collectors.toList())
    println("per 1,000 taps aimed (sigma ${sg.joinToString(",")})")
    out.forEach { println(it) }
}

/**
 * `regionlearned`: the same comparison for a long-learned state read from a data export (export=PATH; aggregates only: the per-key tap statistics give
 * the learned centers, the shared widths and the taps drawn): the area of each digit at an empty field and, for taps drawn from the fitted touch model at
 * public-text positions, how many decisions the number row by touch changes. mode=free|balanced|protected, gamma=G, tail=0|1. Prints no tap or text.
 */
fun regionLearned(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val ex = ExportReader.read(a["export"] ?: error("export=PATH"))
    val ref = ex.referenceProfile()
    val geo = ref.geometry()
    val sums = ex.modelSums(ref)
    val tail = a["tail"] == "1"
    val tm = TouchModel.fit(geo, sums, if (tail) FitOptions(tailWeight = TapFieldParams.TOUCH_TAIL_WEIGHT, tailScale = TapFieldParams.TOUCH_TAIL_SCALE) else FitOptions())
    val sg = TapField.sharedSigmas(tm); val off = TapField.offsetsOf(tm)
    val g = (a["gamma"] ?: error("gamma=G")).toDouble()
    val mode = TapMode.of(a["mode"] ?: "free") ?: TapMode.FREE
    // before: the rule of 0.3.1-rc2 (no number row by touch, no limits at rest); after: the mode as it ships now
    val before = if (mode == TapMode.FREE) TapFieldParams.free(g, false, false).withTail(tail) else TapFieldParams.of(mode, g, tail)!!.withDigitsByTouch(false)
    val after = TapFieldParams.of(mode, g, tail)!!
    val nDigits = sums.filterKeys { it in '0'.code..'9'.code }.values.sumOf { it.n }; val nLetters = sums.filterKeys { it in 'a'.code..'z'.code }.values.sumOf { it.n }
    println("export: ${geo.keys.size} keys, number row ${geo.keys.any { it.isDigit }}; taps in the statistics: letters ${nLetters.toLong()}, digits ${nDigits.toLong()}; shared widths ${f3(sg[0])}, ${f3(sg[1])}; mode $mode gamma $g tail $tail")
    fun field(pr: KeyPrior?, ps: TapFieldParams) = TapField(geo, TapField.candidates(geo), off, sg[0], pr, ps, sigmaYP = sg[1], slip = 0.0)
    val empty = priorFor(a, geo)
    for ((nm, ps) in listOf("before" to before, "after" to after)) println(regionMap(geo, field(empty, ps), 2.0).summary("empty field, $nm", geo).lines().filter { !it.contains("per key") }.joinToString("\n"))
    val rnd = java.util.Random(5)
    val sents = File(a["text"] ?: error("text=FILE")).readLines().map { it.trim().split(Regex(" +")) }.filter { ws -> ws.size >= 2 && ws.all { w -> w.isNotEmpty() && w.all { it in 'a'..'z' } } }.shuffled(rnd).take((a["sentences"] ?: "300").toInt())
    var dTaps = 0L; var dWrongB = 0L; var dWrongA = 0L; var lTaps = 0L; var lWrongB = 0L; var lWrongA = 0L; var lChanged = 0L; var lAsDigitA = 0L; var lAsDigitB = 0L
    for (ws in sents) for (j in ws.indices) {
        val ctx = ws.subList(maxOf(0, j - 2), j).joinToString(",")
        val p0 = priorFor(a + mapOf("ctx" to ctx, "typed" to ""), geo)
        val fb = field(p0, before); val fa = field(p0, after)
        for (dch in "1234567890") repeat(4) {
            val pt = tm.sample(dch.code, rnd); val pk = geo.printedKey(pt[0], pt[1]).code
            dTaps++; if (fb.decide(pt[0], pt[1], pk) != dch.code) dWrongB++; if (fa.decide(pt[0], pt[1], pk) != dch.code) dWrongA++
        }
        for (k in ws[j].indices) {
            val pr = priorFor(a + mapOf("ctx" to ctx, "typed" to ws[j].substring(0, k)), geo)
            val b = field(pr, before); val af = field(pr, after); val aim = ws[j][k].code
            repeat(4) {
                val pt = tm.sample(aim, rnd); val pk = geo.printedKey(pt[0], pt[1]).code
                val db = b.decide(pt[0], pt[1], pk); val da = af.decide(pt[0], pt[1], pk)
                lTaps++; if (db != aim) lWrongB++; if (da != aim) lWrongA++; if (da != db) lChanged++
                if (da in '0'.code..'9'.code) lAsDigitA++; if (db in '0'.code..'9'.code) lAsDigitB++
            }
        }
    }
    fun pm(n: Long, d: Long) = String.format(java.util.Locale.ROOT, "%.2f", 1000.0 * n / d)
    println("taps drawn from the fitted model at public-text positions: digits aimed $dTaps, wrong per 1000 before ${pm(dWrongB, dTaps)} after ${pm(dWrongA, dTaps)}; " +
        "letters $lTaps, wrong per 1000 before ${pm(lWrongB, lTaps)} after ${pm(lWrongA, lTaps)}, decisions changed ${pm(lChanged, lTaps)}, decided as a digit before ${pm(lAsDigitB, lTaps)} after ${pm(lAsDigitA, lTaps)}")
}

/** a configuration that may use other parameters at a word start (no tap of the word yet) and at a sentence start (also no previous word) */
class StageConfig(val name: String, val mid: TapFieldParams?, val word: TapFieldParams? = mid, val sent: TapFieldParams? = word)

fun stageConfigs(): List<StageConfig> {
    fun bal(g: Double, tail: Boolean, digits: Boolean, lead: Double = 2.0) = TapFieldParams.balanced(g, digits).withTail(tail).withDigitLead(lead)
    fun free(g: Double, tail: Boolean, digits: Boolean, lead: Double = 2.0) = TapFieldParams.free(g, digits, digits).withTail(tail).withDigitLead(lead)
    val l = mutableListOf(
        StageConfig("nocontext", null),
        StageConfig("rc030-bal", bal(0.5, true, false)),
        StageConfig("rc031-bal", bal(1.0, true, false)),
        StageConfig("bal-notail-g1", bal(1.0, false, false)),
        StageConfig("L2-bal", bal(1.0, true, true)),
        StageConfig("L2-bal-sent0", bal(1.0, true, true), bal(1.0, true, true), null),
        StageConfig("L2-bal-sent05", bal(1.0, true, true), bal(1.0, true, true), bal(0.5, true, true)),
        StageConfig("L2-bal-word05", bal(1.0, true, true), bal(0.5, true, true)),
        StageConfig("free-g1.2", free(1.2, false, false)),
        StageConfig("free-g1.2-tail", free(1.2, true, false)),
        StageConfig("L2-free-g1.2", free(1.2, false, true)),
        StageConfig("L2-free-g1.2-restbal", free(1.2, false, true), bal(1.2, false, true)),
        StageConfig("L2-free-g1.2-tail-restbal", free(1.2, true, true), bal(1.2, true, true)),
        StageConfig("L2-free-g1-tail-restbal", free(1.0, true, true), bal(1.0, true, true)),
        StageConfig("L2-free-g1-tail", free(1.0, true, true)),
        StageConfig("rc031-free-g1-tail", free(1.0, true, false)),
    )
    for (g in listOf(0.5, 1.0, 1.5, 2.0)) for (t in listOf(false, true)) { l += StageConfig("old-bal-g$g-t${if (t) 1 else 0}", bal(g, t, false)); l += StageConfig("L2-bal-g$g-t${if (t) 1 else 0}", bal(g, t, true)) }
    for (g in listOf(0.5, 1.0, 1.5, 2.0)) for (t in listOf(false, true)) { l += StageConfig("old-free-g$g-t${if (t) 1 else 0}", free(g, t, false)); l += StageConfig("L2-free-g$g-t${if (t) 1 else 0}-restbal", free(g, t, true), bal(g, t, true)) }
    return l
}

/** `regioncost2`: [regionCost] by stage: letters at sentence starts, at other word starts and inside words, and digits at word starts, per [stageConfigs] */
fun regionCost2(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val geo = KeyboardGeometry.standard(); val p = geo.pitch
    val sg = (a["sigma"] ?: "0.30").split(',').map { it.toDouble() }
    val rnd = java.util.Random((a["seed"] ?: "1").toLong())
    val res = HashMap<String, Array<ArrayList<DoubleArray>>>()
    File(a["rows"]!!).forEachLine { l -> val f = l.split('\t'); if (f.size >= 4) res.getOrPut(f[0]) { Array(3) { ArrayList() } }[f[1].toInt()].add(doubleArrayOf(f[2].toDouble(), f[3].toDouble())) }
    val typists = res.keys.sorted()
    val sents = File(a["text"]!!).readLines().map { it.trim().split(Regex(" +")) }.filter { ws -> ws.size >= 2 && ws.all { w -> w.isNotEmpty() && w.all { it in 'a'..'z' } } }
    class Pos(val ctx: List<String>, val prefix: String, val aim: Int)
    val sentL = ArrayList<Pos>(); val wordL = ArrayList<Pos>(); val midL = ArrayList<Pos>(); val starts = ArrayList<Pos>()
    for (ws in sents) for (j in ws.indices) {
        val ctx = ws.subList(maxOf(0, j - 2), j)
        starts += Pos(ctx, "", -1)
        for (k in ws[j].indices) { val ps = Pos(ctx, ws[j].substring(0, k), ws[j][k].code); if (k > 0) midL += ps else if (j == 0) sentL += ps else wordL += ps }
    }
    val tot = (sentL.size + wordL.size + midL.size).toDouble()
    val share = doubleArrayOf(sentL.size / tot, wordL.size / tot, midL.size / tot)
    fun <T> sample(l: List<T>, n: Int): List<T> = if (l.size <= n) l else l.indices.shuffled(rnd).take(n).sorted().map { l[it] }
    val groups = listOf(sample(sentL, 1500), sample(wordL, 3000), sample(midL, 4000))
    val st = listOf(Pos(emptyList(), "", -1)) + sample(starts, 300)
    val cache = HashMap<String, KeyPrior>()
    fun prior(ps: Pos) = cache.getOrPut(ps.ctx.joinToString(",") + "|" + ps.prefix) { priorFor(a + mapOf("ctx" to ps.ctx.joinToString(","), "typed" to ps.prefix), geo) }
    (groups.flatten() + st).forEach { prior(it) }
    val rowOf = HashMap<Int, Int>().also { m -> "qwertyuiop".forEach { m[it.code] = 0 }; "asdfghjkl".forEach { m[it.code] = 1 }; "zxcvbnm".forEach { m[it.code] = 2 } }
    val topY = geo.keys.minOf { it.cy - it.h / 2 }
    val wanted = a["configs"]?.split(',')
    println("letters: shares sentence start ${f3(share[0])} word start ${f3(share[1])} inside ${f3(share[2])}; sampled ${groups.map { it.size }}; typists ${typists.size}; sigma ${sg.joinToString(",")}")
    val out = stageConfigs().filter { wanted == null || it.name in wanted }.parallelStream().map { cfg ->
        val r = java.util.Random(99)
        fun fieldOf(ps: Pos, stage: Int): TapField { val pp = when (stage) { 0 -> cfg.sent; 1 -> cfg.word; else -> cfg.mid }
            return TapField(geo, TapField.candidates(geo), { null }, sg[0], if (pp == null) null else prior(ps), pp ?: TapFieldParams.protected(), sigmaYP = sg.getOrElse(1) { sg[0] }, slip = 0.01) }
        fun land(aim: Int, row: Int, typ: String): DoubleArray? { val k = geo.byCode[aim]!!; val rs = res[typ]!![row]; val d = rs[r.nextInt(rs.size)]
            val x = k.cx + d[0] * p; val y = k.cy + d[1] * p; return if (y < topY || x < 0 || x >= geo.widthPx) null else doubleArrayOf(x, y) }
        val n = LongArray(3); val w = LongArray(3); val asD = LongArray(3)
        for (s in 0..2) for (ps in groups[s]) { val f = fieldOf(ps, s)
            for (typ in typists) { val pt = land(ps.aim, rowOf[ps.aim]!!, typ) ?: continue; val d = f.decide(pt[0], pt[1], geo.printedKey(pt[0], pt[1]).code)
                n[s]++; if (d != ps.aim) w[s]++; if (d in '0'.code..'9'.code) asD[s]++ } }
        var dn = 0L; var dw = 0L; var en = 0L; var ew = 0L
        for ((si, ps) in st.withIndex()) { val f = fieldOf(ps, if (si == 0) 0 else 1)
            for (typ in typists) for (dch in "1234567890") { val pt = land(dch.code, 0, typ) ?: continue; val d = f.decide(pt[0], pt[1], geo.printedKey(pt[0], pt[1]).code)
                dn++; if (d in 'a'.code..'z'.code) dw++; if (si == 0) { en++; if (d in 'a'.code..'z'.code) ew++ } } }
        fun pm(x: Long, y: Long) = 1000.0 * x / y
        val all = (0..2).sumOf { share[it] * pm(w[it], n[it]) }
        String.format(java.util.Locale.ROOT, "%-26s letters wrong: all %5.1f | sentence start %5.1f word start %5.1f inside %5.1f | letters as digit %4.1f | digits as letter %5.1f (empty field %5.1f)",
            cfg.name, all, pm(w[0], n[0]), pm(w[1], n[1]), pm(w[2], n[2]), (0..2).sumOf { share[it] * pm(asD[it], n[it]) }, pm(dw, dn), pm(ew, en))
    }.collect(java.util.stream.Collectors.toList())
    out.forEach { println(it) }
}

/** `regionmin`: the smallest share of its printed cell any digit keeps, over the given configurations, widths and priors (sharp letters, random, public text) */
fun regionMin(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val geo = KeyboardGeometry.standard()
    val rnd = java.util.Random(3)
    val priors = ArrayList<Pair<String, KeyPrior>>()
    priors += "empty" to priorFor(a, geo)
    for (c in "qwertyuiopasdfghjklzxcvbnm") priors += "sharp-$c" to KeyPrior(DoubleArray(KeyPrior.CODES.size) { if (KeyPrior.CODES[it] == c.code) 0.9999 else 0.0 }, 0.0, 1)
    repeat(20) { priors += "random" to KeyPrior(DoubleArray(KeyPrior.CODES.size) { Math.pow(rnd.nextDouble(), 12.0) }, 0.0, 1) }
    for (cfg in stageConfigs().filter { a["configs"] == null || it.name in a["configs"]!!.split(',') }) {
        var worst = 2.0; var where = ""
        for (s in listOf(0.15, 0.22, 0.30, 0.35)) for ((pn, pr) in priors) for (stage in listOf(cfg.sent, cfg.word, cfg.mid)) {
            if (stage == null) continue
            val f = TapField(geo, TapField.candidates(geo), { null }, s, pr, stage, sigmaYP = s * 1.14, slip = 0.01)
            val m = regionMap(geo, f, 3.0)
            for (d in "1234567890") { val o = m.own(d.code); if (o < worst) { worst = o; where = "$d sigma $s prior $pn" } }
        }
        println(String.format(java.util.Locale.ROOT, "%-26s smallest digit share %.3f (%s)", cfg.name, worst, where))
    }
}
