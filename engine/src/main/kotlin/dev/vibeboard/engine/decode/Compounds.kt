// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.ln

/**
 * Words joined by hyphens (docs/engine-decoder.md, section "Hyphens"). Pure code, shared by the keyboard and the evaluation tools.
 *
 *  - A hyphen the user typed is a visible boundary: each side is a word of its own for the decoder (its taps, its candidates, its protection), the hyphen
 *    itself stays where it was typed ([parts], [Decoder.decodeCompound]).
 *  - A compound whose sides are all known (a lexicon word, a word of the user's dictionaries, a listed prefix before a hyphen, a single letter) is kept as typed.
 *  - Hyphenated dictionary words ("well-known", "t-shirt") are candidates of the ordinary search in a small trie of their letters ([CompoundLexicon]), so that
 *    a run-on ("wellknown") can become the hyphenated word; the omitted hyphen costs ln [DecoderParams.pOmitHyphen] per hyphen.
 */
object Compounds {
    const val MAX_PARTS = 4

    /**
     * Prefixes that English writes with a hyphen before a word ("non-native", "pre-war", "co-author", "self-aware"): a side typed before a hyphen that is one
     * of them is known even where the dictionary lacks it as a word ("pre", "re" and "co" are not ordinary words). A fixed list from common style-guide
     * rules for hyphenated prefixes; nothing is learned here.
     */
    val PREFIXES: Set<String> = setOf(
        "non", "pre", "anti", "re", "co", "self", "post", "semi", "multi", "inter", "intra", "sub", "super", "ex", "mid", "over", "under", "pro",
        "counter", "de", "un", "mis", "micro", "macro", "mega", "mini", "ultra", "pseudo", "quasi", "neo", "meta", "hyper", "cross", "all", "half",
        "bi", "tri", "auto", "extra", "out", "well", "cyber")

    /**
     * The sides of [typed] if it is a compound the decoder decides side by side: two to [MAX_PARTS] runs of letters (an inner apostrophe allowed) joined by
     * single hyphens; a trailing hyphen (the word is still being typed, or "pre- and post-war") gives an empty last side. Null for everything else, which is
     * left to the keyboard as before: digits ("3-4", "covid-19"), a leading or doubled hyphen ("-v", "--force", "a--b"), any other character.
     */
    fun parts(typed: String): List<String>? {
        if (typed.isEmpty() || typed[0] == '-' || '-' !in typed) return null
        val ps = typed.split('-')
        if (ps.size < 2 || ps.size > MAX_PARTS + 1 || (ps.size == MAX_PARTS + 1 && ps.last().isNotEmpty())) return null
        for ((i, p) in ps.withIndex()) {
            if (p.isEmpty()) { if (i == ps.size - 1) continue else return null }
            if (!p[0].isLetter() || !p.last().isLetter()) return null
            if (!p.all { it.isLetter() || it == '\'' || it == '’' }) return null
        }
        return ps
    }

    /** The decoder's form of a hyphenated dictionary word: lower case, 2 to [MAX_PARTS] sides of a-z; null otherwise ("vis-à-vis", "T-Mobile" -> "t-mobile"). */
    fun accept(word: String): String? {
        val w = word.lowercase()
        if (w.length > PhoneLexicon.MAX_LETTERS + MAX_PARTS || '-' !in w) return null
        val ps = w.split('-')
        if (ps.size < 2 || ps.size > MAX_PARTS || ps.any { p -> p.isEmpty() || !p.all { it in 'a'..'z' } }) return null
        return w
    }

    /** The hyphenated words of a raw dictionary list, decoder form and highest frequency, most frequent first. */
    fun collect(main: Iterable<Pair<String, Int>>): List<Pair<String, Int>> {
        val best = HashMap<String, Int>()
        for ((w, f) in main) { val a = accept(w) ?: continue; val ff = f.coerceIn(0, 255); if (ff > (best[a] ?: -1)) best[a] = ff }
        return best.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key to it.value }
    }

    /**
     * Whether every side of a typed compound is known, so that the compound stays as typed: a side of one letter, a word ([isWord]: the lexicon or the
     * user's dictionaries), or one of [PREFIXES] before a hyphen. [sides] in lower case as [parts] gives them (an empty last side counts as known).
     */
    fun sidesKnown(sides: List<String>, isWord: (String) -> Boolean): Boolean {
        for ((i, s) in sides.withIndex()) {
            if (s.length <= 1) continue
            if (i < sides.size - 1 && s in PREFIXES) continue
            if (!isWord(s)) return false
        }
        return true
    }

    /** the letters of [word] without its hyphens */
    fun joined(word: String): String = word.replace("-", "")

    /** the number of hyphens in [s] */
    fun hyphens(s: CharSequence): Int = s.count { it == '-' }

    /**
     * Whether [corrected] keeps the hyphens of [typed] where they were: the same number of hyphens and an empty side wherever [typed] has one (no hyphen
     * removed, added in between or moved to a word end). Used to refuse the keyboard's own autocorrection of a hyphenated token that would.
     */
    fun keepsHyphens(typed: String, corrected: String): Boolean {
        if ('-' !in typed) return true
        val a = typed.split('-'); val b = corrected.split('-')
        if (a.size != b.size) return false
        for (i in a.indices) if (a[i].isEmpty() != b[i].isEmpty()) return false
        return true
    }
}

/**
 * The hyphenated dictionary words as a small lexicon of their letters ("wellknown" for "well-known"), on the main lexicon's scale (the dictionary's frequency,
 * like [UserWords]); [forms] holds the written form of each entry. Entries whose letters are a word of the main lexicon ("email", "online", "startup") are
 * left out of the trie: a run-on that is a word as typed stays that word. [known] holds every accepted hyphenated form.
 */
class CompoundLexicon private constructor(val lex: Lexicon, val forms: Array<String>, val known: Set<String>) {
    fun formOf(index: Int): String = forms[index]
    fun isKnown(hyphenated: String): Boolean = hyphenated.lowercase() in known

    /** the unigram log probability of the hyphenated word [form], or null */
    fun lpOf(form: String): Double? { val j = lex.indexOf(Compounds.joined(form)); return if (j >= 0 && forms[j] == form) lex.lp[j] else null }

    companion object {
        /** [entries]: (hyphenated decoder form, dictionary frequency 0..255) as [Compounds.collect] gives them. Null if nothing is left. */
        fun build(main: Lexicon, entries: List<Pair<String, Int>>): CompoundLexicon? {
            val known = entries.map { it.first }.toHashSet()
            val best = LinkedHashMap<String, Pair<String, Int>>()
            for ((form, f) in entries) {
                val j = Compounds.joined(form)
                if (j.length < 2 || main.indexOf(j) >= 0) continue
                val prev = best[j]
                if (prev == null || f > prev.second) best[j] = form to f
            }
            if (best.isEmpty()) return null
            val top = best.entries.sortedWith(compareByDescending<Map.Entry<String, Pair<String, Int>>> { it.value.second }.thenBy { it.key })
            val words = Array(top.size) { top[it].key }
            val lex = Lexicon(words, LongArray(top.size) { UserWords.countOf(top[it].value.second) }, main.unkMass, main.total)
            val formOf = top.associate { it.key to it.value.first }
            val forms = Array(lex.size) { formOf.getValue(lex.words[it]) }
            return CompoundLexicon(lex, forms, known)
        }
    }
}

/** ln of [p], or -infinity for 0 */
internal fun lnOrNegInf(p: Double): Double = if (p <= 0.0) Double.NEGATIVE_INFINITY else ln(p)
