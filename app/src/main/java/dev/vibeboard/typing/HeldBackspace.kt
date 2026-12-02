// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * Holding Backspace. From the first key repeat to the release InputLogic uses plain deletion calls only (no composing text, no
 * resumed words, no suggestions), so editors that re-apply their text asynchronously and drop composing spans cannot get out
 * of sync with us. With the word setting on, the press deletes one character (as a tap) and the key repeats that follow delete one whole word per step, paced by time:
 * the key repeat of HeliBoard (every 50 ms) is far too fast for that.
 */
class HeldBackspace {
    var active = false
        private set
    private var lastWordStep: Long? = null

    fun begin() {
        active = true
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
        val last = lastWordStep
        if (last != null && now - last < WORD_INTERVAL_MS) return 0
        lastWordStep = now
        return wordLength(textBefore)
    }

    companion object {
        /** time between two words: about 7 words per second */
        const val WORD_INTERVAL_MS = 140L

        private enum class Kind { WORD, PUNCTUATION, EMOJI }

        private fun isPunctuation(cp: Int) = when (Character.getType(cp)) {
            Character.CONNECTOR_PUNCTUATION.toInt(), Character.DASH_PUNCTUATION.toInt(), Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt(), Character.MATH_SYMBOL.toInt(), Character.CURRENCY_SYMBOL.toInt() -> true
            Character.MODIFIER_SYMBOL.toInt() -> cp !in 0x1F3FB..0x1F3FF // ^ and ` are punctuation, skin tones belong to an emoji
            else -> false
        }

        private fun isApostrophe(cp: Int) = cp == '\''.code || cp == 0x2019

        /** the kind of the character that ends at [endIndex]: letters, digits, marks and an apostrophe between two letters are word characters */
        private fun kindBefore(text: CharSequence, endIndex: Int): Kind {
            val cp = Character.codePointBefore(text, endIndex)
            if (Character.isLetterOrDigit(cp)) return Kind.WORD
            when (Character.getType(cp)) {
                Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt() -> return Kind.WORD
            }
            if (isApostrophe(cp)) {
                val start = endIndex - Character.charCount(cp)
                if (start > 0 && endIndex < text.length
                    && Character.isLetter(Character.codePointBefore(text, start)) && Character.isLetter(Character.codePointAt(text, endIndex))
                ) return Kind.WORD
            }
            return if (isPunctuation(cp)) Kind.PUNCTUATION else Kind.EMOJI
        }

        private fun isBlank(text: CharSequence, endIndex: Int): Boolean {
            val cp = Character.codePointBefore(text, endIndex)
            return Character.isWhitespace(cp) || Character.isSpaceChar(cp)
        }

        fun endsInWord(text: CharSequence) = text.isNotEmpty() && !isBlank(text, text.length) && kindBefore(text, text.length) == Kind.WORD

        /** start of the last grapheme cluster (an emoji with its skin tone, joiners and selectors is never cut) */
        private fun clusterStart(text: CharSequence, endIndex: Int): Int {
            val iterator = java.text.BreakIterator.getCharacterInstance()
            iterator.setText(text.subSequence(0, endIndex).toString())
            val start = iterator.preceding(endIndex)
            return if (start in 0 until endIndex) start else endIndex - Character.charCount(Character.codePointBefore(text, endIndex))
        }

        private fun isQuote(cp: Int) = isApostrophe(cp) || cp == '"'.code || cp == 0x2018 || cp == 0x201C || cp == 0x201D || cp == 0x201A || cp == 0x201B

        /**
         * The text ends (at [end]) with an apostrophe right behind a letter: the start of the word it belongs to, so that "don'" (what is left of "don't"
         * after the key press deleted its last letter) and "they'" go with their word in one step, not the apostrophe alone and then the word. -1 when it is
         * not that: no letter in front of it, or the word starts behind a quote (a closing quote: "say 'hi'" keeps the quote as a step of its own).
         */
        private fun contractionStart(text: CharSequence, end: Int): Int {
            val apostrophe = Character.codePointBefore(text, end)
            if (!isApostrophe(apostrophe)) return -1
            var j = end - Character.charCount(apostrophe)
            if (j == 0 || !Character.isLetter(Character.codePointBefore(text, j))) return -1
            while (j > 0 && kindBefore(text, j) == Kind.WORD) j -= Character.charCount(Character.codePointBefore(text, j))
            if (j > 0 && isQuote(Character.codePointBefore(text, j))) return -1
            return j
        }

        /**
         * Chars to delete for one word step: the blanks directly before the cursor and one unit before them. A unit is a run of word
         * characters (letters, digits, an apostrophe between letters), or a run of punctuation and symbols, or one emoji. A step never
         * crosses a line start: blanks up to a line start go alone, and so does a line break.
         */
        fun wordLength(text: CharSequence): Int {
            var i = text.length
            while (i > 0 && text[i - 1] != '\n' && text[i - 1] != '\r' && isBlank(text, i)) i -= Character.charCount(Character.codePointBefore(text, i))
            val blanks = text.length - i
            if (i == 0) return blanks
            if (text[i - 1] == '\n' || text[i - 1] == '\r') {
                if (blanks > 0) return blanks
                i--
                if (i > 0 && text[i] == '\n' && text[i - 1] == '\r') i--
                return text.length - i
            }
            val contraction = contractionStart(text, i)
            if (contraction >= 0) return text.length - contraction
            val kind = kindBefore(text, i)
            if (kind == Kind.EMOJI) return text.length - clusterStart(text, i)
            while (i > 0 && !isBlank(text, i) && kindBefore(text, i) == kind) i -= Character.charCount(Character.codePointBefore(text, i))
            return text.length - i
        }
    }
}
