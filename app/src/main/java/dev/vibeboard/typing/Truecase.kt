// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * The text in front of the cursor as the language model should read it: the user types in lower case, the model was trained on
 * normally capitalised text. Sentence starts, I forms, days and months and the words the user has learned to capitalise
 * (see [LearnedCapitals]) get their capitals; everything else, and every word that already has a capital, stays as it is.
 * Only for the model's context: nothing typed or shown changes.
 */
object Truecase {
    // "may", "march" and "august" are as common as words as they are as names: left alone
    private val NAMES = setOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "january", "february", "april", "june", "july", "september", "october", "november", "december")

    /**
     * [wholeText]: [text] starts where the field starts, so its first word starts a sentence (otherwise the text was cut and its
     * first word may be in the middle of one).
     * [learned]: the words the user has learned to capitalise are included (vb_learned_capitals).
     */
    fun apply(text: String, wholeText: Boolean, learned: Boolean = true): String {
        val out = StringBuilder(text.length)
        var capNext = wholeText
        var afterEnder = false      // a . ! ? came after the last word
        var lastWordLength = 0
        var spaceSinceEnder = false // and something separated it from what follows ("3.14", "e.g.", "google.com" are no sentence ends)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isLetter()) {
                var j = i
                while (j < text.length && (text[j].isLetter() || ((text[j] == '\'' || text[j] == '’') && j + 1 < text.length && text[j + 1].isLetter()))) j++
                val w = text.substring(i, j)
                if (afterEnder && spaceSinceEnder) capNext = true
                afterEnder = false; spaceSinceEnder = false; lastWordLength = w.length
                out.append(if (w.any { it.isUpperCase() }) w else form(w, capNext, learned))
                capNext = false
                i = j
                continue
            }
            if (c == '!' || c == '?' || c == '…' || (c == '.' && lastWordLength != 1)) { afterEnder = true; spaceSinceEnder = false } // a period after a single letter ("e.g.", "J.R.R.") is no sentence end
            else if (c == '\n') { capNext = true; afterEnder = false }
            else if (c.isWhitespace()) { if (afterEnder) spaceSinceEnder = true }
            else if (c.isDigit()) afterEnder = false
            else if (c != '"' && c != '“' && c != '(' && c != '\'' && c != '‘' && c != '”' && c != ')') afterEnder = false
            out.append(c)
            i++
        }
        return out.toString()
    }

    /** [w] is all lower case */
    private fun form(w: String, capitalise: Boolean, learned: Boolean): String {
        VbTyping.automaticIForm(w)?.let { return it }
        if (learned) LearnedCapitals.formFor(w)?.let { return it }
        return if (capitalise || w in NAMES) w.replaceFirstChar { it.uppercaseChar() } else w
    }
}
