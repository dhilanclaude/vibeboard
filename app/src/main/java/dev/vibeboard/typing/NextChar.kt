// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * The one test of what follows the cursor that decides whether an automatic (weak) space goes in: after a tapped suggestion,
 * after a swiped word and right after a sentence mark (InputLogic.vbInsertAutoSpace).
 *
 * The space is added unless the next character is
 *  - a space or tab, or another horizontal space such as a no-break space (a space is already there),
 *  - a mark that goes against the word before it: . , ; : ! ? closing brackets and quotes, ellipsis (no space before those),
 *  - a letter, digit or combining mark (the cursor is inside a word).
 * Everything else adds it: the end of the text, a failed read, a line break, invisible or structural characters (zero-width
 * characters, the object replacement character of an embedded image or chip, other format and control characters), opening
 * brackets, symbols and emoji. Some apps keep such characters after the end of the message, so a test on "any whitespace" or
 * "any character" there takes the space away for good.
 */
object NextChar {
    const val READ_FAILED = "read-failed"
    const val END = "end"
    const val SPACE = "space"
    const val LINE_BREAK = "line-break"
    const val INVISIBLE = "invisible"
    const val MARK = "mark"
    const val WORD = "word"
    const val OTHER = "other"

    /** marks that take no space before them (besides the closing punctuation and final quote categories) */
    private const val NO_SPACE_BEFORE = ".,;:!?)]}\"'…»”’"

    /** the class of the first character of [after] (the text after the cursor as read from the editor; null = the read failed) */
    @JvmStatic fun classOf(after: CharSequence?): String {
        if (after == null) return READ_FAILED
        if (after.isEmpty()) return END
        return classOf(Character.codePointAt(after, 0))
    }

    @JvmStatic fun classOf(cp: Int): String {
        if (cp == '\t'.code) return SPACE
        if (cp == '\n'.code || cp == '\r'.code || cp == 0x0B || cp == 0x0C || cp == 0x85 || cp == 0x2028 || cp == 0x2029) return LINE_BREAK
        val type = Character.getType(cp)
        if (type == Character.SPACE_SEPARATOR.toInt()) return SPACE
        if (type == Character.FORMAT.toInt() || type == Character.CONTROL.toInt() || cp == 0xFFFC || cp == 0xFFFD) return INVISIBLE
        if (cp < 0x10000 && NO_SPACE_BEFORE.indexOf(cp.toChar()) >= 0) return MARK
        if (type == Character.END_PUNCTUATION.toInt() || type == Character.FINAL_QUOTE_PUNCTUATION.toInt()) return MARK
        if (Character.isLetterOrDigit(cp) || type == Character.NON_SPACING_MARK.toInt() || type == Character.COMBINING_SPACING_MARK.toInt()) return WORD
        return OTHER
    }

    /**
     * true if a character of this class keeps the automatic space out. [movedSpace]: a mark took the space that stood before it (one typed
     * space or the automatic space between two words): that space only moves behind the mark, so the start of the next word does not
     * block it ("foo |bar" + "," gives "foo, bar").
     */
    @JvmStatic @JvmOverloads fun blocksSpace(cls: String, movedSpace: Boolean = false, mark: Boolean = false) =
        cls == SPACE || cls == MARK || (cls == WORD && !movedSpace && !mark)

    /**
     * What the editor trace records about the decision: the class, and the code point only for spaces, line breaks and invisible
     * characters (never a letter, digit or mark the user typed), e.g. "line-break:u+000a", "word", "end".
     */
    @JvmStatic fun describe(after: CharSequence?, cls: String): String {
        if (after.isNullOrEmpty() || (cls != SPACE && cls != LINE_BREAK && cls != INVISIBLE)) return cls
        return cls + ":u+" + String.format("%04x", Character.codePointAt(after, 0))
    }
}
