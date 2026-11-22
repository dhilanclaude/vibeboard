// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.engine.decode.Lexicon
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

    /**
     * Spellings of contractions without the apostrophe, which the dictionary may list as words of their own ("im", "dont", "thats"): the decoder must not
     * let the typo win because it is also an entry. Where the apostrophe form is in the dictionary the typo form is dropped; where it is not, it is added with
     * the typo's frequency. Real words that are also contractions without the apostrophe (its, ill, id, well, were, hell) are not in the table and stay.
     */
    private val CONTRACTIONS = listOf("im" to "i'm", "dont" to "don't", "thats" to "that's", "whats" to "what's", "isnt" to "isn't", "wasnt" to "wasn't", "didnt" to "didn't",
        "doesnt" to "doesn't", "couldnt" to "couldn't", "wouldnt" to "wouldn't", "shouldnt" to "shouldn't", "youre" to "you're", "theyre" to "they're", "ive" to "i've",
        "havent" to "haven't", "arent" to "aren't", "werent" to "weren't", "hasnt" to "hasn't", "hadnt" to "hadn't", "theyve" to "they've", "youve" to "you've",
        "weve" to "we've", "youll" to "you'll", "theyll" to "they'll", "wouldve" to "would've", "couldve" to "could've", "shouldve" to "should've",
        "cant" to "can't", "wont" to "won't")

    private val shape = Regex("^[a-z]+('[a-z]+)?$")

    /** The decoder's form of a dictionary word: lower case, curly apostrophe straightened; null if it is not a-z with at most one inner apostrophe, is too long, or a single letter other than a / i. */
    fun accept(word: String): String? {
        val w = word.lowercase().replace('’', '\'')
        if (w.length > MAX_LETTERS || !shape.matches(w)) return null
        if (w.length == 1 && w != "a" && w != "i") return null
        return w
    }

    /** One entry per accepted word (the highest frequency of its case variants), most frequent first, at most [MAX_WORDS]. */
    fun merge(main: Iterable<Pair<String, Int>>, personal: Iterable<Pair<String, Int>> = emptyList()): List<Pair<String, Int>> {
        val best = HashMap<String, Int>(main.count() * 2)
        for ((w, f) in main) { val a = accept(w) ?: continue; val ff = f.coerceIn(0, 255); if (ff > (best[a] ?: -1)) best[a] = ff }
        for ((w, f) in personal) { val a = accept(w) ?: continue; val ff = maxOf(f.coerceIn(0, 255), PERSONAL_MIN_F); if (ff > (best[a] ?: -1)) best[a] = ff }
        for ((typo, apos) in CONTRACTIONS) {
            val ft = best[typo] ?: continue
            best.remove(typo)
            best[apos] = maxOf(best[apos] ?: 0, ft)
        }
        return best.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.length }.thenBy { it.key })
            .take(MAX_WORDS).map { it.key to it.value }
    }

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
        DataOutputStream(tmp.outputStream().buffered()).use { o ->
            o.writeInt(MAGIC); o.writeInt(VERSION); o.writeUTF(key); o.writeInt(entries.size)
            for ((w, f) in entries) { o.writeUTF(w); o.writeByte(f) }
        }
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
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
