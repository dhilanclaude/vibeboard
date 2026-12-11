// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.semantics.clearAndSetSemantics
import helium314.keyboard.settings.preferences.LocalChoiceSink
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.LocalInSearchResults
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.SettingsDestination
import helium314.keyboard.settings.preferences.Preference

/**
 * "Your changes": every setting whose value differs from its current default (see [YourChanges] for what is listed and what a revert does). A tap on a row shows the setting on its screen
 * (the same "show in settings" jump as a search result: the route is the one the screens' row lists give), the button on a row reverts that one setting after a confirmation, and
 * "Revert all" reverts every listed setting after a stronger one. Nothing here changes a setting by itself.
 */
@Composable
fun YourChangesScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    @Suppress("UNUSED_VARIABLE") val changed = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()?.value // composed again when a preference changed
    var reverts by remember { mutableIntStateOf(0) }
    val container = SettingsActivity.settingsContainer
    val rows = remember(changed, reverts) {
        YourChanges.list(container, prefs).sortedWith(compareBy({ YourChanges.screenTitle(ctx, it.route).orEmpty().lowercase() }, { it.title.lowercase() }))
    }
    // The words of a list setting are the ones its own row shows: each listed list setting's own row is composed once, out of sight (zero size, no semantics), and reports the label and the stored
    // value of its entries through LocalChoiceSink; the rows below are composed after it in the same pass and read the result. (Kept for the life of the screen: the entries do not change.)
    val choices = remember { HashMap<String, List<Pair<String, Any>>>() }
    var confirmKey by remember { mutableStateOf<String?>(null) }
    var confirmAll by remember { mutableStateOf(false) }
    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_yc_title), settings = emptyList()) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(Modifier.verticalScroll(rememberScrollState()).then(Modifier.padding(innerPadding))) {
                Text(stringResource(R.string.vb_yc_intro), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
                if (rows.isEmpty() && dev.vibeboard.auto.AutoSettings.chosenRows(prefs).isEmpty())
                    Text(stringResource(R.string.vb_yc_none), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyLarge)
                Box(Modifier.size(0.dp).clearAndSetSemantics { }) {
                    CompositionLocalProvider(LocalInSearchResults provides true, LocalChoiceSink provides { k, items -> choices[k] = items }) {
                        for (row in rows) if (!(row.yours is Boolean && row.default is Boolean)) container[row.key]?.Preference()
                    }
                }
                // the rows are not search results, but they must not take part in a jump either: the request is for the screen that opens (the title is the same)
                CompositionLocalProvider(LocalInSearchResults provides true) {
                    for (row in rows) {
                        Preference(
                            name = row.title,
                            description = stringResource(R.string.vb_yc_on_screen, YourChanges.screenTitle(ctx, row.route).orEmpty()) + "\n" +
                                stringResource(R.string.vb_yc_values, YourChanges.words(ctx, row.key, row.yours, choices), YourChanges.words(ctx, row.key, row.default, choices, asDefault = true)),
                            onClick = { SettingsDestination.navigateTo(row.route, row.title) },
                        ) {
                            TextButton(onClick = { confirmKey = row.key }) { Text(stringResource(R.string.vb_yc_revert)) }
                        }
                    }
                }
                if (rows.size > 1)
                    TextButton(onClick = { confirmAll = true }, Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { Text(stringResource(R.string.vb_yc_revert_all, rows.size)) }
                ChosenGroup(ctx, prefs, changed, reverts) { reverts++ }
            }
        }
    }
    val one = rows.firstOrNull { it.key == confirmKey }
    if (one != null)
        AlertDialog(
            onDismissRequest = { confirmKey = null },
            title = { Text(one.title) },
            text = { Text(stringResource(R.string.vb_yc_revert_confirm, YourChanges.words(ctx, one.key, one.yours, choices), YourChanges.words(ctx, one.key, one.default, choices, asDefault = true))) },
            confirmButton = { TextButton(onClick = {
                confirmKey = null
                YourChanges.revert(ctx, prefs, listOf(one)); reverts++
                Toast.makeText(ctx, R.string.vb_yc_reverted, Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.vb_yc_revert_button)) } },
            dismissButton = { TextButton(onClick = { confirmKey = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    if (confirmAll)
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text(stringResource(R.string.vb_yc_revert_all_title)) },
            text = { Text(ctx.resources.getQuantityString(R.plurals.vb_yc_revert_all_confirm, rows.size, rows.size)) },
            confirmButton = { TextButton(onClick = {
                confirmAll = false
                YourChanges.revert(ctx, prefs, rows); reverts++
                Toast.makeText(ctx, R.string.vb_yc_reverted, Toast.LENGTH_SHORT).show()
            }) { Text(stringResource(R.string.vb_yc_revert_all_button)) } },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text(stringResource(android.R.string.cancel)) } },
        )
}

/**
 * "Chosen by the keyboard": the automatic settings whose value in effect is not the default (AutoSettings.chosenRows; reading stores nothing). "Keep as my setting" stores the value as the person's
 * own, as a manual change would; "Why?" opens the automatic settings screen.
 */
@Composable
private fun ChosenGroup(ctx: android.content.Context, prefs: android.content.SharedPreferences, changed: Any?, reverts: Int, onKept: () -> Unit) {
    val chosen = remember(changed, reverts) { dev.vibeboard.auto.AutoSettings.chosenRows(prefs) }
    // the heading is shown even while nothing is chosen, so that the settings search can open the group in every state (the jump finds it by its title)
    Text(stringResource(R.string.vb_yc_auto_title), helium314.keyboard.settings.jumpModifier(stringResource(R.string.vb_yc_auto_title)).padding(start = 16.dp, end = 16.dp, top = 16.dp), style = MaterialTheme.typography.titleSmall)
    if (chosen.isEmpty()) {
        Text(stringResource(R.string.vb_yc_auto_none), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
        return
    }
    Text(stringResource(R.string.vb_yc_auto_intro), Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
    CompositionLocalProvider(LocalInSearchResults provides true) {
        for (r in chosen) {
            val line = dev.vibeboard.auto.AutoText.line(ctx, prefs, r.key) ?: continue
            Preference(name = line.name, description = stringResource(R.string.vb_yc_auto_value, line.current) + (line.reason?.let { "\n$it" } ?: ""), onClick = { })
            val keepDesc = stringResource(R.string.vb_yc_auto_keep_desc, line.name)
            val whyDesc = stringResource(R.string.vb_yc_auto_why_desc, line.name)
            androidx.compose.foundation.layout.Row(Modifier.padding(horizontal = 12.dp)) {
                TextButton(onClick = {
                    if (dev.vibeboard.auto.AutoSettings.keepOne(ctx, prefs, r.key)) { Toast.makeText(ctx, R.string.vb_yc_auto_kept, Toast.LENGTH_SHORT).show(); onKept() }
                }, modifier = Modifier.semantics { contentDescription = keepDesc }) { Text(stringResource(R.string.vb_yc_auto_keep)) }
                TextButton(onClick = { SettingsDestination.navigateTo(SettingsDestination.AutoSettings, line.name) }, modifier = Modifier.semantics { contentDescription = whyDesc }) { Text(stringResource(R.string.vb_yc_auto_why)) }
            }
        }
    }
}
