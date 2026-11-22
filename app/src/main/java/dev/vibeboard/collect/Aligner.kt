// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

enum class OpKind { MATCH, SUB, EXTRA, MISSED, TRANSPOSE }

/**
 * One step of an alignment. [tap] is the index of the tap (EXTRA, MATCH, SUB, first tap of TRANSPOSE), [letter] the
 * index of the target letter (MISSED, MATCH, SUB, first letter of TRANSPOSE); -1 where not applicable.
 * TRANSPOSE covers taps tap, tap+1 and letters letter, letter+1: tap[tap] pressed letters[letter+1] and vice versa.
 */
class AlignOp(val kind: OpKind, val tap: Int, val letter: Int)

enum class AlignClass {
    EXACT, SUB1, SEVERAL, MISSED_DOUBLE, MISSED_OTHER, EXTRA_REPEAT, EXTRA_ADJACENT, EXTRA_OTHER,
    TRANSPOSITION_SAME, TRANSPOSITION_CROSS, REJECTED
}

class Alignment(
    val cost: Int,
    /** substitutions whose tap landed further than [Aligner.FAR_SUB_PITCHES] P from the target key's centre */
    val farSubs: Int,
    val ops: List<AlignOp>,
    val accepted: Boolean,
    val cls: AlignClass,
) {
    /** target letter index for each tap (the key it was aiming at), or -1 for an extra tap; size = taps */
    fun targetIndexPerTap(nTaps: Int): IntArray {
        val r = IntArray(nTaps) { -1 }
        for (op in ops) when (op.kind) {
            OpKind.MATCH, OpKind.SUB -> r[op.tap] = op.letter
            // the taps hit the keys of the swapped letters: each tap is labelled with the key it pressed
            OpKind.TRANSPOSE -> { r[op.tap] = op.letter + 1; r[op.tap + 1] = op.letter }
            else -> {}
        }
        return r
    }
}

/**
 * Damerau-Levenshtein (adjacent transpositions only) alignment of the taps of a word (T) to the letters of the word
 * that ended up in the text (W).
 *
 * Costs: match 0; substitution, extra tap, missed letter and adjacent transposition 1 each. Among alignments of equal
 * cost the one with fewer substitutions that are too far from their target is preferred; remaining ties are resolved
 * by a fixed rule that does not look at touch positions (an extra tap is preferred over a match, so in a run of equal keys the later
 * tap is the extra one), to avoid a bias in the touch statistics.
 *
 * Accepted only if cost <= max(1, letters/4) and no substitution is far: otherwise the change was a spelling or
 * word-choice change, not a motor slip, and nothing is learned from it.
 */
object Aligner {
    const val FAR_SUB_PITCHES = 1.6f
    private const val MAX_LEN = 48
    private const val SHIFT = 20 // score = cost << 20 | farSubs

    fun maxCost(letters: Int) = maxOf(1, letters / 4)

    /** Case-folded letters and digits of [word]; apostrophes, hyphens and other symbols are skipped. */
    fun letters(word: CharSequence): IntArray {
        val out = ArrayList<Int>(word.length)
        var i = 0
        while (i < word.length) {
            val cp = Character.codePointAt(word, i)
            i += Character.charCount(cp)
            if (Character.isLetterOrDigit(cp)) out.add(Character.toLowerCase(cp))
        }
        return out.toIntArray()
    }

    /**
     * Where [word] has a space between two words, as the number of [letters] before it: "hello world" gives {5}. Leading, trailing
     * and repeated spaces count once or not at all. Text that is one word gives an empty set.
     */
    fun spaceBoundaries(word: CharSequence): Set<Int> {
        val out = HashSet<Int>()
        var count = 0; var pending = false
        var i = 0
        while (i < word.length) {
            val cp = Character.codePointAt(word, i)
            i += Character.charCount(cp)
            if (Character.isLetterOrDigit(cp)) { if (pending) out.add(count); pending = false; count++ }
            else if (Character.isWhitespace(cp) && count > 0) pending = true
        }
        return out
    }

    /** Letter index (the number of letters of the word aligned before it) at which each op of [ops] happens, in order. */
    fun letterIndexPerOp(ops: List<AlignOp>): IntArray {
        val out = IntArray(ops.size)
        var j = 0
        for ((k, op) in ops.withIndex()) {
            out[k] = j
            when (op.kind) {
                OpKind.MATCH, OpKind.SUB, OpKind.MISSED -> j++
                OpKind.TRANSPOSE -> j += 2
                OpKind.EXTRA -> {}
            }
        }
        return out
    }

    fun align(taps: List<Tap>, letters: IntArray): Alignment {
        val n = taps.size
        val m = letters.size
        if (n == 0 || m == 0 || n > MAX_LEN || m > MAX_LEN) return Alignment(maxOf(n, m), 0, emptyList(), false, AlignClass.REJECTED)
        val w = m + 1
        val d = LongArray((n + 1) * w)
        val from = ByteArray((n + 1) * w) // 1 diag, 2 transpose, 3 extra tap, 4 missed letter
        for (i in 1..n) { d[i * w] = i.toLong() shl SHIFT; from[i * w] = 3 }
        for (j in 1..m) { d[j] = j.toLong() shl SHIFT; from[j] = 4 }
        for (i in 1..n) for (j in 1..m) {
            val tap = taps[i - 1]
            val same = tap.code == letters[j - 1]
            val sub = if (same) 0L else (1L shl SHIFT) + (if (isFar(tap, letters[j - 1])) 1 else 0)
            // ties: extra tap, then missed letter, then match/substitution, then transposition (see class comment)
            var best = d[(i - 1) * w + j] + (1L shl SHIFT); var f: Byte = 3
            val ms = d[i * w + j - 1] + (1L shl SHIFT)
            if (ms < best) { best = ms; f = 4 }
            val dg = d[(i - 1) * w + j - 1] + sub
            if (dg < best) { best = dg; f = 1 }
            if (i >= 2 && j >= 2 && taps[i - 1].code == letters[j - 2] && taps[i - 2].code == letters[j - 1] && taps[i - 1].code != taps[i - 2].code) {
                val t = d[(i - 2) * w + j - 2] + (1L shl SHIFT)
                if (t < best) { best = t; f = 2 }
            }
            d[i * w + j] = best; from[i * w + j] = f
        }
        val total = d[n * w + m]
        val cost = (total shr SHIFT).toInt()
        val far = (total and ((1L shl SHIFT) - 1)).toInt()
        val ops = ArrayList<AlignOp>()
        var i = n; var j = m
        while (i > 0 || j > 0) {
            when (from[i * w + j].toInt()) {
                1 -> { ops.add(AlignOp(if (taps[i - 1].code == letters[j - 1]) OpKind.MATCH else OpKind.SUB, i - 1, j - 1)); i--; j-- }
                2 -> { ops.add(AlignOp(OpKind.TRANSPOSE, i - 2, j - 2)); i -= 2; j -= 2 }
                3 -> { ops.add(AlignOp(OpKind.EXTRA, i - 1, -1)); i-- }
                else -> { ops.add(AlignOp(OpKind.MISSED, -1, j - 1)); j-- }
            }
        }
        ops.reverse()
        val accepted = cost <= maxCost(m) && far == 0
        return Alignment(cost, far, ops, accepted, if (accepted) classify(taps, letters, ops, cost) else AlignClass.REJECTED)
    }

    private fun isFar(tap: Tap, targetCode: Int) = tap.geometry.distanceInPitches(targetCode, tap.x, tap.y) > FAR_SUB_PITCHES

    private fun classify(taps: List<Tap>, letters: IntArray, ops: List<AlignOp>, cost: Int): AlignClass {
        if (cost == 0) return AlignClass.EXACT
        if (cost >= 2) return AlignClass.SEVERAL
        val op = ops.first { it.kind != OpKind.MATCH }
        return when (op.kind) {
            OpKind.SUB -> AlignClass.SUB1
            OpKind.MISSED -> {
                val k = op.letter
                if ((k > 0 && letters[k] == letters[k - 1]) || (k + 1 < letters.size && letters[k] == letters[k + 1])) AlignClass.MISSED_DOUBLE
                else AlignClass.MISSED_OTHER
            }
            OpKind.EXTRA -> {
                val e = op.tap
                val neighbours = listOfNotNull(taps.getOrNull(e - 1), taps.getOrNull(e + 1))
                when {
                    neighbours.any { it.code == taps[e].code } -> AlignClass.EXTRA_REPEAT
                    neighbours.any { keyDistance(taps[e], it.code) <= FAR_SUB_PITCHES } -> AlignClass.EXTRA_ADJACENT
                    else -> AlignClass.EXTRA_OTHER
                }
            }
            OpKind.TRANSPOSE -> if (taps[op.tap].side == taps[op.tap + 1].side) AlignClass.TRANSPOSITION_SAME else AlignClass.TRANSPOSITION_CROSS
            else -> AlignClass.EXACT
        }
    }

    /** distance in P between the centres of the key of [tap] and key [other] */
    private fun keyDistance(tap: Tap, other: Int): Float {
        val g = tap.geometry
        if (!g.hasKey(tap.code) || !g.hasKey(other)) return Float.POSITIVE_INFINITY
        return Math.hypot((g.centreX(tap.code) - g.centreX(other)).toDouble(), (g.centreY(tap.code) - g.centreY(other)).toDouble()).toFloat() / g.profile.pitch
    }
}
