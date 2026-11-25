// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.Sym

/**
 * Whether a string the user kept, and that no dictionary knows, looks like a slip rather than a word: a typo (one edit from a common word) or a fragment (the
 * beginning of a common word, as a stray Space leaves behind). The personal store counts such a use as half a use ([PersonalModel.isKnownUses]), so a
 * slip that is left twice is not yet protected as the user's own word, while a made-up name or slang word that is not near a common word is learned as
 * before. Pure functions of the lexicon (docs/engine-decoder.md, section "Learning with doubt"). A string the lexicon knows is never a slip here.
 */
object SlipEvidence {
    const val NONE = 0
    const val NEIGHBOUR = 1
    const val FRAGMENT = 2

    class Params(
        /** a neighbour (one insertion, deletion, substitution or transposition away) must have at least this unigram log probability to count as "a much more likely word" */
        val neighbourLp: Double = -8.0,
        /** shortest string tested for a neighbour (short strings are one edit from many words) */
        val neighbourMinLen: Int = 4,
        /** a string that begins a word with at least this unigram log probability is a fragment of it */
        val fragmentLp: Double = -8.0,
        val fragmentMinLen: Int = 2,
        val useNeighbour: Boolean = true,
        val useFragment: Boolean = true,
    )

    val DEFAULT = Params()

    /** [NONE], [NEIGHBOUR] or [FRAGMENT] for the folded string [w] (letters and apostrophes; anything else: [NONE]) against [lex]. */
    fun kind(lex: Lexicon, w: String, p: Params = DEFAULT): Int {
        if (w.isEmpty() || w.length > 24 || w.any { Sym.of(it) < 0 } || lex.indexOf(w) >= 0) return NONE
        if (p.useFragment && w.length >= p.fragmentMinLen && fragment(lex, w, p.fragmentLp)) return FRAGMENT
        if (p.useNeighbour && w.length >= p.neighbourMinLen && neighbour(lex, w, p.neighbourLp)) return NEIGHBOUR
        return NONE
    }

    fun suspect(lex: Lexicon, w: String, p: Params = DEFAULT): Boolean = kind(lex, w, p) != NONE

    private fun fragment(lex: Lexicon, w: String, minLp: Double): Boolean {
        var n = 0
        for (c in w) { n = lex.child(n, Sym.of(c)); if (n < 0) return false }
        return lex.maxLp[n] >= minLp
    }

    private fun best(lex: Lexicon, s: String): Double { val i = lex.indexOf(s); return if (i >= 0) lex.lp[i] else Double.NEGATIVE_INFINITY }

    private const val ALPHABET = "abcdefghijklmnopqrstuvwxyz'"

    private fun neighbour(lex: Lexicon, w: String, minLp: Double): Boolean {
        val n = w.length
        for (i in 0 until n) {
            if (best(lex, w.removeRange(i, i + 1)) >= minLp) return true                                  // one letter too many
            if (i + 1 < n && w[i] != w[i + 1] && best(lex, w.substring(0, i) + w[i + 1] + w[i] + w.substring(i + 2)) >= minLp) return true   // swapped
            for (c in ALPHABET) if (c != w[i] && best(lex, w.substring(0, i) + c + w.substring(i + 1)) >= minLp) return true   // wrong letter
        }
        for (i in 0..n) for (c in ALPHABET) if (best(lex, w.substring(0, i) + c + w.substring(i)) >= minLp) return true     // a letter missing
        return false
    }
}
