// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A compact set of words with no false negatives and a small, known share of false positives (a Bloom filter): the second, large vocabulary of the
 * run-together rule (docs/engine-decoder.md section "A second, large dictionary for the run-together rule"). It holds joined strings that the word
 * list knows (compounds, brands, jargon), so that "upvote" is not split into "up vote" although the keyboard's own lexicon lacks it.
 * Words are matched in lower case; the file is 12 bytes of header and the bits: magic "VBBF", format 1, hash count, bit count, word count.
 */
class BloomSet private constructor(private val bits: ByteArray, private val nbits: Long, private val k: Int, val count: Int) {
    val sizeBytes: Int get() = HEADER + bits.size

    fun contains(word: String): Boolean {
        val h1 = hash(word.lowercase())   // as build() does: String.lowercase() is not the char-wise lowercase (final sigma, dotted I)
        val h2 = mix(h1) or 1L
        for (i in 0 until k) {
            val b = Math.floorMod(h1 + i * h2, nbits)
            if (bits[(b ushr 3).toInt()].toInt() and (1 shl (b and 7).toInt()) == 0) return false
        }
        return true
    }

    fun toBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { d -> d.writeInt(MAGIC); d.writeByte(1); d.writeByte(k); d.writeShort(0); d.writeInt(nbits.toInt()); d.writeInt(count); d.write(bits) }
        return out.toByteArray()
    }

    companion object {
        const val MAGIC = 0x56424246   // "VBBF"
        private const val HEADER = 16

        /** FNV-1a over the lower-case characters, 64 bits */
        private fun hash(w: String): Long {
            var h = -0x340d631b7bdddcdbL   // 14695981039346656037
            for (c in w) { h = h xor c.lowercaseChar().code.toLong(); h *= 0x100000001b3L }
            return h
        }
        private fun mix(x: Long): Long {   // splitmix64 finalizer
            var z = x + -0x61c8864680b583ebL
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }

        /** a set of [words] with about [bitsPerWord] bits for each (9.6 bits: 1 % of strings that are not in it are taken for members; 11.5: 0.3 %) */
        fun build(words: Collection<String>, bitsPerWord: Double = 9.6): BloomSet {
            val distinct = words.map { it.lowercase() }.toHashSet()
            val nbits = max(64L, ceil(distinct.size * bitsPerWord / 8.0).toLong() * 8)
            val k = max(1, (bitsPerWord * ln(2.0)).roundToInt())
            val bits = ByteArray((nbits / 8).toInt())
            val set = BloomSet(bits, nbits, k, distinct.size)
            for (w in distinct) {
                val h1 = hash(w); val h2 = mix(h1) or 1L
                for (i in 0 until k) { val b = Math.floorMod(h1 + i * h2, nbits); bits[(b ushr 3).toInt()] = (bits[(b ushr 3).toInt()].toInt() or (1 shl (b and 7).toInt())).toByte() }
            }
            return set
        }

        fun read(bytes: ByteArray): BloomSet = read(bytes.inputStream())

        fun read(input: InputStream): BloomSet {
            val d = DataInputStream(input)
            require(d.readInt() == MAGIC) { "not a word set" }
            require(d.readByte().toInt() == 1) { "unknown format" }
            val k = d.readByte().toInt(); d.readShort()
            val nbits = d.readInt().toLong(); val count = d.readInt()
            require(nbits >= 64 && nbits % 8 == 0L && k in 1..32 && nbits / 8 <= Int.MAX_VALUE) { "damaged word set" }   // a zero bit count would divide by zero in contains()
            val bits = ByteArray((nbits / 8).toInt()); d.readFully(bits)
            return BloomSet(bits, nbits, k, count)
        }
    }
}

/**
 * The second vocabulary the live decoder consults (set by the app from its asset; null: none, the run-together rule behaves as without it). One reference, read on the
 * decoder's thread: [contains] is false while nothing is loaded.
 */
object SplitVocab {
    @Volatile @JvmStatic var set: BloomSet? = null
    @JvmStatic fun contains(word: String): Boolean = set?.contains(word) ?: false
}
