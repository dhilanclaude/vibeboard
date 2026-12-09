// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import java.util.Locale

/**
 * The automatic (weak) space: a real space that InputLogic inserts after a tapped suggestion (vb_space_after_pick) and after a
 * sentence mark that follows a word (vb_autospace_immediate), in the WEAK space state.
 * [consume] tells at the start of every key event whether the last thing that happened is still such an automatic space, so
 * that a typed space is never mistaken for it.
 */
class AutoSpace {
    private var armed = NONE

    /** the space was inserted after a tapped suggestion */
    fun armPick() { armed = PICK }
    /** the space was inserted after a swiped word: Backspace right after removes the word as well */
    fun armSwipe() { armed = SWIPE }
    val isSwipe get() = armed == SWIPE

    /** the space was inserted after a punctuation mark */
    fun armMark() { armed = MARK }

    fun disarm() { armed = NONE }

    /** PICK or MARK if the space in front of the cursor is an automatic one (and nothing else happened since), else NONE; forgets it either way */
    fun consume(spaceStateIsWeak: Boolean): Int {
        val kind = if (spaceStateIsWeak) armed else NONE
        armed = NONE
        return kind
    }

    companion object {
        const val NONE = 0
        const val PICK = 1
        const val MARK = 2
        const val SWIPE = 3

        /** marks that replace the automatic space (the mark goes against the word) */
        private const val REMOVING_MARKS = ".,;:!?)]}"

        /** marks that get an automatic space right after them when they follow a word */
        private const val IMMEDIATE_MARKS = ".,;:!?"

        fun isSwapMark(codePoint: Int) = codePoint > 0 && codePoint < 128 && REMOVING_MARKS.indexOf(codePoint.toChar()) >= 0

        fun isImmediateMark(codePoint: Int) = codePoint > 0 && codePoint < 128 && IMMEDIATE_MARKS.indexOf(codePoint.toChar()) >= 0

        /** emoji and URL and email fields keep HeliBoard's phantom space */
        fun usesRealSpace(sv: SettingsValues, picked: SuggestedWordInfo) =
            sv.mVbTyping.spaceAfterPick && !picked.isEmoji && sv.mVbTyping.treatsAsOrdinaryText(sv.mInputAttributes.mInputType)
    }
}

/** Exceptions to HeliBoard's automatic space after punctuation (setting vb_autospace_exceptions). */
object AutospaceExceptions {
    private val DOMAIN_ENDINGS = setOf("com", "org", "net", "edu", "gov", "io")

    private fun isSingleLetterWord(word: String) = word.isNotEmpty() && word.codePointCount(0, word.length) == 1 && Character.isLetter(word.codePointAt(0))

    // "content", "intent" and "market" are ordinary words ("Content: ..."): their colon gets the usual space, which is taken away again when "//" follows (InputLogic.vbJoinSchemeSlashes)
    private val SCHEMES = setOf("http", "https", "ftp", "ftps", "sftp", "ws", "wss", "file", "ssh", "git", "mailto", "tel", "sms", "geo")

    /** a word that can be the scheme of an address (letters first, then letters, digits, plus, period, hyphen): "myapp" before the "://" of "myapp://open" */
    fun looksLikeScheme(word: String) = SCHEME_SHAPE.matches(word)
    private val SCHEME_SHAPE = Regex("[A-Za-z][A-Za-z0-9+.-]{0,31}")

    /**
     * [before] is the text up to the cursor. True when it ends with "scheme: /": the person typed a scheme, its colon (the keyboard added a space after it) and the first slash. The second slash
     * then takes the space away, so that "myapp: /" + "/" reads "myapp://".
     */
    fun joinsSchemeSlashes(before: String): Boolean = before.length >= 4 && before.endsWith(": /") && before[before.length - 4].isLetterOrDigit()

    /** no space after the period of "e.g.", "i.e.", "J.R.R." and "a.b.c", nor after the colon of a web address's scheme ("https:" before "//") */
    fun noSpaceAfter(typedWordBeforeMark: String, codePoint: Int) =
        (codePoint == '.'.code && isSingleLetterWord(lastSegment(typedWordBeforeMark))) || (codePoint == ':'.code && typedWordBeforeMark.lowercase(Locale.ROOT) in SCHEMES) ||
            ((codePoint == '.'.code || codePoint == ','.code || codePoint == ';'.code) && isNumberAddress(typedWordBeforeMark))

    private val NUMBER_SCHEMES = setOf("geo", "tel", "sms")

    /** the numbers of "geo:48.1,11.5", "tel:+1-555-0100" and "sms:5551234": a period, comma or semicolon inside them is part of the address (the token is typed so far, URL detection on keeps the scheme in it) */
    fun isNumberAddress(token: String): Boolean {
        val i = token.indexOf(':')
        if (i <= 0 || token.substring(0, i).lowercase(Locale.ROOT) !in NUMBER_SCHEMES) return false
        val rest = token.substring(i + 1)
        return rest.isNotEmpty() && rest.last().isDigit() && rest.all { it.isDigit() || it in "+-.,;=*#()" }
    }

    /**
     * With "URL detection" on, a letter typed right after a period restarts the word from the start of the token, so the word before the next
     * period is "e.g" and not "g": the single letter is the part after the last period.
     */
    fun lastSegment(word: String) = word.substringAfterLast('.')

    /** URL schemes that are no word of the dictionary: typed in full ("https") they are never corrected to a word ("http") */
    private val TYPED_SCHEMES = setOf("https", "ftps", "sftp")
    /** schemes that are also words or likely typos of words ("tel", "file", "market", "content"): left alone only when the colon is what ends the word */
    private val TYPED_SCHEMES_BEFORE_COLON = setOf("ftp", "mailto", "tel", "sms", "geo", "file", "content", "intent", "market")
    fun isTypedScheme(word: String, separator: String? = null): Boolean {
        val w = word.lowercase(Locale.ROOT)
        return w in TYPED_SCHEMES || (separator == ":" && w in TYPED_SCHEMES_BEFORE_COLON)
    }

    /**
     * A period that follows no word (nothing, a space typed twice, another mark such as an opening bracket) gets no automatic space while the
     * switch vb_autospace_skip_single_letter is on (the default, as in HeliBoard, where the automatic space only ever follows a word). Off: it gets one.
     */
    fun spaceAfterBarePeriod(skipSwitchOn: Boolean, wasComposingWord: Boolean, swappedPickSpace: Boolean, codePoint: Int) =
        !skipSwitchOn && codePoint == '.'.code && !wasComposingWord && !swappedPickSpace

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
