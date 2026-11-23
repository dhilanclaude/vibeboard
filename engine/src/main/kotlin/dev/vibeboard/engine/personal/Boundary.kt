// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

/**
 * Boundaries before a word: the end of a sentence, a line break, the start of a field (a new message). The personal store counts which word the user
 * writes first after each kind of boundary, alone and after the word before the boundary ([PersonalModel.observe]), and the next-word pipeline asks it
 * with a context that ends in a boundary marker ([marker]). A marker is a two-character token that no filter accepts as a word ([PersonalFilter]), so it
 * never becomes a word of the store, a suggestion or a word of the n-gram's context ([forNgram] removes it: the n-gram then reads its sentence start).
 */
object Boundary {
    /** after . ! ? or … and a space */
    const val SENTENCE = 0
    /** at the start of a line (after a line break, whatever came before it) */
    const val LINE = 1
    /** at the start of a field: an empty field, a new message */
    const val FIELD = 2
    const val COUNT = 3
    private const val MARK = '\u0001'
    private val MARKERS = Array(COUNT) { "$MARK$it" }

    fun marker(type: Int): String = MARKERS[type]

    /** the boundary type of a context token, -1 for a word */
    fun typeOf(token: String?): Int = if (token != null && token.length == 2 && token[0] == MARK) (token[1] - '0').takeIf { it in 0 until COUNT } ?: -1 else -1

    fun endsAtBoundary(context: List<String>): Boolean = typeOf(context.lastOrNull()) >= 0

    /** the context the bundled n-gram reads: empty (its sentence start) when [context] ends at a boundary, else [context] */
    fun forNgram(context: List<String>): List<String> = if (endsAtBoundary(context)) emptyList() else context

    /** A boundary: its [type] and the word right before it (folded; null when there is none or it is not a plain word). */
    class At(val type: Int, val before: String?) {
        /** the context of the next word for the store and the pipeline: the word before (if any) and the marker */
        fun context(): List<String> = if (before != null) listOf(before, marker(type)) else listOf(marker(type))
        override fun toString() = "At($type, $before)"
    }

    private fun isEnder(c: Char) = c == '.' || c == '!' || c == '?' || c == '…'
    private fun isCloser(c: Char) = c == '"' || c == '\'' || c == ')' || c == ']' || c == '”' || c == '’' || c == '»'
    private val WORD = Regex("^[a-z]+('[a-z]+)?$")

    /**
     * The boundary at the end of [text] (the text before a word or before the cursor), or null when the next word continues a sentence. [whole]: [text]
     * starts where the field starts. Spaces and tabs at the end are skipped; then nothing left ([whole]) is [FIELD]; a line break is [LINE] with the last word
     * of the line above (trailing punctuation removed: "Thanks," gives "thanks"); . ! ? or … (closing quotes and brackets after it skipped) is [SENTENCE] with
     * the word before it. A period right after a single letter or a digit ("e.g.", "J.", "3.") ends no sentence, as in the keyboard's Truecase; an ender
     * with no space after it ("google.com" while typing) is no boundary either.
     */
    fun at(text: String, whole: Boolean): At? {
        var end = text.length
        while (end > 0 && (text[end - 1] == ' ' || text[end - 1] == '\t' || text[end - 1] == ' ')) end--
        if (end == 0) return if (whole) At(FIELD, null) else null
        val c = text[end - 1]
        if (c == '\n' || c == '\r') {
            var e = end
            while (e > 0 && text[e - 1].isWhitespace()) e--
            return At(LINE, wordBefore(text, e, (e > 0 || !whole)))
        }
        if (end == text.length) return null   // no space after the last character: the next word is glued to it, not a new sentence
        var e = end
        while (e > 0 && isCloser(text[e - 1])) e--
        if (e == 0 || !isEnder(text[e - 1])) return null
        var w = e
        while (w > 0 && isEnder(text[w - 1])) w--
        // the word before the ender: a single letter or a number before a period is an abbreviation or a number
        var s = w
        while (s > 0 && (text[s - 1].isLetterOrDigit() || text[s - 1] == '\'' || text[s - 1] == '’')) s--
        if (text[e - 1] == '.' && e - w == 1 && (w - s == 1 || (w > s && text[w - 1].isDigit()))) return null
        return At(SENTENCE, wordBefore(text, e, true))
    }

    /** the word that ends at or before [end] (trailing punctuation skipped), folded, if it is a plain word on the same line; null otherwise */
    private fun wordBefore(text: String, end: Int, any: Boolean): String? {
        if (!any) return null
        var e = end
        while (e > 0 && !text[e - 1].isLetterOrDigit() && text[e - 1] != '\n' && !text[e - 1].isWhitespace()) e--
        var s = e
        while (s > 0 && (text[s - 1].isLetterOrDigit() || text[s - 1] == '\'' || text[s - 1] == '’' || text[s - 1] == '-')) s--
        if (s == e) return null
        val f = PersonalFilter.fold(text.substring(s, e))
        return if (WORD.matches(f)) f else null
    }

    /**
     * The boundary before [word], which ends [text] (the text before the cursor right after the word was committed; a separator after it is allowed).
     * Null when [word] is not found at the end or no boundary precedes it.
     */
    fun beforeWord(text: String, word: String, whole: Boolean): At? {
        if (word.isEmpty()) return null
        var end = text.length
        while (end > 0 && !text[end - 1].isLetterOrDigit() && text.length - end < 3 && text[end - 1] != '\n') end--
        if (end < word.length || !text.regionMatches(end - word.length, word, 0, word.length, ignoreCase = true)) return null
        val start = end - word.length
        if (start > 0 && (text[start - 1].isLetterOrDigit() || text[start - 1] == '\'' || text[start - 1] == '’')) return null   // part of a longer word
        return at(text.substring(0, start), whole)
    }
}
