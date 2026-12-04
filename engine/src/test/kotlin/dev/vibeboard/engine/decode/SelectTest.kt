// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The selections that replaced the decoder's full sorts give exactly what the sorts gave (random inputs, ties, infinities, NaN, every k). */
class SelectTest {
    private fun inputs(r: Random): DoubleArray {
        val n = r.nextInt(60)
        val levels = 1 + r.nextInt(8)                       // few levels: many ties
        return DoubleArray(n) {
            when (r.nextInt(12)) {
                0 -> Double.NEGATIVE_INFINITY
                1 -> if (r.nextInt(6) == 0) Double.POSITIVE_INFINITY else (r.nextInt(levels)).toDouble()
                2 -> (r.nextInt(levels) * 0.25) - 1.0
                else -> if (r.nextBoolean()) r.nextInt(levels).toDouble() else r.nextGaussian() * 10
            }
        }
    }

    @Test fun kthSmallestIsTheSortedValue() {
        val r = Random(1)
        repeat(20000) {
            val a = inputs(r)
            if (a.isEmpty()) return@repeat
            val sorted = a.copyOf().also { it.sort() }
            val k = r.nextInt(a.size)
            assertEquals(sorted[k], Select.kthSmallest(a.copyOf(), a.size, k), "n=${a.size} k=$k ${a.toList()}")
        }
    }

    @Test fun kthSmallestOnlyReadsTheFirstN() {
        val r = Random(2)
        repeat(2000) {
            val a = inputs(r)
            if (a.size < 2) return@repeat
            val n = 1 + r.nextInt(a.size)
            val sorted = a.copyOf(n).also { it.sort() }
            val k = r.nextInt(n)
            assertEquals(sorted[k], Select.kthSmallest(a.copyOf(), n, k))
        }
    }

    @Test fun kthSmallestWithNaNFollowsTheSortOrder() {
        val a = doubleArrayOf(3.0, Double.NaN, 1.0, 2.0, Double.NaN)
        for (k in a.indices) assertEquals(a.copyOf().also { it.sort() }[k].toString(), Select.kthSmallest(a.copyOf(), a.size, k).toString())
    }

    @Test fun topIndicesIsTheStableSortedPrefix() {
        val r = Random(3)
        repeat(20000) {
            val a = inputs(r)
            val k = r.nextInt(a.size + 3)
            val want = a.indices.sortedByDescending { a[it] }.take(k)
            assertEquals(want, Select.topIndices(a, a.size, k).toList(), "n=${a.size} k=$k ${a.toList()}")
        }
    }

    @Test fun topIndicesWithNaNAndNegativeZeroFollowCompareTo() {
        val a = doubleArrayOf(0.0, -0.0, Double.NaN, 1.0, 0.0, Double.NaN, -0.0)
        for (k in 0..a.size + 1) assertEquals(a.indices.sortedByDescending { a[it] }.take(k), Select.topIndices(a, a.size, k).toList(), "k=$k")
    }

    @Test fun topIndicesEdges() {
        assertContentEquals(IntArray(0), Select.topIndices(doubleArrayOf(), 0, 5))
        assertContentEquals(IntArray(0), Select.topIndices(doubleArrayOf(1.0, 2.0), 2, 0))
        assertContentEquals(intArrayOf(1, 0), Select.topIndices(doubleArrayOf(1.0, 2.0, 9.0), 2, 7))
        assertFailsWith<IllegalArgumentException> { Select.topIndices(doubleArrayOf(1.0), 1, -1) }
    }
}
