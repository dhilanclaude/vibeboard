// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.preferences

import dev.vibeboard.settings.SwitchRow
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.Constants.Separators
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.getStringResourceOrName
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.settings.dialogs.ReorderDialog
import helium314.keyboard.settings.GetIconOrEmpty

@Composable
fun ReorderSwitchPreference(setting: Setting, default: String) {
    var showDialog by rememberSaveable { mutableStateOf(false) }
    Preference(
        name = setting.title,
        description = setting.description,
        onClick = { showDialog = true },
    )
    if (showDialog) {
        val ctx = LocalContext.current
        val prefs = ctx.prefs()
        val items = prefs.getString(setting.key, default)!!.split(Separators.ENTRY).map {
            val both = it.split(Separators.KV)
            KeyAndState(both.first(), both.last().toBoolean())
        }
        ReorderDialog(
            onConfirmed = { reorderedItems ->
                val value = reorderedItems.joinToString(Separators.ENTRY) { it.name + Separators.KV + it.state }
                prefs.edit { putString(setting.key, value) }
                KeyboardSwitcher.getInstance().setThemeNeedsReload()
            },
            onDismissRequest = { showDialog = false },
            onNeutral = { prefs.edit { remove(setting.key)} },
            neutralButtonText = if (prefs.contains(setting.key)) stringResource(R.string.button_default) else null,
            items = items,
            title = {
                if (setting.key == Settings.PREF_POPUP_KEYS_ORDER) PopupOrderTitle(setting.title) { showDialog = false } // vibeboard
                else Text(setting.title)
            },
            displayItem = { item ->
                var checked by rememberSaveable { mutableStateOf(item.state) }
                val text = item.name.lowercase().getStringResourceOrName("", ctx)
                val actualText = if (text != item.name.lowercase()) text
                    else item.name.lowercase().getStringResourceOrName("popup_keys_", ctx)
                ReorderSwitchItem(actualText, { KeyboardIconsSet.instance.GetIconOrEmpty(item.name) }, checked) { item.state = it; checked = it }
            },
            getKey = { it.name }
        )
    }
}

/** vibeboard: the title of the "popup key order" dialogs, with a pointer to the screen where the menu of a single key is changed ("Long-press menus"); [onLeave] closes the dialog (null: no button, for a screen that should not be left with unsaved changes) */
@Composable
internal fun PopupOrderTitle(title: String, onLeave: (() -> Unit)?) {
    Column {
        Text(title)
        Text(stringResource(R.string.vb_popup_order_note), style = MaterialTheme.typography.bodyMedium)
        if (onLeave != null) TextButton(onClick = { onLeave(); SettingsDestination.navigateTo(SettingsDestination.PopupMenus) }) { Text(stringResource(R.string.vb_popup_order_open)) }
    }
}

/** One row of a reorder dialog: icon, name and switch as ONE switch for TalkBack, 48 dp tall. Also used by the popup order dialog of the subtype screen. */
@Composable
internal fun ReorderSwitchItem(text: String, icon: @Composable () -> Unit, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    SwitchRow(checked, onCheckedChange) {
        icon()
        Text(text, Modifier.weight(1f))
    }
}

private class KeyAndState(var name: String, var state: Boolean)
