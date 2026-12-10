// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vibeboard.collect.FieldLearn
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.FieldShapes
import dev.vibeboard.settings.KeyTargets
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.preferences.PreferenceCategory
import helium314.keyboard.settings.preferences.SwitchPreference

/**
 * "Key shapes by field type" (Settings > Typing accuracy): for each class of text field, one switch for the learned key shapes (no context) and one
 * for the keys that move with what is typed (context). The switches, their keys and their defaults are [FieldShapes.rows]; the defaults are what the
 * keyboard did before this page existed (docs/engine-decoder.md, "Key shapes by field type").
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
                var pending by remember { mutableStateOf<FieldShapes.Row?>(null) }   // the row whose "Learn words here" waits for the strong warning's confirm button
                val keyOn = KeyTargets.mode(prefs) != "off"  // the same rule as the rows of Typing accuracy: the keys that move need the key targets
                val shiftNote = if (keyOn) "" else stringResource(R.string.vb_key_shapes_shift_off_note) + "\n"
                Text(stringResource(R.string.vb_key_shapes_intro), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)

                PreferenceCategory(stringResource(R.string.vb_fs_cat_password))
                SwitchPreference(stringResource(R.string.vb_fs_password_shapes_title), key = FieldShapes.Row.PASSWORD.shapesKey, default = FieldShapes.Row.PASSWORD.shapesDefault,
                    description = stringResource(R.string.vb_fs_password_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_password_shift_title), key = FieldShapes.Row.PASSWORD.shiftKey, default = FieldShapes.Row.PASSWORD.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_password_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                LearnSwitches(FieldShapes.Row.PASSWORD, R.string.vb_fs_learn_pos_password_title, R.string.vb_fs_learn_words_password_title, R.string.vb_fs_learn_pos_password_summary, R.string.vb_fs_learn_words_warn_summary) { pending = it }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_email))
                SwitchPreference(stringResource(R.string.vb_fs_email_shapes_title), key = FieldShapes.Row.EMAIL.shapesKey, default = FieldShapes.Row.EMAIL.shapesDefault,
                    description = stringResource(R.string.vb_fs_email_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_email_shift_title), key = FieldShapes.Row.EMAIL.shiftKey, default = FieldShapes.Row.EMAIL.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_email_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                LearnSwitches(FieldShapes.Row.EMAIL, R.string.vb_fs_learn_pos_email_title, R.string.vb_fs_learn_words_email_title, R.string.vb_fs_learn_pos_summary, R.string.vb_fs_learn_words_email_summary) { pending = it }

                // the web-address row keeps the two stored keys it had on Typing accuracy (written literally: the defaults test reads them from this source)
                PreferenceCategory(stringResource(R.string.vb_fs_cat_web))
                SwitchPreference(stringResource(R.string.vb_offsets_in_url_title), key = dev.vibeboard.engine.KeyPriors.URL_PREF, default = dev.vibeboard.engine.KeyPriors.URL_DEFAULT,
                    description = stringResource(R.string.vb_offsets_in_url_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_move_in_url_title), key = dev.vibeboard.engine.KeyPriors.URL_MOVE_PREF, default = dev.vibeboard.engine.KeyPriors.URL_MOVE_DEFAULT,
                    description = shiftNote + stringResource(R.string.vb_move_in_url_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                LearnSwitches(FieldShapes.Row.WEB, R.string.vb_fs_learn_pos_web_title, R.string.vb_fs_learn_words_web_title, R.string.vb_fs_learn_pos_summary, R.string.vb_fs_learn_words_web_summary) { pending = it }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_private))
                SwitchPreference(stringResource(R.string.vb_fs_private_shapes_title), key = FieldShapes.Row.PRIVATE.shapesKey, default = FieldShapes.Row.PRIVATE.shapesDefault,
                    description = stringResource(R.string.vb_fs_private_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_private_shift_title), key = FieldShapes.Row.PRIVATE.shiftKey, default = FieldShapes.Row.PRIVATE.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_private_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                LearnSwitches(FieldShapes.Row.PRIVATE, R.string.vb_fs_learn_pos_private_title, R.string.vb_fs_learn_words_private_title, R.string.vb_fs_learn_pos_summary, R.string.vb_fs_learn_words_warn_summary) { pending = it }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_incognito))
                SwitchPreference(stringResource(R.string.vb_fs_incognito_shapes_title), key = FieldShapes.Row.INCOGNITO.shapesKey, default = FieldShapes.Row.INCOGNITO.shapesDefault,
                    description = stringResource(R.string.vb_fs_incognito_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_incognito_shift_title), key = FieldShapes.Row.INCOGNITO.shiftKey, default = FieldShapes.Row.INCOGNITO.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_incognito_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                LearnSwitches(FieldShapes.Row.INCOGNITO, R.string.vb_fs_learn_pos_incognito_title, R.string.vb_fs_learn_words_incognito_title, R.string.vb_fs_learn_pos_summary, R.string.vb_fs_learn_words_warn_summary) { pending = it }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_own_app))
                SwitchPreference(stringResource(R.string.vb_fs_own_app_shapes_title), key = FieldShapes.Row.OWN_APP.shapesKey, default = FieldShapes.Row.OWN_APP.shapesDefault,
                    description = stringResource(R.string.vb_fs_own_app_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_own_app_shift_title), key = FieldShapes.Row.OWN_APP.shiftKey, default = FieldShapes.Row.OWN_APP.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_own_app_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                LearnSwitches(FieldShapes.Row.OWN_APP, R.string.vb_fs_learn_pos_own_app_title, R.string.vb_fs_learn_words_own_app_title, R.string.vb_fs_learn_pos_summary, R.string.vb_fs_learn_words_full_summary) { pending = it }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_unknown))
                SwitchPreference(stringResource(R.string.vb_fs_unknown_shapes_title), key = FieldShapes.Row.UNKNOWN.shapesKey, default = FieldShapes.Row.UNKNOWN.shapesDefault,
                    description = stringResource(R.string.vb_fs_unknown_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_unknown_shift_title), key = FieldShapes.Row.UNKNOWN.shiftKey, default = FieldShapes.Row.UNKNOWN.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_unknown_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                LearnSwitches(FieldShapes.Row.UNKNOWN, R.string.vb_fs_learn_pos_unknown_title, R.string.vb_fs_learn_words_unknown_title, R.string.vb_fs_learn_pos_summary, R.string.vb_fs_learn_words_summary) { pending = it }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_locked))
                SwitchPreference(stringResource(R.string.vb_fs_locked_shapes_title), key = FieldShapes.Row.LOCKED.shapesKey, default = FieldShapes.Row.LOCKED.shapesDefault,
                    description = stringResource(R.string.vb_fs_locked_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_locked_shift_title), key = FieldShapes.Row.LOCKED.shiftKey, default = FieldShapes.Row.LOCKED.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_locked_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                LearnSwitches(FieldShapes.Row.LOCKED, R.string.vb_fs_learn_pos_locked_title, R.string.vb_fs_learn_words_locked_title, R.string.vb_fs_learn_pos_summary, R.string.vb_fs_learn_words_full_summary) { pending = it }

                for (foot in listOf(R.string.vb_key_shapes_foot_learning, R.string.vb_key_shapes_foot_layouts, R.string.vb_key_shapes_foot_numbers, R.string.vb_key_shapes_foot_context))
                    Text(stringResource(foot), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)

                pending?.let { row ->
                    LearnWarningDialog(onCancel = { pending = null }, onConfirm = {
                        FieldLearn.change(prefs, row, FieldLearn.Kind.WORDS, true, confirmed = true)   // the switch changes only here
                        pending = null
                        VbCollect.refreshConfig(ctx)
                    })
                }
            }
        }
    }
}

/**
 * The two learn switches of a row: "Learn key positions here" and "Learn words here" ([FieldLearn]). Which change asks first is decided by [FieldLearn.needsWarning] alone;
 * when it does, the switch is left as it was and [onAsk] opens the dialog, whose confirm button writes it.
 */
@Composable
private fun LearnSwitches(row: FieldShapes.Row, @StringRes posTitle: Int, @StringRes wordsTitle: Int, @StringRes posSummary: Int, @StringRes wordsSummary: Int, onAsk: (FieldShapes.Row) -> Unit) {
    val ctx = LocalContext.current
    SwitchPreference(stringResource(posTitle), key = row.posKey, default = row.posDefault, description = stringResource(posSummary),
        allowCheckedChange = { on -> !FieldLearn.needsWarning(row, FieldLearn.Kind.POSITIONS, on) }) { VbCollect.refreshConfig(ctx) }
    // three states ([FieldLearn.wordsState]): a partial row whose key is absent shows OFF with its own subtitle; the first tap stores true (everything), the next false; stored, it never returns to partial
    @Suppress("UNUSED_VARIABLE") val changes = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()?.value   // composed again when a preference changed (the subtitle follows the state)
    val state = FieldLearn.wordsState(row, ctx.prefs())
    val partial = state == FieldLearn.WordsState.PARTIAL
    SwitchPreference(stringResource(wordsTitle), key = row.wordsKey, default = row.wordsDefault,
        description = stringResource(if (partial) R.string.vb_fs_learn_words_partial_summary else wordsSummary), shown = FieldLearn.shownOn(state),
        allowCheckedChange = { on -> if (FieldLearn.needsWarning(row, FieldLearn.Kind.WORDS, on)) { onAsk(row); false } else true }) { VbCollect.refreshConfig(ctx) }
}

/** The strong warning for "Learn words here" in the password, private and incognito rows: Cancel is the focused, safe button; only the other one turns the switch on. */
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
