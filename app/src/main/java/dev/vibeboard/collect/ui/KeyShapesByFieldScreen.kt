// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
                val keyOn = KeyTargets.mode(prefs) != "off"   // the same rule as the rows of Typing accuracy: the keys that move need the key targets
                val shiftNote = if (keyOn) "" else stringResource(R.string.vb_key_shapes_shift_off_note) + "\n"
                Text(stringResource(R.string.vb_key_shapes_intro), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)

                PreferenceCategory(stringResource(R.string.vb_fs_cat_password))
                SwitchPreference(stringResource(R.string.vb_fs_password_shapes_title), key = FieldShapes.Row.PASSWORD.shapesKey, default = FieldShapes.Row.PASSWORD.shapesDefault,
                    description = stringResource(R.string.vb_fs_password_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_password_shift_title), key = FieldShapes.Row.PASSWORD.shiftKey, default = FieldShapes.Row.PASSWORD.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_password_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_email))
                SwitchPreference(stringResource(R.string.vb_fs_email_shapes_title), key = FieldShapes.Row.EMAIL.shapesKey, default = FieldShapes.Row.EMAIL.shapesDefault,
                    description = stringResource(R.string.vb_fs_email_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_email_shift_title), key = FieldShapes.Row.EMAIL.shiftKey, default = FieldShapes.Row.EMAIL.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_email_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                // the web-address row keeps the two stored keys it had on Typing accuracy (written literally: the defaults test reads them from this source)
                PreferenceCategory(stringResource(R.string.vb_fs_cat_web))
                SwitchPreference(stringResource(R.string.vb_offsets_in_url_title), key = dev.vibeboard.engine.KeyPriors.URL_PREF, default = dev.vibeboard.engine.KeyPriors.URL_DEFAULT,
                    description = stringResource(R.string.vb_offsets_in_url_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_move_in_url_title), key = dev.vibeboard.engine.KeyPriors.URL_MOVE_PREF, default = dev.vibeboard.engine.KeyPriors.URL_MOVE_DEFAULT,
                    description = shiftNote + stringResource(R.string.vb_move_in_url_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_private))
                SwitchPreference(stringResource(R.string.vb_fs_private_shapes_title), key = FieldShapes.Row.PRIVATE.shapesKey, default = FieldShapes.Row.PRIVATE.shapesDefault,
                    description = stringResource(R.string.vb_fs_private_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_private_shift_title), key = FieldShapes.Row.PRIVATE.shiftKey, default = FieldShapes.Row.PRIVATE.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_private_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_incognito))
                SwitchPreference(stringResource(R.string.vb_fs_incognito_shapes_title), key = FieldShapes.Row.INCOGNITO.shapesKey, default = FieldShapes.Row.INCOGNITO.shapesDefault,
                    description = stringResource(R.string.vb_fs_incognito_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_incognito_shift_title), key = FieldShapes.Row.INCOGNITO.shiftKey, default = FieldShapes.Row.INCOGNITO.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_incognito_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_own_app))
                SwitchPreference(stringResource(R.string.vb_fs_own_app_shapes_title), key = FieldShapes.Row.OWN_APP.shapesKey, default = FieldShapes.Row.OWN_APP.shapesDefault,
                    description = stringResource(R.string.vb_fs_own_app_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_own_app_shift_title), key = FieldShapes.Row.OWN_APP.shiftKey, default = FieldShapes.Row.OWN_APP.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_own_app_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_unknown))
                SwitchPreference(stringResource(R.string.vb_fs_unknown_shapes_title), key = FieldShapes.Row.UNKNOWN.shapesKey, default = FieldShapes.Row.UNKNOWN.shapesDefault,
                    description = stringResource(R.string.vb_fs_unknown_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_unknown_shift_title), key = FieldShapes.Row.UNKNOWN.shiftKey, default = FieldShapes.Row.UNKNOWN.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_unknown_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                PreferenceCategory(stringResource(R.string.vb_fs_cat_locked))
                SwitchPreference(stringResource(R.string.vb_fs_locked_shapes_title), key = FieldShapes.Row.LOCKED.shapesKey, default = FieldShapes.Row.LOCKED.shapesDefault,
                    description = stringResource(R.string.vb_fs_locked_shapes_summary)) { VbCollect.refreshConfig(ctx) }
                SwitchPreference(stringResource(R.string.vb_fs_locked_shift_title), key = FieldShapes.Row.LOCKED.shiftKey, default = FieldShapes.Row.LOCKED.shiftDefault,
                    description = shiftNote + stringResource(R.string.vb_fs_locked_shift_summary), enabled = keyOn) { VbCollect.refreshConfig(ctx) }

                for (foot in listOf(R.string.vb_key_shapes_foot_learning, R.string.vb_key_shapes_foot_layouts, R.string.vb_key_shapes_foot_numbers, R.string.vb_key_shapes_foot_context))
                    Text(stringResource(foot), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
