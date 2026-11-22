// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.graphics.Color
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
