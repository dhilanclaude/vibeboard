// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.content.SharedPreferences
import android.view.textservice.SuggestionsInfo

/**
 * The spell-checker service answers apps that ask whether a word is misspelled; apps draw the red underline from those answers.
 * With vb_spellcheck_underline off (the default) every answer is "no typo".
 */
object VbSpellcheck {
    fun underlineEnabled(prefs: SharedPreferences) =
        prefs.getBoolean(VbTypingSettings.PREF_SPELLCHECK_UNDERLINE, VbTypingSettings.DEFAULT_SPELLCHECK_UNDERLINE)

    /** the word is known, nothing to suggest: apps draw nothing */
    fun noTypo() = SuggestionsInfo(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, emptyArray())
}
