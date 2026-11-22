// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.utils.InputTypeUtils
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import java.util.Locale

/**
 * The automatic space after tapping a suggestion (setting vb_space_after_pick): a real space, in InputLogic's WEAK space state.
 * [consume] tells at the start of every key event whether the last thing that happened is still such a pick, so that
 * a typed space is never mistaken for it.
 */
class SpaceAfterPick {
    private var armed = false

    fun arm() { armed = true }
    fun disarm() { armed = false }

    /** true if the space in front of the cursor is the automatic space of a pick; forgets the pick either way */
    fun consume(spaceStateIsWeak: Boolean): Boolean {
        val active = armed && spaceStateIsWeak
        armed = false
        return active
    }

    companion object {
        /** marks that replace the automatic space (the mark goes against the word) */
        private const val MARKS = ".,!?:;)]}"

        fun isSwapMark(codePoint: Int) = codePoint > 0 && codePoint < 128 && MARKS.indexOf(codePoint.toChar()) >= 0

        /** emoji and URL and email fields keep HeliBoard's phantom space */
        fun usesRealSpace(sv: SettingsValues, picked: SuggestedWordInfo) =
            sv.mVbTyping.spaceAfterPick && !picked.isEmoji && !InputTypeUtils.isUriOrEmailType(sv.mInputAttributes.mInputType)
    }
}

/** Exceptions to HeliBoard's automatic space after punctuation (setting vb_autospace_exceptions). */
object AutospaceExceptions {
    private val DOMAIN_ENDINGS = setOf("com", "org", "net", "edu", "gov", "io")

    private fun isSingleLetterWord(word: String) = word.isNotEmpty() && word.codePointCount(0, word.length) == 1 && Character.isLetter(word.codePointAt(0))

    /** no space after the period of "e.g.", "i.e.", "J.R.R." and "a.b.c" */
    fun noSpaceAfter(typedWordBeforeMark: String, codePoint: Int) = codePoint == '.'.code && isSingleLetterWord(typedWordBeforeMark)

    fun isDomainEnding(word: String) = word.lowercase(Locale.ROOT) in DOMAIN_ENDINGS

    /**
     * [textBefore] is the end of the text before the cursor, [wordAndSeparator] the word that was just committed and the
     * separator after it. If it looks like `google. com ` (a letter or digit, a period, the automatic space, the word),
     * returns what to commit again in place of ` com `, else null.
     */
    fun rejoined(textBefore: String, wordAndSeparator: String): String? {
        val n = wordAndSeparator.length
        if (textBefore.length < n + 3 || !textBefore.endsWith(wordAndSeparator)) return null
        val spaceIndex = textBefore.length - n - 1
        if (textBefore[spaceIndex] != ' ' || textBefore[spaceIndex - 1] != '.' || !textBefore[spaceIndex - 2].isLetterOrDigit()) return null
        return wordAndSeparator
    }
}
