// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.util.Random
import kotlin.math.abs

/**
 * Generates typing with a known touch model: offset d (in P) = b[key] + A m + sigma(speed) * N(0,1), where m is the
 * vector from the previous same-side touch to the target center. Keys near the vertical midline are not used so a
 * tap's side is known from its key. Positions are drawn so the tap stays inside its key (redraw otherwise).
 */
class SyntheticTyper(seed: Long) {
    val random = Random(seed)
    val alphabet = "qwerasdfzxcujiopklmnbh".filterNot { it in "tygv" }
    val bx = HashMap<Int, Double>(); val by = HashMap<Int, Double>()
    val a = doubleArrayOf(0.020, 0.005, -0.004, 0.015) // dx = a0 mx + a1 my; dy = a2 mx + a3 my
    val sigmaBySpeed = doubleArrayOf(0.09, 0.075, 0.06, 0.05, 0.045)
    val sigmaFirst = 0.05
    val separators = intArrayOf(Keys.COMMA, Keys.PERIOD)

    init { for (c in alphabet + ",." ) { bx[c.code] = (random.nextDouble() - 0.5) * 0.16; by[c.code] = (random.nextDouble() - 0.5) * 0.16 } }

    class Last(val x: Float, val y: Float, val t: Long)
    private val last = arrayOfNulls<Last>(2)
    private var prevAny: Last? = null
    var clock = 1000L
    val linker = TapLinker()
    /** expected taps per (key, ctx, speed bin), computed independently of the library */
    val expected = HashMap<Triple<Int, Int, Int>, Int>()
    var totalTaps = 0

    fun side(code: Int) = if (TestKb.cx(code) < TestKb.WIDTH / 2f) 0 else 1

    /** One tap aimed at [code] after [gapMs] since the previous tap. */
    fun tap(code: Int, gapMs: Long, pressedOverride: Int? = null): Tap {
        clock += gapMs
        val s = side(code)
        val pa = prevAny
        val ps = last[s]?.takeIf { clock - it.t <= 1500 }
        val sigma = if (pa == null || clock - pa.t > 1500) sigmaFirst else sigmaBySpeed[Tap.speedBinOf(clock - pa.t)]
        var dx: Double; var dy: Double
        var mx = 0.0; var my = 0.0
        if (ps != null) { mx = (TestKb.cx(code) - ps.x) / TestKb.P.toDouble(); my = (TestKb.cy(code) - ps.y) / TestKb.P.toDouble() }
        do {
            dx = bx[code]!! + a[0] * mx + a[1] * my + sigma * random.nextGaussian()
            dy = by[code]!! + a[2] * mx + a[3] * my + sigma * random.nextGaussian()
        } while (abs(dx) > 0.5 || abs(dy) > 0.5 * TestKb.ROW_H / TestKb.P)
        val x = (TestKb.cx(code) + dx * TestKb.P).toFloat(); val y = (TestKb.cy(code) + dy * TestKb.P).toFloat()
        val t = Tap(pressedOverride ?: code, x, y, clock, TestKb.geometry, 0, 20f, 15f, 0.1f, 0.4f)
        t.upMs = clock + 60
        linker.link(t)
        val ctx = if (pa == null || clock - pa.t > 1500) 0 else if (side(code) == (if (pa.x < TestKb.WIDTH / 2f) 0 else 1)) 1 else 2
        val speed = if (ctx == 0) -1 else Tap.speedBinOf(clock - pa!!.t)
        expected.merge(Triple(code, ctx, speed), 1, Int::plus)
        totalTaps++
        val me = Last(x, y, clock)
        last[if (x < TestKb.WIDTH / 2f) 0 else 1] = me
        prevAny = me
        return t
    }

    fun randomGap(): Long = when (random.nextInt(12)) { 0 -> 1600L + random.nextInt(2000); else -> 40L + random.nextInt(700) }

    fun randomWord(): String = String(CharArray(3 + random.nextInt(6)) { alphabet[random.nextInt(alphabet.length)] })

    /** Types a plain word followed by a separator tap; feeds everything into [store]. Returns the word. */
    fun typeWord(store: StatsStore, week: Int, word: String = randomWord()): String {
        val taps = word.map { tap(it.code, randomGap()) }
        for (t in taps) store.addTapObservation(t, week)
        store.addWord(Labeller.typed(taps, word, false), week, true)
        val sep = tap(separators[random.nextInt(2)], randomGap())
        store.addTapObservation(sep, week)
        store.addSpecialTap(sep, week)
        return word
    }
}
