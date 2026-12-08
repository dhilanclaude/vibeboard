// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.dialogs.SliderDialog
import helium314.keyboard.settings.preferences.Preference

/**
 * The swipe start allowance (vb_swipe_start_ms) as a slider in milliseconds, 0 = off. It still stores what the old choice stored ("off" or the number as
 * text, see [VbTypingSettings.swipeStartToStored]), so that every old value reads as itself and an older build still reads 150, 200 and 300.
 */
@Composable
fun SwipeStartAllowancePreference(setting: Setting) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val b = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()
    if ((b?.value ?: 0) < 0) helium314.keyboard.latin.utils.Log.v("irrelevant", "triggers recomposition on preference change")
    val current = VbTypingSettings.swipeStartMs(prefs)
    var showDialog by rememberSaveable { mutableStateOf(false) }
    @Composable fun text(ms: Int) = if (ms <= 0) stringResource(R.string.vb_swipe_start_off) else stringResource(R.string.vb_swipe_start_ms_value, ms)
    Preference(name = setting.title, onClick = { showDialog = true }, description = (setting.description ?: "") + "\n" + text(current))
    if (showDialog)
        SliderDialog(
            onDismissRequest = { showDialog = false },
            label = setting.title,
            onDone = { prefs.edit { putString(VbTypingSettings.PREF_SWIPE_START_MS, VbTypingSettings.swipeStartToStored(it.toInt())) } },
            initialValue = current.toFloat(),
            range = 0f..VbTypingSettings.SWIPE_START_MAX_MS.toFloat(),
            positionString = { text(it.toInt()) },
            showDefault = true,
            onDefault = { prefs.edit { remove(VbTypingSettings.PREF_SWIPE_START_MS) } },
            intermediateSteps = VbTypingSettings.SWIPE_START_MAX_MS / VbTypingSettings.SWIPE_START_STEP_MS - 1,
        )
}
