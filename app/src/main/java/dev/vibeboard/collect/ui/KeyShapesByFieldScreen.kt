// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.vibeboard.collect.FieldLearn
import dev.vibeboard.collect.FieldTable
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.FieldShapes
import dev.vibeboard.settings.KeyTargets
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.preferences.SwitchPreference

/**
 * "Key shapes by field type" (Settings > Typing accuracy) as ONE TABLE: a row per kind of text field, a column per switch (learned key shapes, shift with typing, learn key positions,
 * learn words), a compact checkbox in each cell. All the logic of a cell (state, tap, reset) is [FieldTable]; the switches, their stored keys and their defaults are [FieldShapes.rows]
 * (the defaults are what the keyboard did before this page existed: docs/engine-decoder.md, "Key shapes by field type").
 *
 * Phone portrait: the four cells are 52 dp wide and 48 dp high (the touch target), the row name takes the rest and wraps; the headers are short words that wrap. Each cell announces
 * "row, column, state" to a screen reader.
 */
@Composable
fun KeyShapesByFieldScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    remember { VbCollect.init(ctx) } // the settings can be opened before the keyboard has ever been shown
    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_key_shapes_title), settings = emptyList()) {
        Scaffold(contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)) { innerPadding ->
            Column(Modifier.verticalScroll(rememberScrollState()).then(Modifier.padding(innerPadding))) {
                val prefs = ctx.prefs()
                @Suppress("UNUSED_VARIABLE") val changes = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()?.value // composed again when a preference changed
                var version by remember { mutableIntStateOf(0) }   // composed again after the table changed it
                @Suppress("UNUSED_VARIABLE") val seen = version
                var pending by remember { mutableStateOf<FieldShapes.Row?>(null) }   // the row whose "Learn words" waits for the strong warning's confirm button
                var askReset by remember { mutableStateOf(false) }
                val keyOn = KeyTargets.mode(prefs) != "off"  // the same rule as the rows of Typing accuracy: the keys that move need the key targets
                fun changed() { version++; VbCollect.refreshConfig(ctx) }

                Text(stringResource(R.string.vb_key_shapes_intro), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)

                Legend(keyOn)

                HeaderRow()
                for (row in FieldTable.rows) {
                    val name = stringResource(rowName(row))
                    Row(helium314.keyboard.settings.jumpModifier(name).fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) { // (jumpModifier: "show in settings" lights the row up)
                        Box(Modifier.weight(1f).padding(end = 4.dp).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) { Text(name, style = MaterialTheme.typography.bodyMedium) }
                        for (col in FieldTable.Col.values()) {
                            val enabled = col != FieldTable.Col.SHIFT || keyOn
                            // the state is read HERE, in the scope that is composed again after a tap, and given to the cell: a cell that read the preference itself got parameters that never
                            // changed (the same preferences, row, column, a lambda), so Compose skipped it and the box kept showing its old state until the page was opened again
                            val on = FieldTable.isOn(row, col, prefs)
                            Cell(name, row, col, enabled, on) {
                                if (FieldTable.tap(prefs, row, col, confirmed = false)) changed() else pending = row
                            }
                        }
                    }
                }

                // "Move keys in address-bar searches" (on by default): what the web-address row's "Shift with typing" box leaves to the searches typed in an address bar; "Reset to defaults" below covers it
                SwitchPreference(stringResource(R.string.vb_url_search_moves_title), key = dev.vibeboard.engine.KeyPriors.URL_SEARCH_PREF, default = dev.vibeboard.engine.KeyPriors.URL_SEARCH_DEFAULT,
                    description = stringResource(R.string.vb_url_search_moves_summary), enabled = keyOn) { changed(); dev.vibeboard.engine.KeyViz.changed() }

                OutlinedButton(onClick = { askReset = true }, helium314.keyboard.settings.jumpModifier(stringResource(R.string.vb_ft_reset)).padding(16.dp).heightIn(min = 48.dp)) { Text(stringResource(R.string.vb_ft_reset)) }

                for (foot in listOf(R.string.vb_key_shapes_foot_learning, R.string.vb_key_shapes_foot_layouts, R.string.vb_key_shapes_foot_numbers, R.string.vb_key_shapes_foot_context))
                    Text(stringResource(foot), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)

                pending?.let { row ->
                    LearnWarningDialog(onCancel = { pending = null }, onConfirm = {
                        FieldTable.tap(prefs, row, FieldTable.Col.WORDS, confirmed = true)   // the switch changes only here
                        pending = null
                        changed()
                    })
                }
                if (askReset) ResetDialog(onCancel = { askReset = false }, onConfirm = { FieldTable.resetAll(prefs); askReset = false; changed() })
            }
        }
    }
}

@StringRes private fun rowName(row: FieldShapes.Row): Int = when (row) {
    FieldShapes.Row.PASSWORD -> R.string.vb_ft_row_password
    FieldShapes.Row.EMAIL -> R.string.vb_ft_row_email
    FieldShapes.Row.WEB -> R.string.vb_ft_row_web
    FieldShapes.Row.PRIVATE -> R.string.vb_ft_row_private
    FieldShapes.Row.INCOGNITO -> R.string.vb_ft_row_incognito
    FieldShapes.Row.OWN_APP -> R.string.vb_ft_row_own_app
    FieldShapes.Row.LOCKED -> R.string.vb_ft_row_locked
    FieldShapes.Row.UNKNOWN -> R.string.vb_ft_row_unknown
}

@StringRes private fun colShort(col: FieldTable.Col): Int = when (col) {
    FieldTable.Col.SHAPES -> R.string.vb_ft_col_shapes
    FieldTable.Col.SHIFT -> R.string.vb_ft_col_shift
    FieldTable.Col.POSITIONS -> R.string.vb_ft_col_pos
    FieldTable.Col.WORDS -> R.string.vb_ft_col_words
}

@StringRes private fun colLong(col: FieldTable.Col): Int = when (col) {
    FieldTable.Col.SHAPES -> R.string.vb_ft_col_shapes_long
    FieldTable.Col.SHIFT -> R.string.vb_ft_col_shift_long
    FieldTable.Col.POSITIONS -> R.string.vb_ft_col_pos_long
    FieldTable.Col.WORDS -> R.string.vb_ft_col_words_long
}

/** the explanation of the columns and of the dash, above the table */
@Composable
private fun Legend(keyOn: Boolean) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(stringResource(R.string.vb_ft_legend_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        for (line in listOf(R.string.vb_ft_legend_shapes, R.string.vb_ft_legend_shift, R.string.vb_ft_legend_pos, R.string.vb_ft_legend_words))
            Text(stringResource(line), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.vb_ft_legend_warn), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (!keyOn) Text(stringResource(R.string.vb_key_shapes_shift_off_note), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall)
    }
}

private val cellWidth = 52.dp

@Composable
private fun HeaderRow() {
    Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.Bottom) {
        Box(Modifier.weight(1f))
        for (col in FieldTable.Col.values())
            Text(stringResource(colShort(col)), Modifier.width(cellWidth).semantics { heading() }, style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, lineHeight = 13.sp), textAlign = TextAlign.Center)
    }
}

/** one cell: a tri-state checkbox in a 52 x 48 dp touch target, announced as "row, column, state" */
@Composable
private fun Cell(rowName: String, row: FieldShapes.Row, col: FieldTable.Col, enabled: Boolean, on: Boolean, onTap: () -> Unit) {
    val warn = FieldTable.asksFirst(row, col)
    val stateName = stringResource(if (on) R.string.vb_ft_state_on else R.string.vb_ft_state_off)
    val extra = (if (warn) " " + stringResource(R.string.vb_ft_cell_asks) else "") + (if (!enabled) " " + stringResource(R.string.vb_ft_cell_needs_targets) else "")
    val said = rowName + ", " + stringResource(colLong(col)) + ", " + stateName + "." + extra
    val toggle = if (on) ToggleableState.On else ToggleableState.Off
    val colors = if (warn) CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.error, uncheckedColor = MaterialTheme.colorScheme.error, checkmarkColor = MaterialTheme.colorScheme.onError)
        else CheckboxDefaults.colors()
    Box(Modifier.size(width = cellWidth, height = 48.dp)
            .clickable(enabled = enabled, role = Role.Checkbox) { onTap() }
            .clearAndSetSemantics {
                contentDescription = said
                role = Role.Checkbox
                toggleableState = toggle
                if (enabled) onClick(label = null) { onTap(); true } else disabled()
            },
        contentAlignment = Alignment.Center) {
        TriStateCheckbox(state = toggle, onClick = null, enabled = enabled, colors = colors)
    }
}

/** The strong warning for "Learn words" in the password, private and incognito rows: Cancel is the focused, safe button; only the other one turns the switch on. */
@Composable
private fun LearnWarningDialog(onCancel: () -> Unit, onConfirm: () -> Unit) {
    val safe = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.vb_fs_warn_title)) },
        text = { Text(stringResource(R.string.vb_fs_warn_text)) },
        dismissButton = { TextButton(onClick = onCancel, modifier = Modifier.focusRequester(safe)) { Text(stringResource(R.string.vb_fs_warn_cancel)) } },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.vb_fs_warn_confirm)) } },
    )
    LaunchedEffect(Unit) { try { safe.requestFocus() } catch (_: Throwable) {} }
}

/** The confirmation of "Reset to defaults": Cancel is the focused, safe button. */
@Composable
private fun ResetDialog(onCancel: () -> Unit, onConfirm: () -> Unit) {
    val safe = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.vb_ft_reset_title)) },
        text = { Text(stringResource(R.string.vb_ft_reset_text)) },
        dismissButton = { TextButton(onClick = onCancel, modifier = Modifier.focusRequester(safe)) { Text(stringResource(R.string.vb_fs_warn_cancel)) } },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(R.string.vb_ft_reset_confirm)) } },
    )
    LaunchedEffect(Unit) { try { safe.requestFocus() } catch (_: Throwable) {} }
}
