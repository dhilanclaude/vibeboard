// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * Selection without sorting everything: the decoder's beam threshold (the value a full sort would put at one index) and its shortlists (the first few of a stable
 * sort) are asked on every layer of every search, over thousands of states or candidates, and a full sort was a third of a decode's time. The answers are exactly
 * those of the sorts they replace (SelectTest compares them on random and tied inputs).
 */
internal object Select {
    /**
     * The value that sits at index [k] when the first [n] entries of [a] are sorted ascending (as [java.util.Arrays.sort] orders doubles). [a] is reordered.
     * With a NaN among them the full sort decides (its order puts NaN last).
     */
    fun kthSmallest(a: DoubleArray, n: Int, k: Int): Double {
        for (i in 0 until n) if (a[i].isNaN()) { java.util.Arrays.sort(a, 0, n); return a[k] }
        var lo = 0; var hi = n - 1
        while (lo < hi) {
            val x = a[lo]; val y = a[(lo + hi) ushr 1]; val z = a[hi]
            val pv = if (x < y) { if (y < z) y else if (x < z) z else x } else { if (x < z) x else if (y < z) z else y }
            var i = lo; var j = hi
            while (i <= j) {
                while (a[i] < pv) i++
                while (a[j] > pv) j--
                if (i <= j) { val t = a[i]; a[i] = a[j]; a[j] = t; i++; j-- }
            }
            if (k <= j) hi = j else if (k >= i) lo = i else return a[k]
        }
        return a[k]
    }

    /**
     * The indices of the first [k] entries of the first [n] [keys] when they are stable-sorted by key, largest first (ties keep their order, as
     * `indices.sortedByDescending { keys[it] }.take(k)`; keys compare as [Double.compareTo] does, so NaN is the largest), best first.
     */
    fun topIndices(keys: DoubleArray, n: Int, k: Int): IntArray {
        require(k >= 0) { "Requested element count $k is less than zero." }
        val size = minOf(k, n)
        val best = IntArray(size)
        var have = 0
        for (i in 0 until n) {
            val v = keys[i]
            if (have == size) {
                if (size == 0 || v.compareTo(keys[best[size - 1]]) <= 0) continue   // not above the last kept one (a tie comes later in the original order, so it stays behind)
                have--
            }
            var p = have
            while (p > 0 && v.compareTo(keys[best[p - 1]]) > 0) { best[p] = best[p - 1]; p-- }
            best[p] = i
            have++
        }
        return best
    }
}
