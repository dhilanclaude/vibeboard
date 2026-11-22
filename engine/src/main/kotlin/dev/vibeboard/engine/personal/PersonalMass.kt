// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import dev.vibeboard.engine.decode.IntList
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.SubtreeMass
import kotlin.math.exp
import kotlin.math.max

/**
 * The key prior's subtree sums ([SubtreeMass]) under the personal weight: the background's sums ([base]), with the words the user continued the
 * context with ([PersonalLm.continuations], the store's pair and triple followers) moved from their background probability to their personally
 * weighted one ([PersonalLm.scoreQuiet]). Words of the store that the lexicon lacks are in the user-word trie, which the prior reads with their
 * stored frequencies. With the store off, empty or busy this is [base] exactly. One instance per thread.
 */
class PersonalMass(private val base: SubtreeMass, private val plm: PersonalLm, private val lex: Lexicon, private val maxWords: Int = 64, private val refWords: Int = 100) : SubtreeMass {
    private val extra = DoubleArray(lex.nodeCount)
    private val touched = IntList()
    private val wordDelta = HashMap<Int, Double>()
    private var prepared: List<String>? = null
    private val reference: List<String> by lazy { (0 until lex.size).sortedByDescending { lex.counts[it] }.take(refWords).map { lex.words[it] } }
    private val nodeOfWord: IntArray by lazy { IntArray(lex.size).also { a -> for (n in 0 until lex.nodeCount) if (lex.wordOf[n] >= 0) a[lex.wordOf[n]] = n } }

    override fun prepare(context: List<String>) {
        base.prepare(context)
        if (context == prepared) return
        for (i in 0 until touched.n) extra[touched.a[i]] = 0.0
        touched.clear(); wordDelta.clear()
        prepared = ArrayList(context)
        val cont = plm.continuations(context, maxWords).filter { lex.indexOf(it) >= 0 }
        if (cont.isEmpty()) return
        // the personal weights are relative to the candidates of one call (their background mass is kept): the continuations are weighed among the
        // most frequent words, as the decoder weighs them among its candidates
        val cands = (cont + reference).distinct()
        val sb = plm.base.score(context, cands)
        val sp = plm.scoreQuiet(context, cands)
        for (i in cands.indices) {
            val d = exp(sp[i]) - exp(sb[i])
            if (d == 0.0 || !d.isFinite()) continue
            var node = nodeOfWord[lex.indexOf(cands[i])]
            wordDelta[node] = d
            while (node >= 0) { if (extra[node] == 0.0) touched.add(node); extra[node] += d; node = if (node == 0) -1 else lex.parent[node] }
        }
    }

    override fun mass(node: Int): Double = max(0.0, base.mass(node) + extra[node])
    override fun word(node: Int): Double = max(0.0, base.word(node) + (wordDelta[node] ?: 0.0))
    override fun unknownPrefixLog(prefix: String): Double = base.unknownPrefixLog(prefix)
}
