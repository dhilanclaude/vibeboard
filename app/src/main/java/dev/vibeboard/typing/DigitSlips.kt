// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * Digit slips: the number row sits right above the top letter row, so a digit typed instead of the letter below it ("5he" for "the",
 * "wha5" for "what") is a common slip. HeliBoard does not count a digit as a word character (digits are not word code points) and
 * never autocorrects a composing word that has a digit (Suggest.kt, hasDigits). Vibeboard lets digits compose (vb_digits_in_words),
 * so the token is the composing word, and this finds the correction.
 */
object DigitSlips {
    private const val TOP_ROW = "qwertyuiop"
    private const val DIGITS = "1234567890"

    /** results of two letters are only accepted for these words */
    private val TWO_LETTER_WORDS = setOf("it", "is", "in", "if", "of", "on", "or", "to", "we", "up", "us", "at", "as", "be", "by", "do", "go", "he", "me", "my", "no", "so")

    /** counts, ordinals and the like: 5th 2nd 3d 4k 10s 2x */
    private val COUNT_FORM = Regex("^[0-9]+(st|nd|rd|th|s|k|m|x|d|h|am|pm|kg|km|cm|mm|min|sec)$", RegexOption.IGNORE_CASE)

    /** forms that are meant as they are, even if the dictionary does not have them */
    private val INTENDED = setOf("gr8", "2day", "2moro", "2morrow", "2nite", "b4", "l8r", "m8", "w8", "h8", "str8", "f8", "sk8", "4ever", "4u", "2u")

    class Fix(val word: String, val token: String)

    /**
     * Whether the digit row sits above the QWERTY top row in the layout shown (audit finding 29): each top-row letter's key is nearest to its own digit's key. True where the layout is unknown
     * or has no number row (nothing to check, as before); false on AZERTY, QWERTZ, Dvorak and the like, whose letter below a digit is another one, so no digit is mapped to a letter there.
     */
    fun rowIsQwerty(g: dev.vibeboard.collect.KeyGeometry?): Boolean {
        if (g == null || DIGITS.any { !g.hasKey(it.code) } || TOP_ROW.any { !g.hasKey(it.code) }) return true
        for (i in TOP_ROW.indices) {
            val x = g.centreX(TOP_ROW[i].code)
            val nearest = DIGITS.minByOrNull { Math.abs(g.centreX(it.code) - x) } ?: return true
            if (nearest != DIGITS[i]) return false
        }
        return true
    }

    /**
     * The correction for [token] (the composing word), or null. Exactly one digit and a result of at least two letters; the digit is
     * replaced by the letter below it on the top row or by that letter's neighbors, and exactly one result has to be a word (or the
     * letter below it is clearly the most frequent). [isValid] and [frequency] ask the dictionaries (case-insensitive, user dictionary
     * included).
     */
    fun fix(token: String, isValid: (String) -> Boolean, frequency: (String) -> Int): Fix? {
        if (token.length < 2 || token.count { it in '0'..'9' } != 1 || !token.all { it.isLetter() || it in '0'..'9' }) return null
        if (COUNT_FORM.matches(token) || token.lowercase() in INTENDED || isValid(token)) return null
        val letters = token.filter { it.isLetter() }
        val upper = letters.length >= 2 && letters.all { it.isUpperCase() }
        if (letters.any { it.isUpperCase() } && !upper) return null
        val index = token.indexOfFirst { it in '0'..'9' }
        val belowIndex = DIGITS.indexOf(token[index])
        val candidates = listOf(belowIndex, belowIndex - 1, belowIndex + 1).filter { it in TOP_ROW.indices }
        fun make(i: Int) = token.replaceRange(index, index + 1, TOP_ROW[i].toString()).lowercase()
        val valid = candidates.map { make(it) to it }.filter { (word, _) ->
            (word.length != 2 || word in TWO_LETTER_WORDS) && isValid(word)
        }
        val chosen = when {
            valid.size == 1 -> valid[0].first
            valid.size > 1 && valid.any { it.second == belowIndex } -> {
                val below = valid.first { it.second == belowIndex }.first
                val others = valid.filter { it.second != belowIndex }.maxOf { frequency(it.first) }
                if (frequency(below) >= 2 * maxOf(others, 1)) below else null
            }
            else -> null
        } ?: return null
        return Fix(if (upper) chosen.uppercase() else chosen, token)
    }
}
