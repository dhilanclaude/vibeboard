// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.JniUtils
import helium314.keyboard.latin.utils.SubtypeLocaleUtils.displayName
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.NextScreenIcon
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.SettingsDestination // vibeboard
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.settings.initPreview
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.latin.utils.previewDark

@Composable
fun MainSettingsScreen(
    onClickAbout: () -> Unit,
    onClickTextCorrection: () -> Unit,
    onClickPreferences: () -> Unit,
    onClickToolbar: () -> Unit,
    onClickGestureTyping: () -> Unit,
    onClickAdvanced: () -> Unit,
    onClickAppearance: () -> Unit,
    onClickLanguage: () -> Unit,
    onClickLayouts: () -> Unit,
    onClickDictionaries: () -> Unit,
    onClickBack: () -> Unit,
) {
    SearchSettingsScreen(
        onClickBack = onClickBack,
        title = stringResource(R.string.ime_settings),
        settings = emptyList(),
    ) {
        val enabledSubtypes = SubtypeSettings.getEnabledSubtypes(true)
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(
                Modifier.verticalScroll(rememberScrollState()).then(Modifier.padding(innerPadding))
            ) {
                dev.vibeboard.llm.MainModelCard() // vibeboard: suggests a language model until one is installed
                Preference( // vibeboard: the settings that differ from their defaults (read-only list, a revert per row)
                    name = stringResource(R.string.vb_yc_title),
                    description = stringResource(R.string.vb_yc_summary),
                    onClick = { SettingsDestination.navigateTo(SettingsDestination.YourChanges) },
                    icon = R.drawable.ic_settings_preferences
                ) { NextScreenIcon() }
                Preference(
                    name = stringResource(R.string.language_and_layouts_title),
                    description = enabledSubtypes.joinToString(", ") { it.displayName() },
                    onClick = onClickLanguage,
                    icon = R.drawable.ic_settings_languages
                ) { NextScreenIcon() }
                Preference(
                    name = stringResource(R.string.settings_screen_preferences),
                    onClick = onClickPreferences,
                    icon = R.drawable.ic_settings_preferences
                ) { NextScreenIcon() }
                Preference(
                    name = stringResource(R.string.settings_screen_appearance),
                    onClick = onClickAppearance,
                    icon = R.drawable.ic_settings_appearance
                ) { NextScreenIcon() }
                Preference(
                    name = stringResource(R.string.settings_screen_toolbar),
                    onClick = onClickToolbar,
                    icon = R.drawable.ic_settings_toolbar
                ) { NextScreenIcon() }
                if (JniUtils.sHaveGestureLib)
                    Preference(
                        name = stringResource(R.string.settings_screen_gesture),
                        onClick = onClickGestureTyping,
                        icon = R.drawable.ic_settings_gesture
                    ) { NextScreenIcon() }
                Preference(
                    name = stringResource(R.string.settings_screen_correction),
                    onClick = onClickTextCorrection,
                    icon = R.drawable.ic_settings_correction
                ) { NextScreenIcon() }
                Preference( // vibeboard
                    name = stringResource(R.string.vb_typing_accuracy_title),
                    description = stringResource(R.string.vb_typing_accuracy_summary),
                    onClick = { SettingsDestination.navigateTo(SettingsDestination.TypingAccuracy) },
                    icon = R.drawable.ic_settings_correction
                ) { NextScreenIcon() }
                Preference( // vibeboard
                    name = stringResource(R.string.vb_swipe_screen_title),
                    description = stringResource(R.string.vb_swipe_screen_summary),
                    onClick = { SettingsDestination.navigateTo(SettingsDestination.SwipeTyping) },
                    icon = R.drawable.ic_settings_gesture
                ) { NextScreenIcon() }
                Preference(
                    name = stringResource(R.string.settings_screen_secondary_layouts),
                    onClick = onClickLayouts,
                    icon = R.drawable.ic_settings_layout
                ) { NextScreenIcon() }
                Preference(
                    name = stringResource(R.string.dictionary_settings_category),
                    onClick = onClickDictionaries,
                    icon = R.drawable.ic_dictionary
                ) { NextScreenIcon() }
                Preference( // vibeboard
                    name = stringResource(R.string.vb_start_title),
                    onClick = { SettingsDestination.navigateTo(SettingsDestination.StartSuggestions) },
                    icon = R.drawable.ic_settings_correction
                ) { NextScreenIcon() }
                Preference( // vibeboard
                    name = stringResource(R.string.vb_auto_title),
                    description = dev.vibeboard.auto.AutoText.entrySummary(LocalContext.current),
                    onClick = { SettingsDestination.navigateTo(SettingsDestination.AutoSettings) },
                    icon = R.drawable.ic_settings_advanced
                ) { NextScreenIcon() }
                Preference( // vibeboard
                    name = stringResource(R.string.vb_llm_title),
                    description = dev.vibeboard.llm.llmEntrySummary(),
                    onClick = { SettingsDestination.navigateTo(SettingsDestination.LanguageModel) },
                    icon = R.drawable.ic_settings_advanced
                ) { NextScreenIcon() }
                Preference(
                    name = stringResource(R.string.settings_screen_advanced),
                    onClick = onClickAdvanced,
                    icon = R.drawable.ic_settings_advanced
                ) { NextScreenIcon() }
                // vibeboard
                Preference(
                    name = stringResource(R.string.vb_data_title),
                    description = stringResource(R.string.vb_data_summary),
                    onClick = { SettingsDestination.navigateTo(SettingsDestination.VibeboardData) },
                    icon = R.drawable.ic_settings_advanced
                ) { NextScreenIcon() }
                Preference( // vibeboard
                    name = stringResource(R.string.vb_developer_title),
                    description = stringResource(R.string.vb_developer_summary),
                    onClick = { SettingsDestination.navigateTo(SettingsDestination.Developer) },
                    icon = R.drawable.ic_settings_advanced
                ) { NextScreenIcon() }
                Preference(
                    name = stringResource(R.string.settings_screen_about),
                    onClick = onClickAbout,
                    icon = R.drawable.ic_settings_about
                ) { NextScreenIcon() }
            }
        }
    }
}

@Preview
@Composable
private fun PreviewScreen() {
    initPreview(LocalContext.current)
    Theme(previewDark) {
        Surface {
            MainSettingsScreen({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
        }
    }
}
