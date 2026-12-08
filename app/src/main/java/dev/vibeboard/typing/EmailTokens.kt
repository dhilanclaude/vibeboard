// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * "Learn e-mail addresses" ([VbTypingSettings.PREF_LEARN_EMAILS], on by default): an address typed in full is kept as ONE entry of the personal store, and the
 * words it is typed in pieces of ("sam", "jones@example") are not learned as words. Main thread, memory only, one per InputLogic.
 *
 * A word committed with a sign that may go on inside an address ([INSIDE]: "sam." of "sam.jones@example.com") is held until the next commit says what it was:
 * part of an address (dropped, the address kept) or an ordinary word (learned then, as it would have been). Only a word that may be learned at all is held,
 * and it is learned only while its field's gate is still the one it was typed under ([valid]).
 */
class EmailTokens(private val keep: (String) -> Unit) {
    private class Held(val word: String, val run: String, val separator: String, val valid: () -> Boolean, val learn: Runnable)
    private val held = ArrayList<Held>(3)
    /** the user typed an "@" and what became of it is not known yet: text that was pasted, filled in or there before is never kept */
    private var armed = false
    /** the erase generation this one has seen: when [resetAll] moved it, what is held is dropped before anything else happens */
    private var seen = epoch
    private fun current() { if (seen != epoch) { seen = epoch; reset() } }

    /** a character the user typed */
    fun typed(codePoint: Int) { current(); if (codePoint == '@'.code) armed = true }
    /** a key that puts in several characters ("@example.com") */
    fun typedText(text: CharSequence) { current(); if (text.contains('@')) armed = true }

    /**
     * A word is committed with [separator]; [text] is the text before the cursor, the word at its end; [learn] learns it. [mayHold]: it may be learned at all
     * (a word that may not goes to [learn] at once, which refuses it); [valid]: asked when a held word is learned later.
     */
    fun commit(word: String, text: CharSequence, separator: String?, mayHold: Boolean, valid: () -> Boolean, learn: Runnable) {
        current()
        var run = Handles.tokenBefore(text)
        val last = held.lastOrNull()
        // the part of an address that follows a period is joined to it only when its "@" has come ("sam. jones@example." is "sam.jones@example." a moment later)
        val joined = last != null && run.contains('@') && text.endsWith(last.run + last.separator + " " + run)
        if (last != null && !piece(last, run) && !joined) flush()
        // with URL detection the "@" is no separator: the word committed is "jones@example.com" and the text still has the space the mark after "sam" got
        if (joined) run = last!!.run + last.separator + run
        if (mayHold && separator != null && separator.length == 1 && separator[0] in INSIDE) {
            held.add(Held(word, run, separator, valid, learn))
            return
        }
        val form = AddressRule.storedEmail(run)
        if (form != null) { settle(run); tokenEnded(form); return }
        flush()
        armed = false
        learn.run()
    }

    /** a learned address was picked from the strip ([form]): kept once more, the pieces typed of it are no words */
    fun picked(form: String) { current(); settle(form); armed = false; keep(form) }

    /** the field ends with [text] before the cursor: an address still being typed is kept, the words held are learned */
    fun fieldEnded(text: CharSequence) {
        current()
        val run = Handles.tokenBefore(text)
        val form = if (armed) AddressRule.storedEmail(run) else null
        if (form != null) { settle(run); tokenEnded(form) } else flush()
        armed = false
    }

    /** the cursor jumped: what is before it now is not what was being typed */
    fun cursorJumped() { current(); flush(); armed = false }

    /** [word] is unlearned (Backspace into it): true if it was held, and so was never learned */
    fun forget(word: String): Boolean {
        current()
        val i = held.indexOfLast { it.word == word }
        if (i < 0) return false
        // only the part typed last can be unlearned and typed again; the ones before it stay held
        held.removeAt(i)
        return true
    }

    /** nothing held is learned (the store was erased) */
    fun reset() { held.clear(); armed = false; seen = epoch }

    private fun tokenEnded(form: String) { if (armed) keep(form); armed = false }

    private fun flush() {
        if (held.isEmpty()) return
        val run = held.last().run
        val form = AddressRule.storedEmail(run)   // an address at the end of a sentence ("... sam@example.com. Then"): its last piece was held too
        if (form != null) { settle(run); tokenEnded(form) } else settle("")
    }

    /** the words held that are no piece of the address [run] are learned, the others dropped */
    private fun settle(run: String) {
        val l = ArrayList(held)
        held.clear()
        for (h in l) if (!piece(h, run) && h.valid()) h.learn.run()
    }

    /** whether the held word is a part of the token [run]: what was typed of it up to that word starts it, or goes on in it after one of the signs (joined to it later) */
    private fun piece(h: Held, run: String) = run.startsWith(h.run) || INSIDE.any { run.contains(it + h.run) }

    companion object {
        /** the signs the keyboard commits a word at that may go on inside an address */
        const val INSIDE = "._%+-"

        @Volatile private var epoch = 0

        /** The store was erased (Forget all, Erase): every instance drops what it holds, at its next call, so a word held now is never learned after the erase. */
        @JvmStatic fun resetAll() { epoch++ }

        /**
         * The connection's cached text [text] with the word at its end once: after a read from the editor inside a batch the cache can hold the composing word
         * [typed] twice (as committed text and as the word just committed, [word]). A word is composed from its first letter on, so the same letters
         * directly before it are never text of their own.
         */
        @JvmStatic fun once(text: String?, typed: String, word: String): String? =
            if (text != null && typed.isNotEmpty() && text.endsWith(typed + word)) text.dropLast(typed.length + word.length) + word else text
    }
}
