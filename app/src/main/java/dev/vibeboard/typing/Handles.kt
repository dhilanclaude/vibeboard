// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * Handles: a word typed directly after "@" (no whitespace between) belongs to the "@": a username (@name, @first_last) or the part after the @ of an
 * address (name@example). Such a word is never replaced by a corrector (the keyboard's own, the decoder, learned corrections, automatic I and text
 * replacements), never split into words, and never given learned capitals; completions may still be shown. "@" is neither a word separator nor followed
 * by an automatic space, so typing it starts nothing else. The composing word carries the flag (WordComposer.isVbHandle), set when the word starts or is
 * resumed (InputLogic).
 */
object Handles {
    /** characters looked back for an "@" before the word */
    const val WINDOW = 64

    /** whether a word that starts right after [textBefore] belongs to a handle: an "@" (or a full-width "＠") after the last whitespace of [textBefore] */
    @JvmStatic fun follows(textBefore: CharSequence?): Boolean {
        if (textBefore == null) return false
        var i = textBefore.length - 1
        while (i >= 0) {
            val c = textBefore[i]
            if (c == '@' || c == '＠') return true
            if (Character.isWhitespace(c)) return false
            i--
        }
        return false
    }
}
