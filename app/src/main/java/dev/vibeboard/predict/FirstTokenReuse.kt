// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

/**
 * What a rebuild of a first-token index ([PredictIndexStore]) may take over from the build before it. The model's first token of "lead + word" depends on nothing but the lead, the
 * shown word and the model: a rebuild (the personal store learned a word; every five minutes at most) therefore needs the tokenizer only for the words whose shown form changed
 * and for the user's own words, not for the whole lexicon again (about 150,000 words, several seconds of the model worker's time and its lock per build). The result is the same
 * array a full build makes: an entry is reused only when its shown form is the one it was tokenized for.
 *
 * Memory: one int per lexicon word per index kept, plus the few words whose form is not the plain one (a learned capital, the automatic I); no strings are kept.
 */
internal object FirstTokenReuse {
    /** The first tokens of the lexicon part ([first], one per lexicon word) of the last build of one index, for the model of [gen]; [special]: index -> the shown form of the words that were not in their plain form. */
    class Memo(val gen: Int, val first: IntArray, val special: Map<Int, String>)

    /** The plain form of [word]: as it is, or with its first letter capitalized (what [PredictIndexStore.display] makes when no rule gives another form). */
    fun isPlain(word: String, shown: String, capitalize: Boolean): Boolean {
        if (!capitalize) return shown == word
        if (word.isEmpty()) return shown.isEmpty()
        return shown.length == word.length && shown[0] == word[0].uppercaseChar() && shown.regionMatches(1, word, 1, word.length - 1)
    }

    /**
     * Fills [first] (size = [shown] size) with what [memo] can give and returns the indexes that still need the tokenizer, ascending. Entries from [lexSize] on (the user's words)
     * are never taken over. [memo] null, of another model, or for another lexicon size: everything is needed.
     */
    fun plan(words: Array<String>, lexSize: Int, shown: List<String>, capitalize: Boolean, memo: Memo?, gen: Int, first: IntArray): IntArray {
        val usable = memo != null && memo.gen == gen && memo.first.size == lexSize && lexSize <= words.size
        val need = IntArray(shown.size)
        var n = 0
        for (i in shown.indices) {
            if (usable && i < lexSize) {
                val plain = isPlain(words[i], shown[i], capitalize)
                val was = memo!!.special[i]
                // -1 is "no token" (also what an unloaded model answers): never taken over, so a build made while the model was away is repaired by the next one
                if (memo.first[i] >= 0 && (plain && was == null || !plain && was == shown[i])) { first[i] = memo.first[i]; continue }
            }
            need[n++] = i
        }
        return need.copyOf(n)
    }

    /** The memo of a finished build: [first] holds the tokens of every entry of [shown]. */
    fun memoOf(words: Array<String>, lexSize: Int, shown: List<String>, capitalize: Boolean, gen: Int, first: IntArray): Memo {
        val special = HashMap<Int, String>()
        for (i in 0 until lexSize) if (!isPlain(words[i], shown[i], capitalize)) special[i] = shown[i]
        return Memo(gen, first.copyOfRange(0, lexSize), special)
    }
}
