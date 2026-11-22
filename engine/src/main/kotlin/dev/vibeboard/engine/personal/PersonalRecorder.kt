// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import java.util.Locale

/** Which typed tokens the personal store may keep, and the case-folded form it keeps them in. */
object PersonalFilter {
    const val MAX_LENGTH = 24

    fun fold(w: String): String = w.lowercase(Locale.ROOT).replace('’', '\'')

    /**
     * The folded form of [token] if the store may keep it, null if not: words of letters with apostrophes and inner hyphens, at most a couple of digits
     * (mp3, 4g); never anything with @ or :// or other symbols, nothing without a letter (numbers, prices, times), nothing with three or more digits,
     * no mix of letters and digits of 8+ characters, nothing longer than [MAX_LENGTH], no 8+ character string whose case flips three or more times
     * (all of which look like codes, passwords or addresses rather than words).
     */
    fun accept(token: String): String? {
        val w = token.trim()
        if (w.isEmpty() || w.length > MAX_LENGTH) return null
        if ('@' in w || "://" in w) return null
        var letters = 0; var digits = 0
        for ((i, c) in w.withIndex()) {
            when {
                c.isLetter() -> letters++
                c.isDigit() -> digits++
                c == '\'' || c == '’' -> {}
                c == '-' && i > 0 && i < w.length - 1 -> {}
                else -> return null
            }
        }
        if (letters == 0 || digits >= 3) return null
        if (digits > 0 && w.length >= 8) return null
        if (w.length >= 8 && caseFlips(w) >= 3) return null
        return fold(w)
    }

    private fun caseFlips(w: String): Int {
        var flips = 0; var prev = 0
        for (c in w) { val k = if (c.isUpperCase()) 1 else if (c.isLowerCase()) 2 else 0; if (k != 0) { if (prev != 0 && k != prev) flips++; prev = k } }
        return flips
    }
}

/**
 * Decides when a committed word is KEPT, and with which previous words, from the keyboard's learning events; holds nothing but the pending word and the
 * last two kept words, in memory only.
 *
 * A word the keyboard learns becomes pending. It is kept (handed to [sink]) when the next word is learned or the field ends; it is dropped if the keyboard
 * unlearns it first (Backspace into it, the revert of an autocorrection, a rejected suggestion), so a word deleted or corrected right away never counts and
 * the corrected word, learned next, does. A word links to the previous kept or pending word only when the keyboard's own previous word is that word (the
 * user typed them one after the other in this field); a sentence start, a token the store does not keep ([PersonalFilter]) or the end of the field breaks
 * the chain. Main thread only.
 */
class PersonalRecorder(private val sink: (word: String, c1: String?, c2: String?, restored: Boolean) -> Unit) {
    private class Item(val word: String, val c1: String?, val c2: String?, /** the keyboard's previous word when it was learned (memory only) */ val prev: String?)
    private var pending: Item? = null
    private val chain = ArrayList<String>(2)
    private var justRestored: Item? = null

    /** for tests */
    val pendingWord: String? get() = pending?.word

    /**
     * The keyboard learns [word]; [prevWord] is the word before it as the keyboard sees it, null at a sentence start or when there is none. [restored]: the
     * user restored the word explicitly (rejected its correction): it is kept at once (and known to the decoder at once, see PersonalModel.markKnown).
     */
    fun onLearn(word: String, prevWord: String?, restored: Boolean = false) {
        val p = pending
        val prevF = prevWord?.let { PersonalFilter.fold(it) }
        val r = justRestored
        justRestored = null
        // the restored word committed again at its place (the keyboard learns it at the restore and again when it is committed): already kept
        if (r != null && PersonalFilter.accept(word) == r.word && prevF == r.prev) return
        if (p != null && prevF == p.prev && prevF != p.word && (prevF != null || PersonalFilter.accept(word) == p.word)) {
            // the word before this one is the one before the pending word: the pending word was deleted and this one typed in its place
            // (or the same word committed again at the same place, as after a reverted autocorrection)
            pending = null
        }
        confirm()
        val f = PersonalFilter.accept(word)
        if (f == null) { chain.clear(); return }
        val linked = prevWord != null && chain.isNotEmpty() && PersonalFilter.fold(prevWord) == chain.last()
        if (!linked) chain.clear()
        pending = Item(f, if (linked) chain.last() else null, if (linked && chain.size >= 2) chain[chain.size - 2] else null, prevF)
        if (restored) { justRestored = pending; confirm(restored = true) }
    }

    /** The keyboard unlearns [word]: if it is the pending word it is not kept. */
    fun onUnlearn(word: String) {
        val p = pending ?: return
        if (PersonalFilter.fold(word) == p.word) pending = null
    }

    /** The field ended (or the keyboard was hidden): the pending word is kept, the chain ends. */
    fun endOfField() { confirm(); chain.clear(); justRestored = null }

    /** Forget the pending word and the chain without keeping anything (switch off, store erased, device locked). */
    fun reset() { pending = null; chain.clear(); justRestored = null }

    private fun confirm(restored: Boolean = false) {
        val p = pending ?: return
        pending = null
        sink(p.word, p.c1, p.c2, restored)
        chain.add(p.word)
        while (chain.size > 2) chain.removeAt(0)
    }
}
