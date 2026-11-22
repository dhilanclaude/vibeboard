// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.TreeMap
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
 */
class Lexicon(val words: Array<String>, val counts: LongArray, val unkMass: Double = 0.02) {
    val size = words.size
    private val total = counts.sum().toDouble()
    val lp = DoubleArray(size) { ln((1 - unkMass) * counts[it] / total) }
    val unkLp = ln(unkMass)
    private val index = HashMap<String, Int>(size * 2).also { m -> words.forEachIndexed { i, w -> m[w] = i } }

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

    private class TNode(val id: Int) { val kids = TreeMap<Int, TNode>(); var word = -1 }

    init {
        val root = TNode(0)
        for ((wi, w) in words.withIndex()) {
            var n = root
            for (c in w) { val s = Sym.of(c); require(s >= 0) { "bad lexicon symbol" }; n = n.kids.getOrPut(s) { TNode(-1) } }
            n.word = wi
        }
        // number nodes breadth first so that children are consecutive
        val order = ArrayList<TNode>(); val par = ArrayList<Int>(); val eg = ArrayList<Int>()
        val ids = java.util.IdentityHashMap<TNode, Int>()
        order += root; par += -1; eg += -1; ids[root] = 0
        var q = 0
        while (q < order.size) {
            val n = order[q]
            for ((s, k) in n.kids) { ids[k] = order.size; order += k; par += q; eg += s }
            q++
        }
        nodeCount = order.size
        childStart = IntArray(nodeCount + 1); parent = IntArray(nodeCount) { par[it] }
        edge = ByteArray(nodeCount) { eg[it].toByte() }
        val cs = ArrayList<Byte>(nodeCount); val cn = IntArray(nodeCount - 1); var pos = 0
        childSym = ByteArray(nodeCount - 1)
        for ((i, n) in order.withIndex()) {
            childStart[i] = pos
            for ((s, k) in n.kids) { childSym[pos] = s.toByte(); cn[pos] = ids[k]!!; pos++ }
        }
        childStart[nodeCount] = pos
        childNode = cn
        wordOf = IntArray(nodeCount) { order[it].word }
        depth = IntArray(nodeCount); lastLetter = IntArray(nodeCount)
        lastLetter[0] = -1
        for (i in 1 until nodeCount) {
            depth[i] = depth[parent[i]] + 1
            lastLetter[i] = if (edge[i].toInt() == Sym.APOS) lastLetter[parent[i]] else edge[i].toInt()
        }
        maxLp = DoubleArray(nodeCount) { Double.NEGATIVE_INFINITY }
        for (i in nodeCount - 1 downTo 0) {
            if (wordOf[i] >= 0) maxLp[i] = maxOf(maxLp[i], lp[wordOf[i]])
            if (i > 0) maxLp[parent[i]] = maxOf(maxLp[parent[i]], maxLp[i])
        }
    }

    fun indexOf(word: String): Int = index[word] ?: -1
    operator fun contains(word: String) = index.containsKey(word)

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
