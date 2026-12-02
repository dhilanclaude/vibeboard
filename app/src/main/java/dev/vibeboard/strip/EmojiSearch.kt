// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import android.content.Context
import dev.vibeboard.engine.decode.CharModel
import dev.vibeboard.engine.decode.Decoder
import dev.vibeboard.engine.decode.DecoderParams
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.Sym
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.engine.decode.UnigramLm
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.latin.utils.Log
import java.util.Locale

/**
 * The built-in English emoji dictionary: the search terms of every emoji of the panel (CLDR names and keywords, gemoji aliases and tags, emojilib keywords, the words
 * of "Suggest emojis"), each with its emoji ranked, and the name of every emoji. It serves emoji search, inline emoji search (":pizza") and the emoji descriptions where
 * a downloaded emoji dictionary would ([EmojiSearchDictionary]), without a download. Built with the word list by tools/emoji-words (asset [ASSET]; sources and licenses:
 * NOTICE). Read once per process, on first use.
 */
object EmojiSearch {
    const val ASSET = "emoji-search-en.txt"

    /** whether the built-in dictionary is for the language (the same languages as the word list of "Suggest emojis") */
    @JvmStatic fun covers(locale: Locale) = EmojiWords.covers(locale)

    /** the index: terms sorted, each with its emoji (as ids into [emojis]) and their scores, best first; [names] by emoji without variation selectors */
    class Index(
        val terms: Array<String>, val later: Array<Array<String>>, val hits: Array<IntArray>, val scores: Array<IntArray>,
        val emojis: Array<String>, val names: Map<String, String>,
    ) {
        /** the typo corrector over the words of the terms ([Typos]), made on first need */
        val typos: Typos by lazy { Typos(this) }
    }

    /**
     * Typos of a search word, by the keyboard's own word decoder ([Decoder]): the words of the terms are its lexicon (each weighted by the best score of a term
     * it is in), the typed letters are taps at the centers of their keys on the standard layout, the touch model is the generic one of a typist without data
     * ([ShadowTouch]); its spelling channel prices left-out, extra, swapped and replaced letters, the touch model a neighbor key. No context, no hidden spaces.
     */
    class Typos(index: Index) {
        private val geometry = KeyboardGeometry.standard()
        private val decoder: Decoder
        init {
            val weight = HashMap<String, Long>(8192)
            for (t in index.terms.indices) for (w in index.terms[t].split(' '))
                if (w.length >= 2 && w.all { Sym.of(it) >= 0 }) weight[w] = maxOf(weight[w] ?: 0L, 1L + (index.scores[t].firstOrNull() ?: 0))
            val words = weight.keys.toTypedArray()
            val lex = Lexicon(words, LongArray(words.size) { weight.getValue(words[it]) })
            val touch = TouchModel.simple(geometry, ShadowTouch.DEFAULT_SD, tailWeight = ShadowTouch.TAIL_WEIGHT, tailScale = ShadowTouch.TAIL_SCALE, slip = ShadowTouch.SLIP)
            decoder = Decoder(lex, touch, UnigramLm(lex, CharModel(lex.words)), DecoderParams(allowHiddenSpace = false))
        }

        /**
         * The words [word] (lower case) is likely a typo of, with the decoder's share of each (about the chance it is the word meant), the likeliest first: at most
         * [TYPO_WORDS], each at least [TYPO_SHARE], never the word itself or a word it begins (those are found as typed), and at most one edit away (two from a
         * word of [TYPO_TWO_EDITS] letters or more): the share is relative to the other readings, so without a limit any string would be read as some word
         * ("xqzkv": cask). Short words and words with other characters than letters and apostrophes have none.
         */
        @Synchronized fun of(word: String): List<Pair<String, Float>> {
            if (word.length < TYPO_MIN_LETTERS || word.any { Sym.of(it) < 0 }) return emptyList()
            val keys = word.map { geometry.byCode[it.code] ?: return emptyList() }
            val r = decoder.decode(DoubleArray(keys.size) { keys[it].cx }, DoubleArray(keys.size) { keys[it].cy }, emptyList())
            val most = if (word.length >= TYPO_TWO_EDITS) 2 else 1
            return r.ranked.asSequence().filter { !it.isLiteral && it.words == 1 && it.text != word && !it.text.startsWith(word) && edits(word, it.text, most) <= most }
                .map { it.text to r.share(it.text).toFloat() }.filter { it.second >= TYPO_SHARE }.take(TYPO_WORDS).toList()
        }
    }

    /** edits from [a] to [b] (a letter replaced, left out or added, two neighbors swapped), counted up to [cap] + 1 */
    internal fun edits(a: String, b: String, cap: Int): Int {
        if (Math.abs(a.length - b.length) > cap) return cap + 1
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            var v = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = minOf(v, d[i - 2][j - 2] + 1)
            d[i][j] = v
        }
        return minOf(d[a.length][b.length], cap + 1)
    }

    /** a word of this many letters may be two edits from the word meant; a shorter one only one */
    const val TYPO_TWO_EDITS = 6
    /** a word shorter than this is not corrected (too many words are one edit from it) */
    const val TYPO_MIN_LETTERS = 3
    /** at most this many readings of a typo are searched for, each with at least this share */
    const val TYPO_WORDS = 3
    const val TYPO_SHARE = 0.05f

    @Volatile private var index: Index? = null
    private val lock = Any()

    /** the index, read from the asset the first time (null if it cannot be read) */
    fun index(context: Context): Index? = index ?: synchronized(lock) {
        index ?: try {
            context.applicationContext.assets.open(ASSET).bufferedReader().useLines { parse(it) }.also { index = it }
        } catch (e: Throwable) { Log.w("EmojiSearch", "emoji search index not read", e); null }
    }

    /** reads the index in the background, so that the first search does not wait for it */
    fun preload(context: Context) { if (index == null) Thread({ index(context)?.typos }, "emoji-search").start() }

    fun parse(lines: Sequence<String>): Index {
        val names = HashMap<String, String>(4096)
        val ids = HashMap<String, Int>(4096); val emojis = ArrayList<String>(4096)
        val rows = ArrayList<Pair<String, List<String>>>(8192)
        for (l in lines) {
            if (l.isEmpty() || l.startsWith('#')) continue
            val f = l.split('\t')
            if (l.startsWith('=')) { if (f.size == 2) names[bare(f[0].substring(1))] = f[1]; continue }
            if (f.size >= 2) rows.add(f[0] to f.subList(1, f.size))
        }
        rows.sortBy { it.first }
        val hits = arrayOfNulls<IntArray>(rows.size); val scores = arrayOfNulls<IntArray>(rows.size)
        for ((i, r) in rows.withIndex()) {
            val h = IntArray(r.second.size); val s = IntArray(r.second.size)
            for ((j, p) in r.second.withIndex()) {
                val e = p.substringBefore(' ')
                h[j] = ids.getOrPut(e) { emojis.add(e); emojis.size - 1 }
                s[j] = p.substringAfter(' ').toIntOrNull() ?: 1
            }
            hits[i] = h; scores[i] = s
        }
        return Index(Array(rows.size) { rows[it].first }, Array(rows.size) { rows[it].first.split(' ').drop(1).toTypedArray() },
            hits.requireNoNulls(), scores.requireNoNulls(), emojis.toTypedArray(), names)
    }

    /** the name of [emoji] ("grinning face"), with or without variation selectors; null if it has none */
    fun name(index: Index, emoji: String): String? = index.names[bare(emoji)]

    fun isTerm(index: Index, word: String): Boolean = index.terms.binarySearch(norm(word)) >= 0

    /**
     * The emoji for the search text [query] (one word or several; any case), best first, with their scores, at most [limit]. By the kind of match first ([TIER]: the
     * query is a term, or its singular; is a later word of a term, "up" in "thumbs up"; begins a term; begins a later word), then by the term's score for the emoji (a
     * match that leaves less of the term untyped counts more). An emoji gets its best match. So "lol" finds 😂 before 🍭 (lollipop), and "pizz" finds 🍕.
     * A word that no term is or begins with may be a typo ([Typos]: "hapy", "cofee", "pizzs"): it is searched for as its likely readings, each a kind of match lower
     * than as typed and weighed by its share. A word being typed ("cof" of coffee) is not read as a typo ("cog").
     */
    fun search(index: Index, query: String, limit: Int): List<Pair<String, Int>> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        val best = FloatArray(index.emojis.size)
        // only a word that no term is or begins with: else "cof" (coffee) would also find the cog of its typo reading "cog", above the coffee
        if (!match(index, q, 1f, best) && ' ' !in q) for ((w, share) in index.typos.of(q)) match(index, w, minOf(share, 0.95f), best)
        val order = best.indices.filter { best[it] > 0f }.sortedByDescending { best[it] }
        return order.take(limit).map { index.emojis[it] to best[it].toInt().coerceAtLeast(1) }
    }

    /** every match of [q] into [best]: a match of kind k counts as k - 1 + [weight] kinds, its score times [weight] (as typed: 1); whether a term is or begins with [q] (or its singular) */
    private fun match(index: Index, q: String, weight: Float, best: FloatArray): Boolean {
        var found = false
        fun take(term: Int, tier: Int, factor: Float) = take(index, term, tier - 1f + weight, factor * weight, best)
        val one = singular(q)
        // the terms that begin with the query are one run of the sorted terms
        var i = index.terms.binarySearch(q).let { if (it < 0) -it - 1 else it }
        while (i < index.terms.size && index.terms[i].startsWith(q)) {
            val t = index.terms[i]
            if (t.length == q.length) take(i, 3, 1f) else take(i, 1, 0.5f + 0.5f * q.length / t.length)
            found = true; i++
        }
        if (one != null) index.terms.binarySearch(one).let { if (it >= 0) { take(it, 3, 0.95f); found = true } }
        for (k in index.terms.indices) {
            var tier = -1; var f = 0f
            for (w in index.later[k]) {
                if (w == q) { tier = 2; f = 1f; break }
                if (w.startsWith(q)) { tier = 0; f = maxOf(f, 0.5f + 0.5f * q.length / w.length) }
            }
            if (tier >= 0) take(k, tier, f)
        }
        return found
    }

    /** the kinds of match apart: a term's scores stay below it (the builder's are below 1,000) */
    private const val TIER = 10_000f

    private fun take(index: Index, term: Int, tier: Float, factor: Float, best: FloatArray) {
        val h = index.hits[term]; val s = index.scores[term]
        for (j in h.indices) { val v = tier * TIER + s[j] * factor + 1f; if (v > best[h[j]]) best[h[j]] = v }
    }

    /** as the builder writes the terms: lower case, typographic apostrophes plain, hyphens and underscores as spaces */
    private fun norm(s: String) = s.lowercase(Locale.ROOT).replace('’', '\'').replace('-', ' ').replace('_', ' ').trim().replace(Regex("\\s+"), " ")

    private fun bare(e: String) = e.replace("️", "")

    /** the singular an English plural may have ("pizzas", "cherries", "boxes") */
    private fun singular(p: String): String? = when {
        p.length < 4 || ' ' in p || !p.endsWith('s') || p.endsWith("ss") || p.endsWith("us") || p.endsWith("is") -> null
        p.endsWith("ies") -> p.dropLast(3) + "y"
        p.endsWith("ches") || p.endsWith("shes") || p.endsWith("xes") -> p.dropLast(2)
        else -> p.dropLast(1)
    }

    /** tests: an index, or null to forget it */
    fun setForTest(i: Index?) { index = i }
}
