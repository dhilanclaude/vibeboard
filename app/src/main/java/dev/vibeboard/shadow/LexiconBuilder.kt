// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.PhoneLexicon
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.exp

/**
 * Builds the shadow decoder's lexicon from the words of the keyboard's dictionaries. A source word is a string with the dictionary's own
 * frequency on its 0..255 scale. No word list is part of the program: the words come from the dictionaries at run time and the main
 * dictionary's words are cached in app-private storage ([LexiconCache]).
 */
object LexiconBuilder {
    /** the trie holds at most this many words: about 35 bytes per node and 2.3 nodes per word, plus the strings (see the unit test for a measurement) */
    const val MAX_WORDS = 150_000
    /** the decoder's touch buffer */
    const val MAX_LETTERS = 24
    /**
     * Dictionary frequency to count: count = 1e9 * exp(SLOPE * (f - 255)). The dictionary's scale is logarithmic (255 the most frequent word); this
     * slope puts the least frequent words about 1e-6 below the most frequent ones, which is the span of word frequencies in ordinary text.
     * The real slope is not known; the offline analysis varies alpha and the margin, which absorb a wrong one in part.
     */
    const val SLOPE = dev.vibeboard.engine.decode.UserWords.SLOPE
    /** a word the user added to the personal dictionary is at least this frequent: they put it there on purpose */
    const val PERSONAL_MIN_F = 100

    /** see [dev.vibeboard.engine.decode.PhoneLexicon]: the rules are shared with the evaluation tools */
    fun accept(word: String): String? = PhoneLexicon.accept(word)

    /** Whether a raw dictionary word is read at all: a lexicon word ([accept]) or a hyphenated word (engine Compounds.accept, docs section "Hyphens"; [merge] drops it, Compounds.collect takes it) */
    fun keepsRaw(word: String): Boolean = accept(word) != null || dev.vibeboard.engine.decode.Compounds.accept(word) != null

    /** The hyphenated words of raw dictionary words as the phone keeps them (cache) and the decoder uses them */
    fun hyphenated(raw: Iterable<Pair<String, Int>>): List<Pair<String, Int>> = dev.vibeboard.engine.decode.Compounds.collect(raw.filter { keepsRaw(it.first) })

    /** One entry per accepted word (the highest frequency of its case variants, acronym-only entries and chat abbreviations as [PhoneLexicon] says), most frequent first, at most [MAX_WORDS]. [main] may be raw dictionary words. */
    fun merge(main: Iterable<Pair<String, Int>>, personal: Iterable<Pair<String, Int>> = emptyList()): List<Pair<String, Int>> = PhoneLexicon.merge(main, personal)

    fun toLexicon(entries: List<Pair<String, Int>>): Lexicon =
        Lexicon(Array(entries.size) { entries[it].first }, LongArray(entries.size) { countOf(entries[it].second) })

    /** Changes when a set of words (the personal dictionary) changes: count and an order-independent hash. */
    fun fingerprint(words: List<Pair<String, Int>>): Long = words.size * 31L + words.sumOf { (it.first.hashCode().toLong() * 17L) xor it.second.toLong() }

    fun countOf(f: Int): Long = dev.vibeboard.engine.decode.UserWords.countOf(f)
}

/** The main dictionary's accepted words with their frequencies, on disk next to the app's files, valid for one dictionary identity. */
object LexiconCache {
    private const val MAGIC = 0x56424C58 // VBLX
    private const val VERSION = 1

    /** [key] identifies the dictionary (file, id, version, size) and the format of the cache; the cache is ignored when it differs. */
    fun write(file: File, key: String, entries: List<Pair<String, Int>>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        try {
            DataOutputStream(tmp.outputStream().buffered()).use { o ->
                o.writeInt(MAGIC); o.writeInt(VERSION); o.writeUTF(key); o.writeInt(entries.size)
                for ((w, f) in entries) { o.writeUTF(w); o.writeByte(f) }
            }
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        } finally {
            try { tmp.delete() } catch (_: Exception) {}   // nothing is left when the write threw; after the rename there is nothing to delete
        }
    }

    fun read(file: File, key: String): List<Pair<String, Int>>? {
        if (!file.isFile) return null
        return try {
            DataInputStream(file.inputStream().buffered()).use { i ->
                if (i.readInt() != MAGIC || i.readInt() != VERSION || i.readUTF() != key) return null
                val n = i.readInt()
                if (n < 0 || n > 4 * LexiconBuilder.MAX_WORDS) return null
                val out = ArrayList<Pair<String, Int>>(n)
                repeat(n) { out.add(i.readUTF() to (i.readUnsignedByte())) }
                out
            }
        } catch (_: Throwable) { null }
    }
}
