// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * Holding Backspace. From the first key repeat to the release InputLogic uses plain deletion calls only (no composing text, no
 * resumed words, no suggestions), so editors that re-apply their text asynchronously and drop composing spans cannot get out
 * of sync with us. With the word setting on, after the first few characters every step deletes a whole word, paced by time:
 * the key repeat of HeliBoard (every 50 ms) is far too fast for that.
 */
class HeldBackspace {
    var active = false
        private set
    private var charsDeleted = 0
    private var lastWordStep: Long? = null

    fun begin() {
        active = true
        charsDeleted = 0
        lastWordStep = null
    }

    fun end() {
        active = false
    }

    /**
     * How many chars to delete before the cursor at this key repeat ([now] in ms), 0 for none. [textBefore] is the text in front
     * of the cursor (null if the editor does not give it), [graphemeLength] the length of the last character (or emoji).
     */
    fun next(now: Long, wordMode: Boolean, textBefore: CharSequence?, graphemeLength: Int): Int {
        if (!wordMode || textBefore.isNullOrEmpty()) return graphemeLength
        if (charsDeleted < CHARS_BEFORE_WORDS && endsInWord(textBefore)) {
            charsDeleted++
            return graphemeLength
        }
        val last = lastWordStep
        if (last != null && now - last < WORD_INTERVAL_MS) return 0
        lastWordStep = now
        return wordLength(textBefore)
    }

    companion object {
        /** characters deleted one by one before whole words go (or until the start of the word the cursor was in) */
        const val CHARS_BEFORE_WORDS = 6

        /** time between two words: about 7 words per second */
        const val WORD_INTERVAL_MS = 140L

        private fun isPunctuation(cp: Int) = when (Character.getType(cp)) {
            Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(), Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt(), Character.MATH_SYMBOL.toInt(), Character.CURRENCY_SYMBOL.toInt() -> true
            else -> false
        }

        /** whitespace and punctuation separate words; an apostrophe or hyphen between two letters belongs to the word; emoji are word characters */
        private fun isSeparator(text: CharSequence, endIndex: Int): Boolean {
            val cp = Character.codePointBefore(text, endIndex)
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) return true
            if (!isPunctuation(cp)) return false
            if (cp == '\''.code || cp == '’'.code || cp == '-'.code) {
                val start = endIndex - Character.charCount(cp)
                if (start > 0 && endIndex < text.length
                    && Character.isLetterOrDigit(Character.codePointBefore(text, start))
                    && Character.isLetterOrDigit(Character.codePointAt(text, endIndex))
                ) return false
            }
            return true
        }

        fun endsInWord(text: CharSequence) = text.isNotEmpty() && !isSeparator(text, text.length)

        /** chars to delete for one word step: the word before the cursor and the whitespace and punctuation between it and the cursor */
        fun wordLength(text: CharSequence): Int {
            var i = text.length
            while (i > 0 && isSeparator(text, i)) i -= Character.charCount(Character.codePointBefore(text, i))
            while (i > 0 && !isSeparator(text, i)) i -= Character.charCount(Character.codePointBefore(text, i))
            return text.length - i
        }
    }
}
