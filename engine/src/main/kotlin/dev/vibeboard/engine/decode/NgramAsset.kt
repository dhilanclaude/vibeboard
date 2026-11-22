// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * A bundled background n-gram: word-pair and word-triple counts of a public corpus, in one compact little-endian file (format 1).
 *
 *     header (32 bytes): "VBNG", version u8, order u8 (2 or 3), 2 bytes 0, V u32 (words incl. id 0 = unknown), D f32 (absolute discount),
 *                        wordsBytes u32, nBigrams u32, nTrigramContexts u32, nTrigrams u32
 *     words        ids 1..V-1 by descending corpus frequency: length u8 + UTF-8 bytes (lower case, a-z and apostrophe)
 *     bigram rows  V+1 rows (ids 0..V-1, then the sentence start V): first entry u32, context total u32, distinct followers u16
 *     bigram entries   follower id u16, quantised count u8, sorted by follower within a row
 *     trigram rows (w1 u16, w2 u16, first entry u32, context total u32, distinct followers u16), sorted by (w1, w2)
 *     trigram entries  as the bigram entries
 *
 * Counts are quantised on a logarithmic scale (7.5 % steps: q = 1 + round(ln c / ln 1.075)); context totals and the numbers of distinct followers are
 * those of the full corpus, so that pruned entries still leave the right back-off weight. Words are matched to a lexicon by string ([AssetLm]).
 * Nothing in here depends on Android; reading is one pass over the bytes, lookups are binary searches in the byte array.
 */
class NgramAsset private constructor(private val buf: ByteBuffer, val order: Int, val vocab: Int, val discount: Double,
                                     private val wordsBytes: Int, private val nBi: Int, private val nTriRows: Int, private val nTri: Int) {
    private val biRowsAt = HEADER + wordsBytes
    private val biAt = biRowsAt + (vocab + 1) * BI_ROW
    private val triRowsAt = biAt + nBi * ENTRY
    private val triAt = triRowsAt + nTriRows * TRI_ROW
    val sizeBytes get() = buf.capacity()
    val bigrams get() = nBi
    val trigrams get() = nTri
    /** the sentence start as a context id */
    val bos get() = vocab

    /** The words of ids 1..vocab-1, in id order (id 0 is the unknown word). */
    fun words(): List<String> {
        val out = ArrayList<String>(vocab)
        var p = HEADER
        val bytes = ByteArray(255)
        for (i in 1 until vocab) {
            val n = buf.get(p).toInt() and 0xff; p++
            for (k in 0 until n) bytes[k] = buf.get(p + k)
            out.add(String(bytes, 0, n, Charsets.UTF_8)); p += n
        }
        return out
    }

    private fun u16(at: Int) = buf.getShort(at).toInt() and 0xffff
    private fun u32(at: Int) = buf.getInt(at).toLong() and 0xffffffffL

    class Counts(var total: Long = 0, var distinct: Int = 0, var count: Long = 0, var found: Boolean = false)

    /** Context totals of [w1] and the count of (w1, w2); [w1] may be [bos]. */
    fun bigram(w1: Int, w2: Int, out: Counts) {
        val row = biRowsAt + w1 * BI_ROW
        out.total = u32(row + 4); out.distinct = u16(row + 8); out.found = out.total > 0
        val a = u32(row).toInt(); val b = if (w1 == vocab) nBi else u32(row + BI_ROW).toInt()
        out.count = find(biAt, a, b, w2)
    }

    /** Context totals of (w1, w2) and the count of (w1, w2, w3); no row (an unseen pair): found false. */
    fun trigram(w1: Int, w2: Int, w3: Int, out: Counts) {
        out.total = 0; out.distinct = 0; out.count = 0; out.found = false
        if (order < 3) return
        var lo = 0; var hi = nTriRows - 1
        val key = (w1 shl 16) or w2
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val at = triRowsAt + mid * TRI_ROW
            val k = (u16(at) shl 16) or u16(at + 2)
            if (k == key) {
                out.total = u32(at + 8); out.distinct = u16(at + 12); out.found = true
                val a = u32(at + 4).toInt(); val b = if (mid == nTriRows - 1) nTri else u32(at + TRI_ROW + 4).toInt()
                out.count = find(triAt, a, b, w3)
                return
            }
            if (k < key) lo = mid + 1 else hi = mid - 1
        }
    }

    /** Every follower of [w1] with its count ([visit] gets id, count); [out] gets the row's totals (found false: no row). */
    fun forEachBigram(w1: Int, out: Counts, visit: (Int, Long) -> Unit) {
        val row = biRowsAt + w1 * BI_ROW
        out.total = u32(row + 4); out.distinct = u16(row + 8); out.found = out.total > 0; out.count = 0
        forEachBigramFollower(w1, visit)
    }

    /** Every follower of the pair (w1, w2) with its count; [out] gets the row's totals (found false: an unseen pair, nothing visited). */
    fun forEachTrigram(w1: Int, w2: Int, out: Counts, visit: (Int, Long) -> Unit) {
        trigram(w1, w2, 0, out)
        out.count = 0
        if (out.found) forEachTrigramFollower(w1, w2, visit)
    }

    /**
     * The words seen after [w1] (a word id or [bos]): [sink] gets (follower id, count) for each entry of the bigram row. Ids are those of [words] plus one
     * (id 0 is the unknown word). For the predictions: which words are worth scoring after the previous word.
     */
    fun forEachBigramFollower(w1: Int, sink: (Int, Long) -> Unit) {
        if (w1 < 0 || w1 > vocab) return
        val row = biRowsAt + w1 * BI_ROW
        val a = u32(row).toInt(); val b = if (w1 == vocab) nBi else u32(row + BI_ROW).toInt()
        for (i in a until b) { val at = biAt + i * ENTRY; sink(u16(at), dequant(buf.get(at + 2).toInt() and 0xff)) }
    }

    /** Same for the pair ([w1], [w2]): the entries of its trigram row, nothing if the pair was not kept. */
    fun forEachTrigramFollower(w1: Int, w2: Int, sink: (Int, Long) -> Unit) {
        if (order < 3) return
        var lo = 0; var hi = nTriRows - 1
        val key = (w1 shl 16) or w2
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val at = triRowsAt + mid * TRI_ROW
            val k = (u16(at) shl 16) or u16(at + 2)
            if (k == key) {
                val a = u32(at + 4).toInt(); val b = if (mid == nTriRows - 1) nTri else u32(at + TRI_ROW + 4).toInt()
                for (i in a until b) { val e = triAt + i * ENTRY; sink(u16(e), dequant(buf.get(e + 2).toInt() and 0xff)) }
                return
            }
            if (k < key) lo = mid + 1 else hi = mid - 1
        }
    }

    private fun find(base: Int, from: Int, to: Int, id: Int): Long {
        var lo = from; var hi = to - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val at = base + mid * ENTRY
            val w = u16(at)
            if (w == id) return dequant(buf.get(at + 2).toInt() and 0xff)
            if (w < id) lo = mid + 1 else hi = mid - 1
        }
        return 0
    }

    companion object {
        const val HEADER = 32
        private const val BI_ROW = 10
        private const val TRI_ROW = 14
        private const val ENTRY = 3
        const val VERSION = 1
        private const val STEP = 0.07232066157962613      // ln 1.075
        fun quant(c: Long): Int = (1 + Math.round(ln(max(1.0, c.toDouble())) / STEP)).toInt().coerceIn(1, 255)
        fun dequant(q: Int): Long = if (q <= 0) 0 else Math.round(exp((q - 1) * STEP))

        /** Parses [bytes]; IllegalArgumentException for anything that is not a valid asset (the caller falls back to the unigram model). */
        fun read(bytes: ByteArray): NgramAsset {
            require(bytes.size >= HEADER) { "short" }
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(b.getInt(0) == 0x474E4256) { "not an n-gram asset" }      // "VBNG" little endian
            require(b.get(4).toInt() == VERSION) { "unsupported version" }
            val order = b.get(5).toInt(); require(order in 2..3) { "order" }
            val v = b.getInt(8); require(v in 2..65534) { "vocabulary" }
            val d = b.getFloat(12).toDouble()
            val wb = b.getInt(16); val nBi = b.getInt(20); val nTr = b.getInt(24); val nT = b.getInt(28)
            require(wb >= 0 && nBi >= 0 && nTr >= 0 && nT >= 0) { "counts" }
            val total = HEADER.toLong() + wb + (v + 1L) * BI_ROW + nBi.toLong() * ENTRY + nTr.toLong() * TRI_ROW + nT.toLong() * ENTRY
            require(total == bytes.size.toLong()) { "size" }
            return NgramAsset(b, order, v, d, wb, nBi, nTr, nT)
        }

        fun read(stream: InputStream): NgramAsset = read(stream.readBytes())

        /** Writes an asset: [words] are the vocabulary of ids 1..; the maps are keyed as the builder counted them. */
        fun write(out: java.io.OutputStream, order: Int, words: List<String>, discount: Float,
                  biRows: List<LongArray>, biEntries: List<IntArray>, triKeys: IntArray, triRows: List<LongArray>, triEntries: List<IntArray>) {
            val v = words.size + 1
            val wordsBlock = java.io.ByteArrayOutputStream()
            for (w in words) { val u = w.toByteArray(Charsets.UTF_8); wordsBlock.write(u.size); wordsBlock.write(u) }
            val nBi = biEntries.sumOf { it.size / 2 }; val nT = triEntries.sumOf { it.size / 2 }
            val bb = ByteBuffer.allocate(HEADER + wordsBlock.size() + (v + 1) * BI_ROW + nBi * ENTRY + triRows.size * TRI_ROW + nT * ENTRY).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(0x474E4256); bb.put(VERSION.toByte()); bb.put(order.toByte()); bb.putShort(0); bb.putInt(v); bb.putFloat(discount)
            bb.putInt(wordsBlock.size()); bb.putInt(nBi); bb.putInt(triRows.size); bb.putInt(nT)
            bb.put(wordsBlock.toByteArray())
            var off = 0
            for (i in 0..v) {   // rows of ids 0..v-1 and the sentence start (index v)
                val row = biRows[i]                    // total, distinct
                bb.putInt(off); bb.putInt(row[0].toInt()); bb.putShort(row[1].toInt().toShort())
                off += biEntries[i].size / 2
            }
            for (e in biEntries) { var k = 0; while (k < e.size) { bb.putShort(e[k].toShort()); bb.put(quant(e[k + 1].toLong()).toByte()); k += 2 } }
            off = 0
            for ((i, row) in triRows.withIndex()) {
                bb.putShort((triKeys[i] ushr 16).toShort()); bb.putShort((triKeys[i] and 0xffff).toShort())
                bb.putInt(off); bb.putInt(row[0].toInt()); bb.putShort(row[1].toInt().toShort())
                off += triEntries[i].size / 2
            }
            for (e in triEntries) { var k = 0; while (k < e.size) { bb.putShort(e[k].toShort()); bb.put(quant(e[k + 1].toLong()).toByte()); k += 2 } }
            out.write(bb.array()); out.flush()
        }
    }
}

/**
 * The asset as a language model over a lexicon: interpolated absolute discounting (trigram, bigram) backing off to the lexicon's unigram, the
 * same estimator as [dev.vibeboard.engine.decode.UnigramLm]'s siblings in the offline evaluation. Words are matched by string: a lexicon word the
 * asset has no counts for backs off to the unigram only; a string that is not in the lexicon is the unknown word (id 0) times the character model.
 * [context]: the previous words, lower case, oldest first, at most the last two used; an empty list is a sentence start. One instance per thread.
 */
class AssetLm(private val asset: NgramAsset, private val lex: Lexicon, private val chars: CharModel) : LanguageModel {
    override val name = "ngram-asset"
    /** lexicon word index to asset id; -1 where the asset has no counts for the word */
    private val idOfLex = IntArray(lex.size) { -1 }
    private val c1 = NgramAsset.Counts(); private val c2 = NgramAsset.Counts()
    /**
     * The corpus' unknown word is a CLASS: every token outside the asset's vocabulary, which includes the lexicon's rarer words as well as strings
     * that are in no lexicon. Its mass is shared among its members by the lexicon's own unigram: a rare lexicon word gets its unigram share of the
     * class, a string outside the lexicon the unknown-word mass pi times its character probability; [classMass] = pi + the unigram mass of the lexicon
     * words outside the vocabulary. (Giving the whole class mass to out-of-lexicon strings, and only the back-off weight to the rare lexicon words,
     * made a rare right word less likely than the misspelling of it in any context.)
     */
    private val classMass: Double

    init {
        for ((i, w) in asset.words().withIndex()) { val li = lex.indexOf(w); if (li >= 0) idOfLex[li] = i + 1 }
        var m = exp(lex.unkLp)
        for (li in 0 until lex.size) if (idOfLex[li] < 0) m += exp(lex.lp[li])
        classMass = m
    }

    /** asset id of a context word: its id, 0 for a word outside the lexicon (unknown), -1 for a lexicon word without counts */
    private fun idOf(w: String): Int { val li = lex.indexOf(w); return if (li < 0) 0 else idOfLex[li] }


    private fun p(a: Int, b: Int, c: Int, pu: Double): Double {
        val d = asset.discount
        var p2 = pu
        if (b >= 0) {
            asset.bigram(b, c.coerceAtLeast(0), c1)
            if (c1.found) {
                val cnt = if (c < 0) 0L else c1.count
                p2 = max(cnt - d, 0.0) / c1.total + d * c1.distinct / c1.total * pu
            }
        }
        if (asset.order >= 3 && a >= 0 && b >= 0) {
            asset.trigram(a, b, c.coerceAtLeast(0), c2)
            if (c2.found) {
                val cnt = if (c < 0) 0L else c2.count
                return max(cnt - d, 0.0) / c2.total + d * c2.distinct / c2.total * p2
            }
        }
        return p2
    }

    override fun score(context: List<String>, candidates: List<String>): DoubleArray {
        val n = context.size
        val b = if (n >= 1) idOf(context[n - 1]) else asset.bos
        val a = if (n >= 2) idOf(context[n - 2]) else asset.bos
        return DoubleArray(candidates.size) {
            val w = candidates[it]
            val li = lex.indexOf(w)
            if (li >= 0 && idOfLex[li] > 0) ln(p(a, b, idOfLex[li], exp(lex.lp[li])))
            else {   // a member of the unknown class: the class' probability in this context times the member's share
                val cls = ln(p(a, b, 0, classMass))
                if (li < 0) cls + ln(exp(lex.unkLp) / classMass) + chars.logProb(w) else cls + lex.lp[li] - ln(classMass)
            }
        }
    }

    // unigram mass of the subtree of each trie node: words with asset counts, and the members of the unknown class (see [classMass])
    private val uIn: DoubleArray by lazy { subtreeSums { li -> idOfLex[li] > 0 } }
    private val uOut: DoubleArray by lazy { subtreeSums { li -> idOfLex[li] <= 0 } }
    private val nodeOfWord: IntArray by lazy { IntArray(lex.size).also { a -> for (n in 0 until lex.nodeCount) if (lex.wordOf[n] >= 0) a[lex.wordOf[n]] = n } }
    private val lexOfId: IntArray by lazy { IntArray(asset.vocab) { -1 }.also { a -> for (li in 0 until lex.size) if (idOfLex[li] > 0) a[idOfLex[li]] = li } }

    private fun subtreeSums(take: (Int) -> Boolean): DoubleArray {
        val s = DoubleArray(lex.nodeCount)
        for (k in lex.nodeCount - 1 downTo 0) {
            val w = lex.wordOf[k]
            if (w >= 0 && take(w)) s[k] += exp(lex.lp[w])
            if (k > 0) s[lex.parent[k]] += s[k]
        }
        return s
    }

    /**
     * The model's probability summed over the lexicon words below each trie node, in one context: exact for this estimator, because interpolated
     * absolute discounting is a discounted part (nonzero only for the context's followers, a few thousand at most) plus back-off weights times the
     * unigram, whose subtree sums are fixed. [SubtreeMass.prepare] costs one pass over the followers of the context; the lookups are O(1). One instance per thread.
     */
    fun subtreeMass(): SubtreeMass = AssetMass()

    private inner class AssetMass : SubtreeMass {
        private val extra = DoubleArray(lex.nodeCount)
        private val touched = IntList()
        private val wordExtra = HashMap<Int, Double>()
        private var g = 1.0          // multiplier of the unigram for words with counts
        private var rCls = 1.0       // probability of the unknown class divided by its unigram mass
        private var prepared: List<String>? = null
        private val cb = NgramAsset.Counts(); private val ct = NgramAsset.Counts()

        override fun prepare(context: List<String>) {
            if (context == prepared) return
            for (i in 0 until touched.n) extra[touched.a[i]] = 0.0
            touched.clear(); wordExtra.clear()
            val n = context.size
            val b = if (n >= 1) idOf(context[n - 1]) else asset.bos
            val a = if (n >= 2) idOf(context[n - 2]) else asset.bos
            val d = asset.discount
            val dis = HashMap<Int, Double>()      // asset id -> discounted part
            var g2 = 1.0; var g3 = 1.0
            if (b >= 0) {
                asset.forEachBigram(b, cb) { id, c -> if (c > d) dis[id] = (c - d) / cb.total.toDouble() }
                if (cb.found) g2 = d * cb.distinct / cb.total else dis.clear()
            }
            if (asset.order >= 3 && a >= 0 && b >= 0) {
                val three = HashMap<Int, Double>()
                asset.forEachTrigram(a, b, ct) { id, c -> if (c > d) three[id] = (c - d) / ct.total.toDouble() }
                if (ct.found) {
                    g3 = d * ct.distinct / ct.total
                    for (e in dis.entries) e.setValue(e.value * g3)
                    for ((id, v) in three) dis[id] = (dis[id] ?: 0.0) + v
                }
            }
            g = g3 * g2
            rCls = ((dis[0] ?: 0.0) + g * classMass) / classMass
            for ((id, v) in dis) {
                if (id <= 0 || id >= lexOfId.size) continue
                val li = lexOfId[id]; if (li < 0) continue
                wordExtra[li] = v
                var node = nodeOfWord[li]
                while (node >= 0) { if (extra[node] == 0.0) touched.add(node); extra[node] += v; node = if (node == 0) -1 else lex.parent[node] }
            }
            prepared = ArrayList(context)
        }

        override fun mass(node: Int): Double = extra[node] + g * uIn[node] + rCls * uOut[node]
        override fun word(node: Int): Double {
            val li = lex.wordOf[node]
            if (li < 0) return 0.0
            return if (idOfLex[li] > 0) (wordExtra[li] ?: 0.0) + g * exp(lex.lp[li]) else rCls * exp(lex.lp[li])
        }
        override fun unknownPrefixLog(prefix: String): Double = ln(rCls * exp(lex.unkLp)) + chars.prefixLogProb(prefix)
    }
}

/** Builds a small asset from counts given by word (for tests and tools; the corpus builder in :engine-eval has its own streaming path). "<s>" is the sentence start, "<unk>" the unknown word. */
object NgramAssetFromCounts {
    fun build(words: List<String>, bigrams: Map<Pair<String, String>, Int>, trigrams: Map<Triple<String, String, String>, Int> = emptyMap(), discount: Float = 0.75f): ByteArray {
        val v = words.size + 1
        val id = HashMap<String, Int>(); id["<unk>"] = 0; words.forEachIndexed { i, w -> id[w] = i + 1 }; id["<s>"] = v
        val biBy = Array(v + 1) { java.util.TreeMap<Int, Int>() }
        for ((k, n) in bigrams) biBy[id[k.first]!!][id[k.second]!!] = n
        val biRows = ArrayList<LongArray>(); val biEntries = ArrayList<IntArray>()
        for (c in 0..v) { val m = biBy[c]; biRows.add(longArrayOf(m.values.sum().toLong(), m.size.toLong())); biEntries.add(m.entries.flatMap { listOf(it.key, it.value) }.toIntArray()) }
        val triBy = java.util.TreeMap<Int, java.util.TreeMap<Int, Int>>()
        for ((k, n) in trigrams) triBy.getOrPut((id[k.first]!! shl 16) or id[k.second]!!) { java.util.TreeMap() }[id[k.third]!!] = n
        val keys = triBy.keys.toIntArray()
        val triRows = triBy.values.map { longArrayOf(it.values.sum().toLong(), it.size.toLong()) }
        val triEntries = triBy.values.map { m -> m.entries.flatMap { listOf(it.key, it.value) }.toIntArray() }
        val out = java.io.ByteArrayOutputStream()
        NgramAsset.write(out, if (trigrams.isEmpty()) 2 else 3, words, discount, biRows, biEntries, keys, triRows, triEntries)
        return out.toByteArray()
    }
}
