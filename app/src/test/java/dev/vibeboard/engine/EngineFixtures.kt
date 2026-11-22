// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Labeller
import dev.vibeboard.collect.PosClass
import dev.vibeboard.collect.Profile
import dev.vibeboard.collect.StatsStore
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.TapLabel
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.Tier

/** The keyboard of the collect tests (1080 px wide, P = 108, rows of 140 px) with cell sizes, as a geometry with a signature (or without). */
fun testGeometry(signature: String = "sigA", layout: String = "qwerty", width: Int = 1080, shiftKey: Pair<Int, Float>? = null, barWidth: Float = TestKb.P): KeyGeometry {
    val centres = HashMap<Int, FloatArray>()
    for (code in TestKb.geometry.keyCodes()) {
        var cx = TestKb.cx(code)
        if (shiftKey != null && shiftKey.first == code) cx += shiftKey.second
        centres[code] = floatArrayOf(cx, TestKb.cy(code), if (code == dev.vibeboard.collect.Keys.SPACE) barWidth else TestKb.P, TestKb.ROW_H)
    }
    return KeyGeometry(Profile.of(false, width, 560, TestKb.P, TestKb.ROW_H, layout, signature = signature), centres)
}

/** Adds [n] labelled taps (tier plain) of [code], all landing at the offset ([dx], [dy]) px from the key's cell centre, to [stats]. */
fun feed(stats: StatsStore, g: KeyGeometry, code: Int, dx: Float, dy: Float, n: Int, week: Int = 202647) {
    repeat(n) { i ->
        val tap = Tap(code, g.centreX(code) + dx, g.centreY(code) + dy, 1000L + i * 1000, g)
        tap.upMs = tap.downMs + 60
        stats.addLabelled(listOf(TapLabel(tap, code, PosClass.INNER, 3, false)), Tier.PLAIN, week, false)
    }
}

/**
 * Adds [n] labelled taps of [code] spread normally around the offset ([mx], [my]) px from the key's cell centre (spreads [sx], [sy] px), to [stats];
 * with [minDy] only taps with dy >= minDy are kept (those the stock edge of the key let through).
 */
fun feedNormal(stats: StatsStore, g: KeyGeometry, code: Int, mx: Float, my: Float, sx: Float, sy: Float, n: Int, seed: Long,
               minDy: Float = Float.NEGATIVE_INFINITY, tier: Tier = Tier.PLAIN, week: Int = 202647): Int {
    val r = java.util.Random(seed)
    var kept = 0
    var i = 0
    while (kept < n && i < 100 * n) {
        val dx = mx + sx * r.nextGaussian().toFloat(); val dy = my + sy * r.nextGaussian().toFloat()
        i++
        if (dy < minDy) continue
        val tap = Tap(code, g.centreX(code) + dx, g.centreY(code) + dy, 1000L + kept * 1000L, g)
        tap.upMs = tap.downMs + 60
        stats.addLabelled(listOf(TapLabel(tap, code, PosClass.INNER, 3, false)), tier, week, false)
        kept++
    }
    return kept
}
