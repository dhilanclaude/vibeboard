// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.text.InputType
import helium314.keyboard.latin.utils.InputTypeUtils

/**
 * Learned e-mail addresses in an e-mail field that asked for no suggestions (docs/engine-decoder.md, "Learned addresses in e-mail fields that ask for no suggestions").
 * Many e-mail fields (sign-in forms, the address fields of some apps) set TYPE_TEXT_FLAG_NO_SUGGESTIONS, and the addresses learned with "Learn e-mail addresses"
 * (section 130) were never offered there, where they are typed most: the keyboard showed no strip, or with "Always show suggestions" dictionary words only. In such a field the strip is shown for those addresses alone:
 * no dictionary word, no prediction, no correction, and nothing is learned (the field counts as one whose suggestions are overridden, SettingsValues).
 *
 * Only with "Learn e-mail addresses", "Show suggestions" and personalized suggestions on and a strip that is not hidden; never in a password field, a field that asked
 * for no personalized learning or with "always incognito" (where addresses are not offered in any field). With "Always show suggestions" on (the default) such a field
 * showed dictionary words, and the override made it count as incognito, so the addresses were skipped: there too the strip now shows the addresses alone.
 */
object EmailOnlyStrip {
    /** at most this many addresses (the strip's slots) */
    const val MAX = 3

    @JvmStatic fun applies(inputType: Int, shouldShowSuggestions: Boolean, passwordField: Boolean, noLearning: Boolean, alwaysIncognito: Boolean,
                           learnEmails: Boolean, showSuggestions: Boolean, stripHidden: Boolean, personalizedDicts: Boolean): Boolean =
        inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT
            && InputTypeUtils.isEmailVariation(inputType and InputType.TYPE_MASK_VARIATION)
            && !shouldShowSuggestions && !passwordField && !noLearning && !alwaysIncognito
            && learnEmails && showSuggestions && !stripHidden && personalizedDicts
}
