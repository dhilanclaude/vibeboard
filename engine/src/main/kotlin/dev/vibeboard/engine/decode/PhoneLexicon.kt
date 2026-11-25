// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * The rules that turn the words of the keyboard's main dictionary (raw words, any case, with the dictionary's own frequency 0..255) into the decoder's
 * lexicon: lower case, a-z with at most one inner apostrophe, one entry per word. Pure code, shared by the keyboard ([dev.vibeboard.shadow.LexiconBuilder])
 * and by the evaluation tools, so that the measurements use the lexicon the phone builds.
 *
 * Two rules look at the written form of an entry, which the lower-casing used to throw away:
 *  - **Acronym-only entries.** The dictionary lists many strings only in capitals ("IFK", "IDL", "NASA": 2,100 of its 158,000 lower-case keys, 1,950 of them
 *    of at most four letters). A token typed in lower case is not that spelling of the acronym, and the dictionary's frequency for it is that of the capitalized
 *    form. Such an entry keeps only a share of its frequency: [ACRONYM_PENALTY] steps of the dictionary's logarithmic scale, at [UserWords.SLOPE] per step about
 *    3 nats (a factor 20). Capitalized-only entries (names) are not changed.
 *  - **Chat abbreviations** ([CHAT_WORDS]): words that people type in lower case in messages and that the dictionary lacks, or lists only as an acronym
 *    ("idk", "tbh", "lol", "btw"). They are lexicon words with the listed frequency, if the dictionary's is lower.
 */
object PhoneLexicon {
    const val MAX_WORDS = 150_000
    const val MAX_LETTERS = 24
    /** a word the user added to the personal dictionary is at least this frequent: they put it there on purpose */
    const val PERSONAL_MIN_F = 100
    /** steps of the dictionary's scale taken off an entry that exists only in capitals: ln(20) / 0.055 = 54 */
    const val ACRONYM_PENALTY = 54

    /** Spellings of contractions without the apostrophe, which the dictionary may list as words of their own; see LexiconBuilder. */
    val CONTRACTIONS = listOf("im" to "i'm", "dont" to "don't", "thats" to "that's", "whats" to "what's", "isnt" to "isn't", "wasnt" to "wasn't", "didnt" to "didn't",
        "doesnt" to "doesn't", "couldnt" to "couldn't", "wouldnt" to "wouldn't", "shouldnt" to "shouldn't", "youre" to "you're", "theyre" to "they're", "ive" to "i've",
        "havent" to "haven't", "arent" to "aren't", "werent" to "weren't", "hasnt" to "hasn't", "hadnt" to "hadn't", "theyve" to "they've", "youve" to "you've",
        "weve" to "we've", "youll" to "you'll", "theyll" to "they'll", "wouldve" to "would've", "couldve" to "could've", "shouldve" to "should've",
        "cant" to "can't", "wont" to "won't")

    /**
     * Chat abbreviations with a frequency on the dictionary's scale (0..255, "the" is 222, "okay" 132, "weird" 96). The values follow the words' frequency in
     * casual written English relative to "the" (f = 222 + ln(count / count of "the") / 0.055, counted on the training documents of a public corpus of
     * short chat-like comments, rounded to 5, at least 60 and at most 150); words too rare there to count get 60 to 70. Short factual list, no slang beyond abbreviations.
     */
    val CHAT_WORDS: List<Pair<String, Int>> = listOf(
        "idk" to 125, "tbh" to 130, "brb" to 70, "omg" to 135, "lol" to 150, "lmao" to 140, "imo" to 120, "imho" to 70, "btw" to 115, "ikr" to 70,
        "smh" to 110, "ngl" to 75, "rn" to 105, "irl" to 90, "nvm" to 65, "thx" to 85, "pls" to 100, "plz" to 90, "ty" to 75, "np" to 80,
        "lmk" to 65, "idc" to 65, "ily" to 65, "hbu" to 60, "wyd" to 60, "tmrw" to 60, "ok" to 145, "jk" to 65, "gtg" to 60, "omw" to 60,
        "wtf" to 105, "wth" to 65, "fyi" to 90, "asap" to 100, "bc" to 100, "cuz" to 105, "tho" to 135, "tbf" to 80, "afaik" to 60, "iirc" to 95,
        "nah" to 130, "yep" to 115, "lmfao" to 125, "bruh" to 110)

    /**
     * One-letter chat abbreviations (you, are, why, ok, and, see, be). Not lexicon words (a single letter other than a / i is never one, see [accept]): the
     * decoder protects them as typed strings only (DecoderParams.chatLetterBonus), so a slip is never corrected to one of them.
     */
    val CHAT_LETTERS: Set<String> = setOf("u", "r", "y", "k", "n", "c", "b")

    private val shape = Regex("^[a-z]+('[a-z]+)?$")

    /** The decoder's form of a dictionary word: lower case, curly apostrophe straightened; null if it is not a-z with at most one inner apostrophe, is too long, or a single letter other than a / i. */
    fun accept(word: String): String? {
        val w = word.lowercase().replace('’', '\'')
        if (w.length > MAX_LETTERS || !shape.matches(w)) return null
        if (w.length == 1 && w != "a" && w != "i") return null
        return w
    }

    /** Is [word] written in capitals only (two or more letters, none lower case)? "IFK", "NASA", "O'Neill" is not, "iPhone" is not. */
    fun isAcronymForm(word: String): Boolean {
        var letters = 0
        for (c in word) { if (c.isLowerCase()) return false; if (c.isUpperCase()) letters++ }
        return letters >= 2
    }

    /**
     * One entry per accepted word, most frequent first, at most [MAX_WORDS]. [main]: raw dictionary words and frequencies (a lower-cased list, such as the cache of
     * an earlier merge, works too: nothing in it is an acronym form). With [acronymRule] false and [chat] false this is the rule before this section existed.
     */
    fun merge(main: Iterable<Pair<String, Int>>, personal: Iterable<Pair<String, Int>> = emptyList(),
              acronymRule: Boolean = true, chat: Boolean = true, extra: Iterable<Pair<String, Int>> = emptyList()): List<Pair<String, Int>> {
        val best = HashMap<String, Int>(2 * ((main as? Collection<*>)?.size ?: 200_000))
        val acro = HashMap<String, Int>()
        for ((w, f) in main) {
            val a = accept(w) ?: continue
            val ff = f.coerceIn(0, 255)
            if (acronymRule && isAcronymForm(w)) { if (ff > (acro[a] ?: -1)) acro[a] = ff } else if (ff > (best[a] ?: -1)) best[a] = ff
        }
        for ((a, ff) in acro) if (a !in best) best[a] = maxOf(0, ff - ACRONYM_PENALTY)
            else if (best[a]!! < ff) best[a] = ff       // a lower-case or capitalized form exists as well: the plain maximum, as before
        for ((w, f) in personal) { val a = accept(w) ?: continue; val ff = maxOf(f.coerceIn(0, 255), PERSONAL_MIN_F); if (ff > (best[a] ?: -1)) best[a] = ff }
        if (chat) for ((w, f) in CHAT_WORDS) if (f > (best[w] ?: -1)) best[w] = f
        for ((w, f) in extra) { val a = accept(w) ?: continue; if (a !in best) best[a] = f.coerceIn(0, 255) }   // words the dictionary lacks: only added, never raised
        for ((typo, apos) in CONTRACTIONS) {
            val ft = best[typo] ?: continue
            best.remove(typo)
            best[apos] = maxOf(best[apos] ?: 0, ft)
        }
        return best.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.length }.thenBy { it.key })
            .take(MAX_WORDS).map { it.key to it.value }
    }
}
