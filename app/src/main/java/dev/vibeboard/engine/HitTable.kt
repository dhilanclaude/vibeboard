// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

/**
 * The decision of the personal hit regions over a set of rectangles (the hit boxes of the keys, each moved by its learned offset).
 * Plain arrays and loops: nothing is allocated per touch. Rectangles are half open like android.graphics.Rect.contains
 * (left <= x < right).
 *
 * A point inside exactly one rectangle goes to that key; inside several, to the one whose (moved) centre is nearest; inside none,
 * to the one whose rectangle is nearest, ties by nearest centre. Remaining ties go to the higher [tieCode], like HeliBoard's own
 * detection does.
 */
class HitTable(
    private val left: IntArray, private val top: IntArray, private val right: IntArray, private val bottom: IntArray,
    private val centreX: FloatArray, private val centreY: FloatArray, private val tieCode: IntArray,
    /** keys that only get a touch no other key's rectangle contains (the spacers at the ends of rows), as in the stock detection */
    private val spacer: BooleanArray = BooleanArray(left.size),
) {
    val size get() = left.size

    fun left(i: Int) = left[i]
    fun top(i: Int) = top[i]
    fun right(i: Int) = right[i]
    fun bottom(i: Int) = bottom[i]

    /** index of the rectangle for the point, -1 if there are none */
    fun detect(x: Int, y: Int): Int {
        var best = -1
        var bestD = Float.MAX_VALUE
        var inside = 0
        var spacerInside = -1
        for (i in left.indices) {
            if (x < left[i] || x >= right[i] || y < top[i] || y >= bottom[i]) continue
            if (spacer[i]) { spacerInside = i; continue }
            inside++
            val dx = x - centreX[i]; val dy = y - centreY[i]
            val d = dx * dx + dy * dy
            if (best < 0 || d < bestD || (d == bestD && tieCode[i] > tieCode[best])) { best = i; bestD = d }
        }
        if (inside > 0) return best
        if (spacerInside >= 0) return spacerInside

        var bestE = Long.MAX_VALUE
        for (i in left.indices) {
            if (spacer[i]) continue
            val ex = if (x < left[i]) left[i] - x else if (x >= right[i]) x - (right[i] - 1) else 0
            val ey = if (y < top[i]) top[i] - y else if (y >= bottom[i]) y - (bottom[i] - 1) else 0
            val e = ex.toLong() * ex + ey.toLong() * ey
            val dx = x - centreX[i]; val dy = y - centreY[i]
            val d = dx * dx + dy * dy
            if (best < 0 || e < bestE || (e == bestE && (d < bestD || (d == bestD && tieCode[i] > tieCode[best])))) { best = i; bestE = e; bestD = d }
        }
        return best
    }

    companion object {
        /** A table from rectangles given as left, top, right, bottom and offsets already added; centres are the rectangle centres. */
        fun of(rects: List<IntArray>, tieCodes: IntArray): HitTable {
            val n = rects.size
            return HitTable(IntArray(n) { rects[it][0] }, IntArray(n) { rects[it][1] }, IntArray(n) { rects[it][2] }, IntArray(n) { rects[it][3] },
                FloatArray(n) { (rects[it][0] + rects[it][2] - 1) / 2f }, FloatArray(n) { (rects[it][1] + rects[it][3] - 1) / 2f }, tieCodes)
        }
    }
}
