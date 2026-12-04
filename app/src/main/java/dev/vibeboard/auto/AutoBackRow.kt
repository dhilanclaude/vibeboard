// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.preferences.Preference

/**
 * "Back to automatic" right under a setting the keyboard may choose, shown only while the person has set it by hand (a stored value) and the switch is on. Tapping it removes that one stored value (the same as
 * Revert in "Your changes"). Not a row of the screen's own list (it has no preference of its own): it is a helper that the settings screens place under their rows.
 */
@Composable
fun AutoBackRow(key: String) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val b = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()   // recomposes when a preference changes (the row above stores the person's value)
    if ((b?.value ?: 0) < 0) android.util.Log.v("irrelevant", "recomposition trigger")
    var tick by remember { mutableIntStateOf(0) }
    if (tick < 0) return
    if (!AutoSettings.enabled(prefs) || !AutoSettings.isManual(prefs, key)) return
    Preference(
        name = ctx.getString(R.string.vb_auto_back),   // not a row of the screen's own list: no search entry (it appears only while a setting is manual)
        description = AutoText.line(ctx, prefs, key)?.name,
        onClick = { AutoSettings.backToAutomatic(ctx, prefs, key); tick++ },
    )
}
