// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.swipe

import java.io.File
import kotlin.math.hypot

/**
 * The keyboard's gesture-start rule (HeliBoard's GestureStrokeRecognitionPoints with GestureStrokeRecognitionParams.DEFAULT and the fast-typing
 * cooldown of 500 ms), replayed on recorded touch traces: does a touch that was meant as a tap start a swipe? Pixel arithmetic in ints as on
 * the device, key width = the geometry's pitch.
 */
class GestureStartRule(val keyWidth: Int, val cooldownMs: Int = 500) {
    private val fastMoveSpeed = (keyWidth * 1.5).toInt()          // px per second
    private val distFrom = (keyWidth * 6.0).toInt(); private val distTo = (keyWidth * 0.35).toInt()
    private val sampling = (keyWidth / 6.0).toInt()
    private val timeFrom = 300; private val timeTo = 20; private val decay = 450

    /** index of the move point at which the gesture would start, or -1; [sinceLastTap] = ms from the previous tap's up (large = none) */
    fun startIndex(xs: IntArray, ys: IntArray, ts: IntArray, sinceLastTap: Int, checkLast: Boolean = false): Int {
        val after = sinceLastTap < cooldownMs
        val ex = ArrayList<Int>(); val ey = ArrayList<Int>(); val et = ArrayList<Int>()
        var fastT = 0; var fastX = 0; var fastY = 0; var hasFast = false
        val t0 = ts[0]
        ex += xs[0]; ey += ys[0]; et += 0
        val last = if (checkLast) xs.size - 1 else xs.size - 2
        for (i in 1 until xs.size) {
            val x = xs[i]; val y = ys[i]; val t = ts[i] - t0
            val li = ex.size - 1
            val dist = hypot((x - ex[li]).toDouble(), (y - ey[li]).toDouble()).toInt()
            val ms = t - et[li]
            if (ms > 0 && !hasFast && dist * 1000 > fastMoveSpeed * ms) { hasFast = true; fastT = t; fastX = x; fastY = y }
            if (dist > sampling && t >= et[li]) { ex += x; ey += y; et += t }
            if (i > last || !hasFast) continue
            val lt = et[ex.size - 1]
            val dT = lt - fastT
            if (dT < 0) continue
            val dD = hypot((ex[ex.size - 1] - fastX).toDouble(), (ey[ey.size - 1] - fastY).toDouble()).toInt()
            val dThr = if (!after || dT >= decay) distTo else distFrom - (distFrom - distTo) * dT / decay
            val tThr = if (!after || dT >= decay) timeTo else timeFrom - (timeFrom - timeTo) * dT / decay
            if (dT >= tThr && dD >= dThr) return i
        }
        return -1
    }
}

/**
 * `tapreplay`: how often would taps start a swipe? (docs/engine-swipe.md, section 10.5.) (1) The How-We-Swipe single-letter words (a, i: the
 * participants tapped them between swipes, full touch traces) through [GestureStartRule], as if no tap came within the cooldown before; also
 * the real swipes (each should start). (2) How-We-Type (hwt=DIR of its Typing_log csv files: one point per tap, no traces): the share of taps
 * that come later than the cooldown after the previous tap, the only ones the 0.35-key rule applies to. Keys: hwt, plus the usual ones.
 */
fun SwipeEval.tapReplay() {
    val rule = GestureStartRule(geo.pitch.toInt())
    val p = params()
    val dec = SwipeDecoder(lex, geo, p); val ng = lm("asset")
    val acc = Acc()
    for (split in listOf("fit", "dev", "test")) for (it in hwsItems(split, keepAll = true)) {
        val t = it.trace
        val kind = when (it.status) { "single" -> "tap"; "ok" -> "swipe"; else -> continue }
        acc.add(kind, "n")
        val k = rule.startIndex(t.xs, t.ys, t.times, 10_000)
        val kl = rule.startIndex(t.xs, t.ys, t.times, 10_000, checkLast = true)
        val travel = if (t.size < 2) 0.0 else (0 until t.size).maxOf { j -> hypot((t.xs[j] - t.xs[0]).toDouble(), (t.ys[j] - t.ys[0]).toDouble()) } / geo.pitch
        val tb = when { travel < 0.1 -> "a<0.1"; travel < 0.2 -> "b<0.2"; travel < 0.35 -> "c<0.35"; travel < 0.6 -> "d<0.6"; travel < 1.0 -> "e<1"; else -> "f>=1" }
        acc.add(kind, "travel_$tb")
        if (k >= 0) { acc.add(kind, "starts"); acc.add(kind, "starts_travel_$tb") }
        if (rule.startIndex(t.xs, t.ys, t.times, 200) >= 0) acc.add(kind, "starts_200ms_travel_$tb")
        if (kl >= 0) acc.add(kind, "starts_incl_up_point")
        if (rule.startIndex(t.xs, t.ys, t.times, 200) >= 0) acc.add(kind, "starts_200ms_after_a_tap")
        if (kind == "tap" && k >= 0) {
            val w = dec.decode(t, it.context, ng, 1).firstOrNull()?.word
            acc.add(kind, if (w == null) "started_no_word" else "started_word")
        }
    }
    acc.print()
    val dir = a["hwt"] ?: return
    var n = 0; var exposed = 0; var exposed350 = 0
    val gaps = IntArray(8)
    for (f in File(dir).listFiles { x -> x.name.endsWith(".csv") }!!.sortedBy { it.name }) {
        var prevS = ""; var prevT = -1
        for (l in f.readLines().drop(1)) {
            val c = l.split(','); if (c.size < 10) continue
            val s = c[1] + "/" + c[2] + "/" + c[3]; val t = c[4].toIntOrNull() ?: continue
            if (s == prevS && prevT >= 0) {
                val g = t - prevT; n++
                if (g >= 500) exposed++; if (g >= 350) exposed350++
                gaps[when { g < 150 -> 0; g < 250 -> 1; g < 350 -> 2; g < 500 -> 3; g < 750 -> 4; g < 1000 -> 5; g < 2000 -> 6; else -> 7 }]++
            }
            prevS = s; prevT = t
        }
    }
    println("HWT taps with a previous tap in the sentence: $n; at least 500 ms after it (exposed to the 0.35-key rule): $exposed (%.1f%%); at least 350 ms: $exposed350 (%.1f%%)".format(100.0 * exposed / n, 100.0 * exposed350 / n))
    println("HWT gap histogram (ms) <150 <250 <350 <500 <750 <1000 <2000 >=2000: " + gaps.joinToString(" "))
}
