// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.start

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.dialogs.TextInputDialog
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.SwitchPreference

/** "Start suggestions": the three suggestions shown above the keyboard while the text box is empty. */
@Composable
fun StartSuggestionsScreen(onClickBack: () -> Unit) {
    val prefs = LocalContext.current.prefs()
    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_start_title), settings = emptyList()) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
            SwitchPreference(
                name = stringResource(R.string.vb_start_enabled),
                key = Settings.PREF_VB_START_ENABLED,
                default = Defaults.PREF_VB_START_ENABLED,
                description = stringResource(R.string.vb_start_enabled_summary),
            )
            val labels = listOf(R.string.vb_start_left, R.string.vb_start_middle, R.string.vb_start_right)
            for (i in 1..VbStartSettings.COUNT) {
                val key = Settings.PREF_VB_START_SUGGESTION_PREFIX + i
                var text by remember { mutableStateOf(prefs.getString(key, "") ?: "") }
                var show by rememberSaveable { mutableStateOf(false) }
                Preference(
                    name = stringResource(labels[i - 1]),
                    description = text.ifBlank { stringResource(R.string.vb_start_not_set) },
                    onClick = { show = true },
                )
                if (show) TextInputDialog(
                    onDismissRequest = { show = false },
                    onConfirmed = { text = it; prefs.edit { putString(key, it) } },
                    title = { Text(stringResource(labels[i - 1])) },
                    description = { Text(stringResource(R.string.vb_start_dialog_info)) },
                    initialText = text,
                    checkTextValid = { true }, // empty clears the suggestion
                )
            }
        }
    }
}
