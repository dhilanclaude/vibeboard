// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.preferences

import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.Links
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.htmlToAnnotated
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.withHtmlLink
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.dialogs.InfoDialog
import androidx.core.content.edit
import helium314.keyboard.latin.dictionary.DictionaryInfoUtils

@Composable
fun SwitchPreference(
    setting: Setting,
    default: Boolean,
    enabled: Boolean = true, // vibeboard: false grays the row
    note: String? = null, // vibeboard: a line that starts the description (why the row is grayed)
    allowCheckedChange: (Boolean) -> Boolean = { true },
    onCheckedChange: (Boolean) -> Unit = { }
) {
    // vibeboard ("Let the keyboard choose"): a setting it controls shows what is in effect (the stored default stays the literal) and has "Back to automatic" under it while it is the person's own
    val auto = setting.key in dev.vibeboard.auto.AutoSettings.KEYS
    androidx.compose.foundation.layout.Column {
        SwitchPreference(
            name = setting.title,
            description = if (note != null) note + (setting.description?.let { "\n" + it } ?: "") else setting.description,
            key = setting.key,
            default = default,
            enabled = enabled,
            allowCheckedChange = allowCheckedChange,
            shown = if (auto) dev.vibeboard.auto.AutoSettings.shownFlag(LocalContext.current.prefs(), setting.key, default) else null,
            onCheckedChange = onCheckedChange
        )
        if (auto) dev.vibeboard.auto.AutoBackRow(setting.key)
    }
}

@Composable
fun SwitchPreference(
    name: String,
    modifier: Modifier = Modifier,
    key: String,
    default: Boolean,
    description: String? = null,
    enabled: Boolean = true, // vibeboard: false grays the row
    allowCheckedChange: (Boolean) -> Boolean = { true }, // true means ok, usually for showing some dialog
    shown: Boolean? = null, // vibeboard: what is in effect while nothing is stored (an automatic setting): the thumb shows it; [default] stays the literal stored default
    onCheckedChange: (Boolean) -> Unit = { },
) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val b = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()
    if ((b?.value ?: 0) < 0)
        Log.v("irrelevant", "stupid way to trigger recomposition on preference change")
    var value = prefs.getBoolean(key, shown ?: default)
    fun switched(newValue: Boolean) {
        if (!allowCheckedChange(newValue)) {
            value = !newValue
            return
        }
        value = newValue
        prefs.edit { putBoolean(key, newValue) }
        onCheckedChange(newValue)
    }
    Preference(
        name = name,
        onClick = { switched(!value) },
        modifier = modifier,
        description = description,
        enabled = enabled,
        switchChecked = value,
    ) {
        Switch(
            enabled = enabled,
            checked = value,
            onCheckedChange = null,
        )
    }
}

@Composable
fun SwitchPreferenceWithEmojiDictWarning(setting: Setting, default: Boolean) {
    val context = LocalContext.current
    var showWarningDialog by rememberSaveable { mutableStateOf(false) }
    val hasEmojiDict = DictionaryInfoUtils.getLocalesWithEmojiDicts(context).isNotEmpty()
    SwitchPreference(setting, default && hasEmojiDict) { showWarningDialog = it && !hasEmojiDict }
    if (showWarningDialog) {
        // emoji_dictionary_required contains "%s" since we didn't supply a formatArg
        val link = stringResource(R.string.dictionary_link_text).withHtmlLink(Links.DICTIONARY_URL + Links.DICTIONARY_DOWNLOAD_SUFFIX.replace("raw", "src")
            + Links.DICTIONARY_EMOJI_CLDR_SUFFIX)
        val message = stringResource(R.string.emoji_dictionary_required, link)
        InfoDialog(message.htmlToAnnotated(), onDismissRequest = { showWarningDialog = false })
    }
}
