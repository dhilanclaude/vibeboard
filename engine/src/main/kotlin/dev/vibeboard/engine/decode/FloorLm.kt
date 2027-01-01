// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * A language model with a floor under the probability of lexicon words: ln P(w | context) = max(base, ln unigram(w) - [margin]).
 *
 * The n-gram asset is built from a general text corpus with a 30,000-word vocabulary. A lexicon word it has no counts for shares the probability of its
 * "unknown word" class (AssetLm), and a known word in a context the corpus never saw backs off, so in many contexts, above all the start of a message,
 * a word people really use (the chat abbreviations "lol", "omg", "idk"; rarer words) is several nats less likely than its own unigram says. A swipe
 * is matched by its shape first and its words second, so an ordinary word with a slightly worse shape beat it every time: a swipe of "lol" (out to o and
 * back) matches "look" and "loop" nearly as well. The floor puts the word back within [margin] nats of its unigram probability. It only raises a score,
 * never lowers it, so a context that favors a word still favors it. [only] limits the floor to some words (null: every lexicon word).
 */
class FloorLm(private val base: LanguageModel, private val lexicon: Lexicon, only: Set<String>?, private val margin: Double = SWIPE_MARGIN) : LanguageModel {
    override val name: String get() = base.name + "+floor"
    private val floors: Map<String, Double>? = only?.let { set -> HashMap<String, Double>().also { m -> for (w in set) { val i = lexicon.indexOf(w); if (i >= 0) m[w] = lexicon.lp[i] - margin } } }

    override fun score(context: List<String>, candidates: List<String>): DoubleArray {
        val s = base.score(context, candidates)
        for (i in candidates.indices) {
            val f = if (floors != null) floors[candidates[i]] else lexicon.indexOf(candidates[i]).let { if (it >= 0) lexicon.lp[it] - margin else null }
            if (f != null && f > s[i]) s[i] = f
        }
        return s
    }

    companion object {
        /**
         * How far below its unigram probability a word may fall, in nats (a factor 2.7). Public swipes (dev users, 6,761): top-1 80.73 -> 82.01 at 1.0; 0.5 to 2.0
         * within 7 swipes of it, 4.0 less; test users (17,057) 80.21 -> 81.19.
         */
        const val SWIPE_MARGIN = 1.0
    }
}
