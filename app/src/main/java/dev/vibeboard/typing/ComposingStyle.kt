// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.graphics.Color
import android.text.InputType
import helium314.keyboard.latin.settings.SettingsValues
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan

/**
 * Editors draw a default underline under composing text unless the keyboard sends its own style for it (InputConnection contract:
 * text handed to setComposingText that carries spans is used as it is; plain text gets the editor's default composing spans). Some
 * editors (Telegram's chat field) underline every word being typed. With vb_hide_composing_underline the composing text carries an
 * invisible style, a fully transparent background flagged as composing, so the editor has no reason to add its underline.
 * Editors remove spans flagged SPAN_COMPOSING when the text is committed or composing is finished, so nothing is left behind.
 */
object ComposingStyle {
    /** [text] for setComposingText: styled invisibly, unless it carries a composing style already (the autocorrection indicator). */
    @JvmStatic fun style(text: CharSequence): CharSequence {
        if (text.isEmpty() || hasComposingStyle(text)) return text
        val styled = SpannableString(text)
        styled.setSpan(BackgroundColorSpan(Color.TRANSPARENT), 0, styled.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or Spanned.SPAN_COMPOSING)
        return styled
    }

    @JvmStatic fun hasComposingStyle(text: CharSequence): Boolean {
        if (text !is Spanned) return false
        return text.getSpans(0, text.length, Any::class.java).any { text.getSpanFlags(it) and Spanned.SPAN_COMPOSING != 0 }
    }
}

/**
 * Where the composing underline is meaningless (vb_underline_only_in_text): fields that are not ordinary text, URL and e-mail
 * fields, filter and visible-password variations, fields where the app turned suggestions off, and fields where the keyboard does
 * not look up suggestions itself. A URL field that currently holds a search (a space typed, see VbTypingSettings.searchActive)
 * counts as text. Password fields never get composing text from the keyboard's suggestions; they are listed for completeness.
 */
object ComposingUnderline {
    @JvmStatic fun hiddenFor(sv: SettingsValues): Boolean {
        if (sv.mVbTyping.hideComposingUnderline) return true // the user's own switch wins everywhere
        return sv.mVbTyping.underlineOnlyInText && !wantsUnderline(sv)
    }

    private fun wantsUnderline(sv: SettingsValues): Boolean {
        val ia = sv.mInputAttributes
        val type = ia.mInputType
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        // a field where the app asked for no suggestions counts as text only when the keyboard suggests there anyway (SettingsValues.mSuggestionsOverridden)
        if (ia.mIsPasswordField || ((!ia.mShouldShowSuggestions || type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0) && !sv.mSuggestionsOverridden)) return false
        if (!sv.needsToLookupSuggestions()) return false
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_URI -> sv.mVbTyping.searchActive
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_FILTER, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD -> false
            else -> true
        }
    }
}
