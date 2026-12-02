// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import android.content.Context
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
    )

    @Volatile private var index: Index? = null
    private val lock = Any()

    /** the index, read from the asset the first time (null if it cannot be read) */
    fun index(context: Context): Index? = index ?: synchronized(lock) {
        index ?: try {
            context.applicationContext.assets.open(ASSET).bufferedReader().useLines { parse(it) }.also { index = it }
        } catch (e: Throwable) { Log.w("EmojiSearch", "emoji search index not read", e); null }
    }

    /** reads the index in the background, so that the first search does not wait for it */
    fun preload(context: Context) { if (index == null) Thread({ index(context) }, "emoji-search").start() }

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
     */
    fun search(index: Index, query: String, limit: Int): List<Pair<String, Int>> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        val best = FloatArray(index.emojis.size)
        val one = singular(q)
        // the terms that begin with the query are one run of the sorted terms
        var i = index.terms.binarySearch(q).let { if (it < 0) -it - 1 else it }
        while (i < index.terms.size && index.terms[i].startsWith(q)) {
            val t = index.terms[i]
            if (t.length == q.length) take(index, i, 3, 1f, best) else take(index, i, 1, 0.5f + 0.5f * q.length / t.length, best)
            i++
        }
        if (one != null) index.terms.binarySearch(one).let { if (it >= 0) take(index, it, 3, 0.95f, best) }
        for (k in index.terms.indices) {
            var tier = -1; var f = 0f
            for (w in index.later[k]) {
                if (w == q) { tier = 2; f = 1f; break }
                if (w.startsWith(q)) { tier = 0; f = maxOf(f, 0.5f + 0.5f * q.length / w.length) }
            }
            if (tier >= 0) take(index, k, tier, f, best)
        }
        val order = best.indices.filter { best[it] > 0f }.sortedByDescending { best[it] }
        return order.take(limit).map { index.emojis[it] to best[it].toInt().coerceAtLeast(1) }
    }

    /** the kinds of match apart: a term's scores stay below it (the builder's are below 1,000) */
    private const val TIER = 10_000f

    private fun take(index: Index, term: Int, tier: Int, factor: Float, best: FloatArray) {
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
