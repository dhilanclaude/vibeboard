// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.hypot

/**
 * The lines of a trace as DRAWN: every drawn border ends on another drawn border or at the margin of the keyboard, so that the lines make closed outlines and none stops in mid-air.
 *
 * The trace follows each border between two keys until it loses it, and draws only the borders that touch a rule key (letters, space, comma, period): a border between two other keys
 * (Shift against 123, Backspace against Enter) is not drawn. Where a drawn border meets such a hidden one, or at the tip of a very thin piece of a region, the end of a drawn line stops a few
 * px short of the line it belongs to: a line that ends in mid-air. This closes such an end; no decision is looked at or changed, only the picture's lines:
 * 1. an end that touches no other line (within [TOUCH] px, or a far part of its own line) and is not at the margin ([margin]) is joined to the nearest other line within [snap] px (a vertex is
 *    added at the nearest point of that line);
 * 2. an end that cannot be joined makes its line a stub: the line is dropped if it is no longer than [prune] px; a longer one is kept and counted ([Result.keptLong]);
 * 3. last, an end that misses the line it touches by a little ([SEEN] to [TOUCH] px: the trace finds each border's end by itself, to a few px) is led onto it, so that the lines meet in a point;
 * rounds repeat, since a dropped line can leave an end of another line without a neighbor.
 */
object RegionTidy {
    const val TOUCH = 3.0
    /** a miss (px) smaller than this is not seen */
    const val SEEN = 0.5
    private const val ROUNDS = 4
    private const val OWN_ARC = 12.0
    private const val EDGE = 8.0

    class Result(val borders: RegionBorders, val snapped: Int, val dropped: Int, val keptLong: Int)

    private class L(val a: Int, val b: Int, val xs: ArrayList<Float>, val ys: ArrayList<Float>) {
        var alive = true
        fun len(): Double { var s = 0.0; for (i in 1 until xs.size) s += hypot((xs[i] - xs[i - 1]).toDouble(), (ys[i] - ys[i - 1]).toDouble()); return s }
        fun x(atStart: Boolean) = (if (atStart) xs[0] else xs[xs.size - 1]).toDouble()
        fun y(atStart: Boolean) = (if (atStart) ys[0] else ys[ys.size - 1]).toDouble()
    }

    /** squared distance from (x, y) to segment i of the arrays, and the nearest point */
    private fun nearest(m: L, x: Double, y: Double): DoubleArray {
        var best = Double.MAX_VALUE; var bx = 0.0; var by = 0.0
        for (i in 0 until m.xs.size - 1) {
            val ax = m.xs[i].toDouble(); val ay = m.ys[i].toDouble(); val dx = m.xs[i + 1] - ax; val dy = m.ys[i + 1] - ay; val l2 = dx * dx + dy * dy
            val t = if (l2 <= 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
            val px = ax + t * dx; val py = ay + t * dy; val d = (x - px) * (x - px) + (y - py) * (y - py)
            if (d < best) { best = d; bx = px; by = py }
        }
        return doubleArrayOf(best, bx, by)
    }

    /** whether the end of [l] lies within [TOUCH] px of a part of [l] itself that starts at least [OWN_ARC] px along it (a loop, a needle folded back on itself) */
    private fun touchesOwn(l: L, atStart: Boolean): Boolean {
        val x = l.x(atStart); val y = l.y(atStart)
        val n = l.xs.size; var arc = 0.0; var i = if (atStart) 0 else n - 1; val step = if (atStart) 1 else -1
        while (i + step in 0 until n) {
            val j = i + step
            val ax = l.xs[i].toDouble(); val ay = l.ys[i].toDouble(); val dx = l.xs[j] - ax; val dy = l.ys[j] - ay
            if (arc >= OWN_ARC) {
                val l2 = dx * dx + dy * dy
                val t = if (l2 <= 0.0) 0.0 else (((x - ax) * dx + (y - ay) * dy) / l2).coerceIn(0.0, 1.0)
                if (hypot(x - (ax + t * dx), y - (ay + t * dy)) <= TOUCH) return true
            }
            arc += hypot(dx, dy); i = j
        }
        return false
    }

    /** whether the two ends of [l] meet as those of a loop do: their outward directions are more than 60 degrees apart (those of a needle are nearly the same) */
    private fun facing(l: L): Boolean {
        val n = l.xs.size
        if (n < 3) return false
        val ax = l.xs[0] - l.xs[1]; val ay = l.ys[0] - l.ys[1]; val bx = l.xs[n - 1] - l.xs[n - 2]; val by = l.ys[n - 1] - l.ys[n - 2]
        return ax * bx + ay * by < 0.5f * hypot(ax, ay) * hypot(bx, by)
    }

    fun tidy(b: RegionBorders, snap: Double, prune: Double, margin: (Double, Double) -> Boolean): Result {
        val ls = ArrayList<L>()
        for (l in b.lines) if (l.size >= 2) ls.add(L(l.a, l.b, ArrayList(l.xs.take(l.size)), ArrayList(l.ys.take(l.size))))
        var snapped = 0; var dropped = 0
        fun atEdge(x: Double, y: Double) = x < EDGE || y < EDGE || x > b.w - 1 - EDGE || y > b.h - 1 - EDGE
        /** the nearest point of another live line to the end of [l]: squared distance, x, y; null if the end is no end that needs a neighbor (at the edge, touching, at the margin) */
        fun open(l: L, atStart: Boolean): DoubleArray? {
            val x = l.x(atStart); val y = l.y(atStart)
            if (atEdge(x, y) || touchesOwn(l, atStart)) return null
            var best = Double.MAX_VALUE; var bx = 0.0; var by = 0.0
            for (m in ls) { if (m === l || !m.alive) continue
                val r = nearest(m, x, y); if (r[0] < best) { best = r[0]; bx = r[1]; by = r[2] } }
            if (best <= TOUCH * TOUCH) return null
            if (margin(x, y)) return null
            return doubleArrayOf(best, bx, by)
        }
        for (round in 0 until ROUNDS) {
            var changed = false
            val pendant = HashSet<L>()
            for (l in ls) {
                if (!l.alive) continue
                for (atStart in booleanArrayOf(true, false)) {
                    val o = open(l, atStart) ?: continue
                    if (Math.sqrt(o[0]) <= snap) {
                        if (atStart) { l.xs.add(0, o[1].toFloat()); l.ys.add(0, o[2].toFloat()) } else { l.xs.add(o[1].toFloat()); l.ys.add(o[2].toFloat()) }
                        snapped++; changed = true
                    } else pendant.add(l)
                }
            }
            for (l in pendant) if (l.len() <= prune) { l.alive = false; dropped++; changed = true }
            if (!changed) break
        }
        for (l in ls) if (l.alive) for (atStart in booleanArrayOf(true, false)) {
            val x = l.x(atStart); val y = l.y(atStart)
            if (atEdge(x, y)) continue
            var best = Double.MAX_VALUE; var bx = 0.0; var by = 0.0
            for (m in ls) { if (m === l || !m.alive) continue
                val r = nearest(m, x, y); if (r[0] < best) { best = r[0]; bx = r[1]; by = r[2] } }
            // a closed loop: its own other end, which it meets at an angle (the two ends of a needle run side by side: its mouth stays open)
            val ox = l.x(!atStart); val oy = l.y(!atStart); val od = (ox - x) * (ox - x) + (oy - y) * (oy - y)
            if (od < best && l.len() >= OWN_ARC && facing(l)) { best = od; bx = ox; by = oy }
            if (best <= SEEN * SEEN || best > TOUCH * TOUCH) continue
            if (atStart) { l.xs.add(0, bx.toFloat()); l.ys.add(0, by.toFloat()) } else { l.xs.add(bx.toFloat()); l.ys.add(by.toFloat()) }
        }
        var keptLong = 0
        for (l in ls) if (l.alive) for (atStart in booleanArrayOf(true, false)) if (open(l, atStart) != null) keptLong++
        val out = ls.filter { it.alive }.map { RegionBorders.Line(it.a, it.b, it.xs.toFloatArray(), it.ys.toFloatArray()) }
        return Result(RegionBorders(b.w, b.h, out, b.junctions, b.evals, b.complete, b.stats, b.sameField), snapped, dropped, keptLong)
    }
}
