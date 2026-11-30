// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.start

import android.content.SharedPreferences
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings

/** Settings of the "start suggestions" for an empty text box and of sliding open the popup, read once per settings load. */
class VbStartSettings(prefs: SharedPreferences) {
    val enabled = prefs.getBoolean(Settings.PREF_VB_START_ENABLED, Defaults.PREF_VB_START_ENABLED)
    /** left, middle, right; blank entries are empty strings */
    val suggestions: List<String> = (1..COUNT).map { prefs.getString(Settings.PREF_VB_START_SUGGESTION_PREFIX + it, "") ?: "" }
    val slideOpensPopup = prefs.getBoolean(Settings.PREF_VB_SLIDE_POPUP, Defaults.PREF_VB_SLIDE_POPUP)
    val slideOpensPopupLetters = prefs.getBoolean(Settings.PREF_VB_SLIDE_POPUP_LETTERS, Defaults.PREF_VB_SLIDE_POPUP_LETTERS)
    /** how far the finger must move from where it went down, in percent of the key's width, to open the menu (SlideOpensPopup.MIN_PERCENT..MAX_PERCENT) */
    val slideOpensPopupPercent = prefs.getInt(Settings.PREF_VB_SLIDE_POPUP_DISTANCE, Defaults.PREF_VB_SLIDE_POPUP_DISTANCE)
        .coerceIn(SlideOpensPopup.MIN_PERCENT, SlideOpensPopup.MAX_PERCENT)

    val configured get() = suggestions.any { it.isNotBlank() }

    companion object {
        const val COUNT = 3
    }
}
