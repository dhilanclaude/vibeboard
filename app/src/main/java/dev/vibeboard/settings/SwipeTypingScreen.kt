// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.latin.R
import helium314.keyboard.settings.SearchSettingsScreen

/**
 * "Swipe typing": Vibeboard's own swipe typing and what goes with it. The rows are settings of the search ([helium314.keyboard.settings.Setting]s created
 * with the text correction screen's, see createCorrectionSettings), so a result of the search shows them in place and "show in settings" opens this screen.
 */
@Composable
fun SwipeTypingScreen(onClickBack: () -> Unit) {
    val items = listOf(
        R.string.vb_swipe_cat_own,
        VbTypingSettings.PREF_SWIPE_TYPING,
        VbTypingSettings.PREF_SWIPE_PREVIEW_TEXT,
        VbTypingSettings.PREF_SWIPE_PERSONAL,
        VbTypingSettings.PREF_SWIPE_START_MS,
        VbTypingSettings.PREF_SWIPE_START_DISTANCE,
    )
    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_swipe_screen_title), settings = items)
}
