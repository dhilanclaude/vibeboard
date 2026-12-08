// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs

/**
 * The setup wizard's "Let the keyboard choose" step (after the key targets step, before the switch to the keyboard). Two choices; "Yes" is preselected (the user's rule: on by default, but
 * setup asks). Yes writes nothing (the switch's default is on, so the keyboard follows it); No stores the switch off. A person who had stored the switch off and now says yes gets the
 * stored value removed. Settings the person already set by hand stay manual either way ([AutoSettings]).
 */
object AutoSetup {
    const val YES = "yes"
    const val NO = "no"
    /** set when the person leaves the step with Continue and removed when the wizard reaches its last step: a person who leaves the wizard with Back and opens it again is not asked again */
    const val PREF_DONE = "vb_wizard_auto_done"
    /** the wizard does not show the step: the keyboard is already selected or the person left it with Continue in this run */
    fun done(prefs: SharedPreferences, keyboardSelected: Boolean): Boolean = keyboardSelected || prefs.getBoolean(PREF_DONE, false)
    fun markDone(prefs: SharedPreferences) = prefs.edit { putBoolean(PREF_DONE, true) }
    fun clearDone(prefs: SharedPreferences) = prefs.edit { remove(PREF_DONE) }
    /** the step opens with Yes selected for a person who has not chosen */
    const val INITIAL = YES
    /** what the step preselects: the stored choice. An explicit "off" stays No; nothing stored (first time) or "on" is Yes */
    fun initial(prefs: SharedPreferences): String =
        if (prefs.contains(AutoSettings.PREF_ON) && !prefs.getBoolean(AutoSettings.PREF_ON, AutoSettings.DEFAULT_ON)) NO else INITIAL
    /** true when something was written */
    fun apply(prefs: SharedPreferences, chosen: String?): Boolean {
        val wantOn = chosen != NO
        val storedOff = prefs.contains(AutoSettings.PREF_ON) && !prefs.getBoolean(AutoSettings.PREF_ON, AutoSettings.DEFAULT_ON)
        if (!wantOn) { prefs.edit { putBoolean(AutoSettings.PREF_ON, false) }; return true }
        if (storedOff) { prefs.edit { remove(AutoSettings.PREF_ON) }; return true }
        return false
    }
}

/** The wizard step. [chosen] ([AutoSetup.INITIAL] at first) is held by the wizard, next to its step, and changed through [onChoose]: see [dev.vibeboard.settings.KeysSetupStep]. */
@Composable
fun AutoSetupStep(chosen: String, onChoose: (String) -> Unit, header: @Composable () -> Unit = {}, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val bg = Color(ContextCompat.getColor(ctx, R.color.setup_step_background))
    @Composable fun Option(value: String, name: Int, text: Int) {
        val on = chosen == value
        Spacer(Modifier.height(4.dp))
        Column(
            Modifier.fillMaxWidth().selectable(selected = on, role = Role.RadioButton) { onChoose(value) }
                .background(bg).border(if (on) 3.dp else 0.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent).padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = on, onClick = null)
                Text(stringResource(name), Modifier.padding(start = 8.dp))
            }
            Text(stringResource(text), Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodyLarge)
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        header()
        Column(Modifier.fillMaxWidth().background(bg).padding(16.dp)) {
            Text(stringResource(R.string.vb_auto_setup_title))
            Text(stringResource(R.string.vb_auto_setup_intro), style = MaterialTheme.typography.bodyLarge)
        }
        Option(AutoSetup.YES, R.string.vb_auto_setup_yes, R.string.vb_auto_setup_yes_text)
        Option(AutoSetup.NO, R.string.vb_auto_setup_no, R.string.vb_auto_setup_no_text)
        Text(stringResource(R.string.vb_auto_setup_later), Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth().clickable {
                AutoSetup.apply(prefs, chosen)
                AutoSettings.refresh(prefs)
                onDone()
            }.background(bg).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { Text(stringResource(R.string.vb_auto_setup_continue), Modifier.weight(1f)) }
    }
}
