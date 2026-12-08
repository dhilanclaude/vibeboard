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

    /** whether the token [text] (the text back to the last whitespace) starts with "@", "#" or "\\" (after opening brackets or quotes): a handle, a hashtag or a TeX command */
    @JvmStatic fun startsWithHandleSign(text: CharSequence?): Boolean {
        if (text == null) return false
        var i = 0
        while (i < text.length && text[i] in "([{\"'\u201c\u2018") i++
        return i < text.length && (text[i] == '@' || text[i] == '#' || text[i] == '\\')
    }

    /** characters that continue a hashtag across the keyboard's word separators (#first_last) */
    private const val HASHTAG_INSIDE = "_"

    /**
     * For a word [word] that starts right after [textBefore]: '#' when the "#" starts the chunk (after whitespace, an opening bracket or quote, or the start of
     * the text) and only letters, digits or "_" lie between it and the word, and the word starts with a letter ("#1", "#42" are numbers, not tags; a lone "# "
     * heading and a "#" inside a word such as "C#" are no tag either); '@' for a handle or an e-mail address part ([follows]); [NONE] otherwise. A hashtag is
     * its own kind: it is only ever corrected toward other hashtags the user typed, a handle only toward handles.
     */
    @JvmStatic fun kindOf(textBefore: CharSequence?, word: CharSequence?): Char {
        if (follows(textBefore)) return if (textBefore!!.isNotEmpty() && textBefore[textBefore.length - 1] == '\\') '\\' else '@'
        if (word.isNullOrEmpty() || !Character.isLetter(word[0])) return NONE
        return if (hashtagPrefix(textBefore) != null) '#' else sigilBefore(textBefore)
    }

    /** the signs, besides "@" and "#", after which a word is kept by the personal store as the word of that sign ("/" and "!" commands, "$", ":", "." and "-" names) */
    const val LEARN_SIGILS = "/!$:.-"

    /** whether a token of [kind] is protected from correction, splitting and learned capitals: handles, hashtags and TeX commands (other signs only get learned words) */
    @JvmStatic fun isProtected(kind: Char): Boolean = kind == '@' || kind == '#' || kind == '\\'

    /**
     * The sign of one of the [LEARN_SIGILS] that starts the token a word starting after [textBefore] belongs to (the sign stands after whitespace, an opening
     * bracket or quote, or at the start, with only letters, digits and "_" between it and the word), else [NONE]. "and/or", "www.x", "...word" have none.
     */
    @JvmStatic fun sigilBefore(textBefore: CharSequence?): Char {
        if (textBefore == null) return NONE
        var i = textBefore.length - 1
        while (i >= 0) {
            val c = textBefore[i]
            if (LEARN_SIGILS.indexOf(c) >= 0) {
                val before = if (i > 0) textBefore[i - 1] else ' '
                return if (Character.isWhitespace(before) || before in "([{\"'“‘") c else NONE
            }
            if (!(Character.isLetterOrDigit(c) || c in HASHTAG_INSIDE)) return NONE
            i--
        }
        return NONE
    }

    /** the part of the token already typed after its sign [kind] in front of a word that starts after [textBefore] (like [hashtagPrefix] for any of the [LEARN_SIGILS]) */
    @JvmStatic fun sigilPrefix(textBefore: CharSequence?, kind: Char): String? {
        if (textBefore == null || sigilBefore(textBefore) != kind) return null
        var i = textBefore.length - 1
        while (i >= 0 && textBefore[i] != kind) i--
        return if (i >= 0) textBefore.subSequence(i + 1, textBefore.length).toString() else null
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
    @JvmStatic fun namePrefix(textBefore: CharSequence?, kind: Char): String? = when {
        kind == '#' -> hashtagPrefix(textBefore)
        kind == '@' -> usernamePrefix(textBefore)
        kind == '\\' -> backslashPrefix(textBefore)
        else -> sigilPrefix(textBefore, kind)
    }

    /** a TeX command: "" right after a backslash that starts a token (after whitespace, a bracket or the start), else null */
    @JvmStatic fun backslashPrefix(textBefore: CharSequence?): String? {
        if (textBefore == null) return null
        var i = textBefore.length - 1
        while (i >= 0 && textBefore[i] != '\\') { if (!(Character.isLetterOrDigit(textBefore[i]) || textBefore[i] in HASHTAG_INSIDE)) return null; i-- }
        if (i < 0) return null
        val before = if (i > 0) textBefore[i - 1] else ' '
        return if (Character.isWhitespace(before) || before in "([{\"'“‘$") textBefore.subSequence(i + 1, textBefore.length).toString() else null
    }

    /** whether committing with [separator] ends a token of [kind] rather than continuing it ('@': "_.-" continue, '#': only "_") */
    @JvmStatic fun endsToken(separator: String?, kind: Char): Boolean =
        if (kind != '@') separator == null || separator.isEmpty() || !(separator.length == 1 && separator[0] in HASHTAG_INSIDE) else endsHandle(separator)

    /** the characters after the last whitespace of [textBefore] (at most 200): the token in front of a word that starts there */
    @JvmStatic fun tokenBefore(textBefore: CharSequence?): String {
        if (textBefore == null) return ""
        var i = textBefore.length
        val stop = maxOf(0, i - 200)
        while (i > stop && !Character.isWhitespace(textBefore[i - 1])) i--
        return textBefore.subSequence(i, textBefore.length).toString()
    }

    /**
     * The sign right before the cursor when it starts a token (after whitespace, an opening bracket or quote, or at the start of the text): one of "@", "#", a
     * backslash or the [LEARN_SIGILS]; [NONE] otherwise. There the strip offers the words the user has kept after that sign.
     */
    @JvmStatic fun signBeforeCursor(textBefore: CharSequence?): Char {
        if (textBefore == null || textBefore.isEmpty()) return NONE
        val c = textBefore[textBefore.length - 1]
        if (c != '@' && c != '＠' && c != '#' && c != '\\' && LEARN_SIGILS.indexOf(c) < 0) return NONE
        val before = if (textBefore.length > 1) textBefore[textBefore.length - 2] else ' '
        return if (Character.isWhitespace(before) || before in "([{\"'“‘") (if (c == '＠') '@' else c) else NONE
    }
}
