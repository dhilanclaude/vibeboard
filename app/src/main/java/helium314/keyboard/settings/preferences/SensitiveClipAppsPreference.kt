// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings.preferences

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import dev.vibeboard.personal.ForegroundApp
import dev.vibeboard.personal.SensitiveClipApps
import helium314.keyboard.latin.R
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.AppsUtils
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.dialogs.ListPickerDialog
import helium314.keyboard.settings.dialogs.ThreeButtonAlertDialog

/** vibeboard: the label of an installed app, null when it is not installed (or not visible to the keyboard) */
private fun appLabel(pm: PackageManager, pkg: String): String? = try {
    pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
} catch (_: Exception) { null }

private fun stored(ctx: Context) = SensitiveClipApps.parse(ctx.prefs().getString(Settings.PREF_VB_CLIP_SENSITIVE_APPS, Defaults.PREF_VB_CLIP_SENSITIVE_APPS))

/**
 * vibeboard: the list of "Ignore the sensitive mark" ([SensitiveClipApps]): the apps whose sensitive mark is kept, each with a box (checked: its sensitive clips stay
 * out of the history). A tap opens a dialog with the list, a remove button per app and "Add app" (the apps with a launcher icon that are not listed yet; an added
 * app starts checked). Nothing is stored before OK. The row's description says how many are checked, or that "Usage access" ([ForegroundApp]) is missing, without
 * which every sensitive clip stays out; the dialog then explains it and opens the system screen where it is granted.
 */
@Composable
fun SensitiveClipAppsPreference(name: String, enabled: Boolean = true) {
    val ctx = LocalContext.current
    val b = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()
    if ((b?.value ?: 0) < 0)
        Log.v("irrelevant", "stupid way to trigger recomposition on preference change")
    val pm = ctx.packageManager
    val current = stored(ctx)
    var showDialog by rememberSaveable { mutableStateOf(false) }
    val checked = current.count { it.checked }
    // read again whenever the screen comes back (from the system screen where the access is granted); no polling
    var access by remember { mutableStateOf(ForegroundApp.hasAccess(ctx)) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) access = ForegroundApp.hasAccess(ctx) }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val listText = if (checked == 0) stringResource(R.string.vb_clip_sensitive_apps_none) else ctx.resources.getQuantityString(R.plurals.vb_clip_sensitive_apps_checked, checked, checked)
    Preference(
        name = name,
        onClick = { showDialog = true },
        enabled = enabled,
        description = if (access) listText else stringResource(R.string.vb_clip_usage_access_missing),
    )
    if (!showDialog) return

    var entries by remember { mutableStateOf(current) }
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val installed = remember { { pkg: String -> appLabel(pm, pkg) != null } }
    ThreeButtonAlertDialog(
        onDismissRequest = { showDialog = false },
        onConfirmed = { ctx.prefs().edit { putString(Settings.PREF_VB_CLIP_SENSITIVE_APPS, SensitiveClipApps.format(entries)) } },
        neutralButtonText = stringResource(R.string.vb_clip_sensitive_apps_add),
        onNeutral = { showPicker = true },
        title = { Text(name) },
        content = {
            Column {
                Text(stringResource(R.string.vb_clip_sensitive_apps_note), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                Text(stringResource(if (access) R.string.vb_clip_usage_access_granted else R.string.vb_clip_usage_access_missing), style = MaterialTheme.typography.bodyMedium,
                    color = if (access) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error, modifier = Modifier.testTag("vb_clip_usage_access_state"))
                if (!access) {
                    Text(stringResource(R.string.vb_clip_usage_access_why), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                    TextButton({ ForegroundApp.openGrant(ctx) }, modifier = Modifier.testTag("vb_clip_usage_access_grant")) { Text(stringResource(R.string.vb_clip_usage_access_grant)) }
                }
                LazyColumn {
                    items(SensitiveClipApps.shown(entries, installed), key = { it.pkg }) { e ->
                        val label = appLabel(pm, e.pkg)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().testTag("vb_clip_sensitive_app_${e.pkg}")
                                .clickable(role = Role.Checkbox) { entries = SensitiveClipApps.toggled(entries, e.pkg, !e.checked) },
                        ) {
                            Checkbox(checked = e.checked, onCheckedChange = null)
                            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(label ?: e.pkg, style = MaterialTheme.typography.bodyLarge)
                                Text(if (label != null) e.pkg else stringResource(R.string.vb_clip_sensitive_apps_not_installed), style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton({ entries = SensitiveClipApps.removed(entries, e.pkg) }) {
                                Icon(painterResource(R.drawable.ic_bin), stringResource(R.string.delete))
                            }
                        }
                    }
                }
            }
        },
    )
    if (showPicker) {
        val apps = remember {
            try { AppsUtils.getPackagesWithNameAndIcon(pm) } catch (_: Exception) { emptyList() }
                .filter { (pkg, _, _) -> pkg != ctx.packageName && entries.none { it.pkg == pkg } }
                .sortedBy { it.second.lowercase() }
        }
        ListPickerDialog(
            onDismissRequest = { showPicker = false },
            items = apps,
            onItemSelected = { entries = SensitiveClipApps.added(entries, it.first); showPicker = false },
            title = { Text(stringResource(R.string.vb_clip_sensitive_apps_add)) },
            getItemName = { it.second },
            showRadioButtons = false,
        )
    }
}
