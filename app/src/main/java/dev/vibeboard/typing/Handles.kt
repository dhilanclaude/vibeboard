// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
& (no whitespace between) belongs to the "@": a username (@name, @first_last) or the part after the @ of an
 * address (name@example). Such a word is never replaced by a corrector (the keyboard's own, the decoder, learned corrections, automatic I and text
 * replacements), never split into words, and never given learned capitals; completions may still be shown. "@" is neither a word separator nor followed
 * by an automatic space, so typing it starts nothing else. The composing word carries the flag (WordComposer.isVbHandle), set when the word starts or is
 * resumed (InputLogic). A word directly after a backslash (a TeX command) is treated the same way.
 */
/**
 * Hashtags and channel names ("#tag") are treated the same way as handles, as a kind of their own ([kindOf]): the "#" joins the following letters into one token,
 * which is never autocorrected, split or given learned capitals; kept by the personal store as "#" + the name; corrected or completed only toward other "#" tokens
 * the user typed before (and a "@" token only toward "@" tokens). Left alone: "#" before a digit ("#1"), a "#" followed by a space (a heading), "#" inside a word.
 */
object Handles {
    /** characters looked back for an "@" before the word */
    const val WINDOW = 64

    /** whether a word that starts right after [textBefore] belongs to a handle: an "@" (or a full-width "＠") after the last whitespace of [textBefore] */
    @JvmStatic fun follows(textBefore: CharSequence?): Boolean {
        if (textBefore == null) return false
        if (textBefore.isNotEmpty() && textBefore[textBefore.length - 1] == '\\') return true // a word right after a backslash is a LaTeX or TeX command (\iff, \mapsto): not corrected, not split
        var i = textBefore.length - 1
        while (i >= 0) {
            val c = textBefore[i]
            if (c == '@' || c == '＠') return true
            if (Character.isWhitespace(c)) return false
            i--
        }
        return false
    }

    /** characters that continue a handle across the keyboard's word separators (@first_last, @first.last, @first-last) */
    private const val INSIDE = "_.-"

    /**
     * For a word that starts right after [textBefore]: the part of a username already typed in front of it ("" right after the "@", "john_" in "@john_|"),
     * when the "@" starts the chunk (after whitespace, an opening bracket or quote, or the start of the text) and everything between it and the word is
     * letters, digits or [INSIDE]; null otherwise (no handle, or the part after the @ of an address such as name@example, which is protected but not learned).
     */
    @JvmStatic fun usernamePrefix(textBefore: CharSequence?): String? {
        if (textBefore == null) return null
        var i = textBefore.length - 1
        while (i >= 0) {
            val c = textBefore[i]
            if (c == '@' || c == '＠') {
                val before = if (i > 0) textBefore[i - 1] else ' '
                return if (Character.isWhitespace(before) || before in "([{\"'“‘") textBefore.subSequence(i + 1, textBefore.length).toString() else null
            }
            if (!(Character.isLetterOrDigit(c) || c in INSIDE)) return null
            i--
        }
        return null
    }

    /** whether committing with [separator] ends the handle being typed (a space, punctuation, Enter) rather than continuing it ("_", ".", "-") */
    @JvmStatic fun endsHandle(separator: String?): Boolean = separator == null || separator.isEmpty() || !(separator.length == 1 && separator[0] in INSIDE)

    /** [kindOf]'s answer when the word belongs to no handle or hashtag */
    const val NONE = '\u0000'

    /** characters that continue a hashtag across the keyboard's word separators (#first_last) */
    private const val HASHTAG_INSIDE = "_"

    /**
     * For a word [word] that starts right after [textBefore]: '#' when the "#" starts the chunk (after whitespace, an opening bracket or quote, or the start of
     * the text) and only letters, digits or "_" lie between it and the word, and the word starts with a letter ("#1", "#42" are numbers, not tags; a lone "# "
     * heading and a "#" inside a word such as "C#" are no tag either); '@' for a handle or an e-mail address part ([follows]); [NONE] otherwise. A hashtag is
     * its own kind: it is only ever corrected toward other hashtags the user typed, a handle only toward handles.
     */
    @JvmStatic fun kindOf(textBefore: CharSequence?, word: CharSequence?): Char {
        if (follows(textBefore)) return '@'
        if (word.isNullOrEmpty() || !Character.isLetter(word[0])) return NONE
        return if (hashtagPrefix(textBefore) != null) '#' else NONE
    }

    /** the part of a hashtag already typed in front of a word that starts after [textBefore] ("" right after the "#"), or null if the word is no part of a hashtag */
    @JvmStatic fun hashtagPrefix(textBefore: CharSequence?): String? {
        if (textBefore == null) return null
        var i = textBefore.length - 1
        while (i >= 0) {
            val c = textBefore[i]
            if (c == '#') {
                val before = if (i > 0) textBefore[i - 1] else ' '
                return if (Character.isWhitespace(before) || before in "([{\"'“‘") textBefore.subSequence(i + 1, textBefore.length).toString() else null
            }
            if (!(Character.isLetterOrDigit(c) || c in HASHTAG_INSIDE)) return null
            i--
        }
        return null
    }

    /** the name part typed in front of the word for a token of [kind] ('@': [usernamePrefix], '#': [hashtagPrefix]) */
    @JvmStatic fun namePrefix(textBefore: CharSequence?, kind: Char): String? = if (kind == '#') hashtagPrefix(textBefore) else usernamePrefix(textBefore)

    /** whether committing with [separator] ends a token of [kind] rather than continuing it ('@': "_.-" continue, '#': only "_") */
    @JvmStatic fun endsToken(separator: String?, kind: Char): Boolean =
        if (kind == '#') separator == null || separator.isEmpty() || !(separator.length == 1 && separator[0] in HASHTAG_INSIDE) else endsHandle(separator)
}
