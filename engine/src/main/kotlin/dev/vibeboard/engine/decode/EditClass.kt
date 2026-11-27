// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.Locale

/**
 * The kind of edit that relates the string the user typed to the word they ended up with (docs/engine-decoder.md, "What the user fixes by hand").
 * Computed on the phone from the two strings, kept as a number, the strings are discarded. Viewed from the typist: [INSERTION] means the typed string
 * has a letter too many, [DELETION] one too few.
 *
 * [SAME] the strings are equal (an apostrophe's style apart); [NEIGHBOR] one letter replaced by the letter of a neighboring key; [FAR] one letter replaced
 * by a letter of a key that is not a neighbor; [INSERTION] one extra letter; [DELETION] one letter missing; [TRANSPOSITION] two adjacent letters swapped;
 * [DOUBLED] a letter doubled that is single in the other string (either way); [SPACE] they differ by a space only; [APOSTROPHE] by an apostrophe only;
 * [HYPHEN] by a hyphen only; [CAPS] by capital letters only; [SEVERAL] two or three edits (at most half the longer string); [UNRELATED] anything else.
 */
object EditClass {
    const val SAME = 0
    const val NEIGHBOR = 1
    const val FAR = 2
    const val INSERTION = 3
    const val DELETION = 4
    const val TRANSPOSITION = 5
    const val DOUBLED = 6
    const val SPACE = 7
    const val APOSTROPHE = 8
    const val HYPHEN = 9
    const val CAPS = 10
    const val SEVERAL = 11
    const val UNRELATED = 12
    const val COUNT = 13

    val NAMES = listOf("same", "neighbor_key", "far_substitution", "insertion", "deletion", "transposition", "doubled", "space", "apostrophe", "hyphen", "capitalization", "several", "unrelated")

    private const val MAX_LEN = 48

    /** Neighboring keys of the standard letter rows (staggered by half a key per row); the phone passes the geometry of the layout in use instead. */
    val QWERTY: (Int, Int) -> Boolean = { a, b ->
        val pa = qwertyPos(a); val pb = qwertyPos(b)
        pa != null && pb != null && a != b && Math.abs(pa.first - pb.first) <= 1 && Math.abs(pa.second - pb.second) <= 1.0
    }
    private val ROWS = arrayOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
    private fun qwertyPos(c: Int): Pair<Int, Double>? {
        for ((r, row) in ROWS.withIndex()) { val i = if (c < 128) row.indexOf(c.toChar()) else -1; if (i >= 0) return r to (i + 0.5 * r) }
        return null
    }

    /** The class of the edit from [typed] to [wanted]. [near]: whether two lowercase letters (code points) are neighboring keys. */
    fun of(typed: String, wanted: String, near: (Int, Int) -> Boolean = QWERTY): Int {
        val a0 = typed.replace('’', '\''); val b0 = wanted.replace('’', '\'')
        if (a0 == b0) return SAME
        val a = a0.lowercase(Locale.ROOT); val b = b0.lowercase(Locale.ROOT)
        if (a == b) return CAPS
        // separators only
        if (strip(a) == strip(b)) {
            val ds = count(a, ' ') != count(b, ' '); val da = count(a, '\'') != count(b, '\''); val dh = count(a, '-') != count(b, '-')
            return when {
                ds && !da && !dh -> SPACE
                da && !ds && !dh -> APOSTROPHE
                dh && !ds && !da -> HYPHEN
                else -> SEVERAL
            }
        }
        if (a.length > MAX_LEN || b.length > MAX_LEN) return UNRELATED
        val x = a.codePoints().toArray(); val y = b.codePoints().toArray()
        val d = distance(x, y)
        if (d == 1) return single(x, y, near)
        return if (d <= 3 && 2 * d <= maxOf(x.size, y.size)) SEVERAL else UNRELATED
    }

    private fun strip(s: String) = s.filter { it != ' ' && it != '\'' && it != '-' }
    private fun count(s: String, c: Char) = s.count { it == c }

    private fun single(x: IntArray, y: IntArray, near: (Int, Int) -> Boolean): Int {
        var i = 0
        while (i < minOf(x.size, y.size) && x[i] == y[i]) i++
        return when {
            x.size == y.size ->
                if (i + 1 < x.size && x[i] == y[i + 1] && x[i + 1] == y[i]) TRANSPOSITION else if (near(x[i], y[i])) NEIGHBOR else FAR
            x.size > y.size -> if ((i > 0 && x[i] == x[i - 1]) || (i + 1 < x.size && x[i] == x[i + 1])) DOUBLED else INSERTION
            else -> if ((i > 0 && y[i] == y[i - 1]) || (i + 1 < y.size && y[i] == y[i + 1])) DOUBLED else DELETION
        }
    }

    /** Optimal string alignment distance (insertion, deletion, substitution, adjacent transposition each 1). */
    fun distance(x: IntArray, y: IntArray): Int {
        val n = x.size; val m = y.size
        var pp = IntArray(m + 1); var p = IntArray(m + 1) { it }; var c = IntArray(m + 1)
        for (i in 1..n) {
            c[0] = i
            for (j in 1..m) {
                var v = minOf(p[j] + 1, c[j - 1] + 1, p[j - 1] + if (x[i - 1] == y[j - 1]) 0 else 1)
                if (i > 1 && j > 1 && x[i - 1] == y[j - 2] && x[i - 2] == y[j - 1]) v = minOf(v, pp[j - 2] + 1)
                c[j] = v
            }
            val t = pp; pp = p; p = c; c = t
        }
        return p[m]
    }
}
