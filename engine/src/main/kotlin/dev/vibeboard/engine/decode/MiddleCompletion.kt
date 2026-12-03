// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * Middle completion (setting "Complete words with Space", `vb_complete_space`, off by default; docs/engine-decoder.md, section "Middle completion"). While a word is typed,
 * the best completion of the typed string takes the middle slot of the strip, and Space accepts it, when it is the likelier word by a clear margin.
 *
 * The list is the one [Decoder.completions] returns with no minimum of extra letters: the typed string itself when it is a word, near words of the same length, and
 * longer completions, all scored as the log probability of the taps and the word together ([Completion.score]). So the difference of two scores is a log odds: with
 * the margin below the completion is about [MARGIN] nats, that is e^[MARGIN] times, likelier than the best other word, the typed string included. A typed prefix
 * that is itself a likely word ("the" with "there" likely) therefore keeps the slot: its own score stands in the list and the completion must beat it by the margin.
 * Pure arithmetic: no state, nothing of the user.
 */
object MiddleCompletion {
    /** nats by which the completion must lead every other word of the list (chosen on a simulation of public text: docs/engine-decoder.md, section Middle completion) */
    const val MARGIN = 5.0

    /** the completion must add at least this many letters (one extra letter saves one key and risks a wrong word) */
    const val MIN_EXTRA = 2

    /**
     * The completion that should take the middle slot for [typed] (any case), or null. [found] is the unified list (any order). A completion is a word that begins with
     * [typed] (ignoring case) and has at least [minExtra] more letters; the best one by score is chosen, and only when its score is at least [margin] above
     * every other entry of [found].
     */
    fun pick(found: List<Completion>, typed: String, margin: Double = MARGIN, minExtra: Int = MIN_EXTRA): Completion? {
        val t = typed.lowercase()
        if (t.isEmpty() || found.size == 0) return null
        var best: Completion? = null
        for (c in found) {
            val w = c.word.lowercase()
            if (w.length - t.length >= minExtra && w.startsWith(t) && (best == null || c.score > best.score)) best = c
        }
        val b = best ?: return null
        var other = Double.NEGATIVE_INFINITY
        for (c in found) if (c !== b && c.score > other) other = c.score
        return if (b.score - other >= margin) b else null
    }
}
