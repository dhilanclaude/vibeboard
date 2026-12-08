// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * The system may start input without an EditorInfo. Nothing is known about that field, so it is treated as a private one: it is made into an editor that asks for no personalized learning and no
 * suggestions, which the whole keyboard already honors (nothing is learned, collected, remembered for the fix message or traced). It must never inherit the state of the field before it.
 */
object UnknownField {
    @JvmStatic fun make(): EditorInfo = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        packageName = ""
    }
}
