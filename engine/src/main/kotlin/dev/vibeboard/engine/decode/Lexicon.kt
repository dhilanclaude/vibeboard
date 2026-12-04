// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import kotlin.math.ln

/** Symbols of the trie: 0..25 = a..z, 26 = apostrophe. */
object Sym {
    const val APOS = 26
    const val COUNT = 27
    fun of(c: Char): Int = when (c) { in 'a'..'z' -> c - 'a'; '\'' -> APOS; else -> -1 }
    fun char(s: Int): Char = if (s == APOS) '\'' else 'a' + s
}

/**
 * Words with counts in a trie (compact arrays; node 0 is the root, children of a node have consecutive ids, sorted by symbol).
 * [lp] is the unigram log probability of each word; [unkMass] of the probability mass is reserved for strings that are not in the lexicon.
 * Words must be unique and made of a-z and apostrophes. Memory: about 35 bytes per trie node (about 2.3 nodes per word) plus the words.
 */
class Lexicon(val words: Array<String>, val counts: LongArray, val unkMass: Double = 0.02, /** the total the counts are relative to (default: their own sum); a small lexicon of extra words uses the main lexicon's total so that the probabilities compare */ val total: Double = counts.sum().toDouble()) {
    val size = words.size
    val lp = DoubleArray(size) { ln((1 - unkMass) * counts[it] / total) }
    val unkLp = ln(unkMass)

    val nodeCount: Int
    val childStart: IntArray
    val childSym: ByteArray
    val childNode: IntArray
    val depth: IntArray
    val lastLetter: IntArray       // symbol of the last non-apostrophe letter on the path (-1 at the root)
    val parent: IntArray
    val edge: ByteArray            // symbol on the edge into the node
    val wordOf: IntArray           // word index if a word ends here, else -1
    val maxLp: DoubleArray         // best unigram log probability of any word in the subtree

    private class Ints(cap: Int) { var a = IntArray(cap); var n = 0
        fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }
        operator fun get(i: Int) = a[i] }

    init {
        // words in sorted order; every trie node is a range of them that share a prefix. Nodes are numbered breadth first.
        val order = words.indices.sortedWith { x, y -> words[x].compareTo(words[y]) }.toIntArray()
        val lo = Ints(1 shl 16); val hi = Ints(1 shl 16); val par = Ints(1 shl 16); val eg = Ints(1 shl 16); val dp = Ints(1 shl 16); val wd = Ints(1 shl 16)
        val cStart = Ints(1 shl 16); val cSym = Ints(1 shl 16); val cNode = Ints(1 shl 16)
        lo.add(0); hi.add(order.size); par.add(-1); eg.add(-1); dp.add(0); wd.add(-1)
        var q = 0
        val groups = ArrayList<IntArray>()   // (sym, lo, hi)
        while (q < lo.n) {
            val l = lo[q]; val h = hi[q]; val d = dp[q]
            var start = l
            if (words[order[l]].length == d) { wd.a[q] = order[l]; start = l + 1 }
            groups.clear()
            var i = start
            while (i < h) {
                val c = words[order[i]][d]
                var j = i + 1
                while (j < h && words[order[j]][d] == c) j++
                val s = Sym.of(c); require(s >= 0) { "bad lexicon symbol" }
                groups.add(intArrayOf(s, i, j))
                i = j
            }
            groups.sortBy { it[0] }              // the apostrophe sorts before the letters as a character, after them as a symbol
            cStart.add(cSym.n)
            for (g in groups) {
                cSym.add(g[0]); cNode.add(lo.n)
                lo.add(g[1]); hi.add(g[2]); par.add(q); eg.add(g[0]); dp.add(d + 1); wd.add(-1)
            }
            q++
        }
        nodeCount = lo.n
        childStart = IntArray(nodeCount + 1); for (k in 0 until nodeCount) childStart[k] = cStart[k]; childStart[nodeCount] = cSym.n
        childSym = ByteArray(cSym.n) { cSym[it].toByte() }
        childNode = cNode.a.copyOf(cSym.n)
        parent = par.a.copyOf(nodeCount); edge = ByteArray(nodeCount) { eg[it].toByte() }
        depth = dp.a.copyOf(nodeCount); wordOf = wd.a.copyOf(nodeCount)
        lastLetter = IntArray(nodeCount); lastLetter[0] = -1
        for (k in 1 until nodeCount) lastLetter[k] = if (edge[k].toInt() == Sym.APOS) lastLetter[parent[k]] else edge[k].toInt()
        maxLp = DoubleArray(nodeCount) { Double.NEGATIVE_INFINITY }
        for (k in nodeCount - 1 downTo 0) {
            if (wordOf[k] >= 0) maxLp[k] = maxOf(maxLp[k], lp[wordOf[k]])
            if (k > 0) maxLp[parent[k]] = maxOf(maxLp[parent[k]], maxLp[k])
        }
    }

    /** Index of [word] in [words], -1 if it is not a lexicon word (walks the trie). */
    fun indexOf(word: String): Int {
        var n = 0
        for (c in word) { val s = Sym.of(c); if (s < 0) return -1; n = child(n, s); if (n < 0) return -1 }
        return wordOf[n]
    }
    operator fun contains(word: String) = indexOf(word) >= 0

    /**
     * The absolute frequency rank of [word] in this lexicon: the number of words with a higher count (0 = the most frequent), -1 if it is not a lexicon word.
     * A scan of the counts (about a millisecond): for the few words the fix record looks at, never for the typing path.
     */
    fun rankOf(word: String): Int {
        val i = indexOf(word)
        if (i < 0) return -1
        val c = counts[i]
        var r = 0
        for (x in counts) if (x > c) r++
        return r
    }

    fun child(node: Int, sym: Int): Int {
        var a = childStart[node]; var b = childStart[node + 1] - 1
        while (a <= b) {
            val m = (a + b) ushr 1; val s = childSym[m].toInt()
            if (s == sym) return childNode[m]
            if (s < sym) a = m + 1 else b = m - 1
        }
        return -1
    }

    companion object {
        /** Reads `word<TAB>count` lines (most frequent first); at most [maxWords]. */
        fun load(path: String, maxWords: Int = Int.MAX_VALUE, unkMass: Double = 0.02): Lexicon {
            val ws = ArrayList<String>(); val cs = ArrayList<Long>()
            File(path).useLines { lines ->
                for (l in lines) {
                    if (ws.size >= maxWords) break
                    val t = l.split('\t'); if (t.size < 2) continue
                    ws += t[0]; cs += t[1].toLong()
                }
            }
            return Lexicon(ws.toTypedArray(), cs.toLongArray(), unkMass)
        }

        fun of(vararg entries: Pair<String, Long>, unkMass: Double = 0.02) =
            Lexicon(entries.map { it.first }.toTypedArray(), entries.map { it.second }.toLongArray(), unkMass)
    }
}

fun Lexicon.wordAt(node: Int): String = words[wordOf[node]]
