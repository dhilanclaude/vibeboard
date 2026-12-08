// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.SharedPreferences
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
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
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import dev.vibeboard.engine.KeyPriors
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs

/**
 * The key targets choice of the setup wizard ("How should the keys adapt to you?"), between the language model step and the switch to the keyboard. Two choices, Balanced (the
 * default) and Free, and NEITHER is preselected: both cards start unselected and Continue works only after the person picks one ([INITIAL], [canContinue]). They are two of the values
 * of the one existing preference [KeyPriors.MODE_PREF] ("Settings > Typing accuracy > Key targets"). The step writes that preference, and for Free also turns on the button that holds
 * the key targets still, unless the person ever set that switch ([KeyTargets.freeTurnsOnPauseButton]).
 * Choosing Balanced writes nothing, so the keyboard stays on the default and follows it if it is changed in a later release; leaving the wizard without a choice leaves the shipped default
 * (Balanced) in force exactly as before.
 */
object KeysSetup {
    const val BALANCED = "balanced"
    const val FREE = "free"

    /**
     * set when the person leaves the step with Continue and removed when the wizard reaches its last step: the wizard asks once per run, and a person who leaves it with Back and
     * opens it again is not asked again (the answer is not kept in the preference [KeyPriors.MODE_PREF] when it is Balanced, which writes nothing)
     */
    const val PREF_DONE = "vb_wizard_keys_done"

    /** the wizard does not show the step: the keyboard is already selected, the person is not offered it, or they left it with Continue in this run */
    fun done(prefs: SharedPreferences, keyboardSelected: Boolean): Boolean = keyboardSelected || !offered(prefs) || prefs.getBoolean(PREF_DONE, false)
    fun markDone(prefs: SharedPreferences) = prefs.edit { putBoolean(PREF_DONE, true) }
    fun clearDone(prefs: SharedPreferences) = prefs.edit { remove(PREF_DONE) }

    /** what the step shows when it opens: no card selected (not the default, not what the keyboard has now) */
    val INITIAL: String? = null

    /** Continue is available only once one of the two cards is chosen */
    fun canContinue(chosen: String?): Boolean = chosen == BALANCED || chosen == FREE

    /** the mode the keyboard has now (the default, Balanced, while nothing is stored) */
    fun current(prefs: SharedPreferences): String = KeyTargets.mode(prefs)

    /** the step is for people on Balanced or Free; anyone who already chose another mode (Off, Protected) keeps it and is not asked */
    fun offered(prefs: SharedPreferences): Boolean = current(prefs).let { it == BALANCED || it == FREE }

    /**
     * stores [chosen] if it is Balanced or Free and not what the keyboard has now, and for Free turns on the pause button unless the person set that switch before;
     * true when something was written
     */
    fun apply(prefs: SharedPreferences, chosen: String?): Boolean {
        if (chosen != BALANCED && chosen != FREE) return false
        var wrote = false
        if (chosen != current(prefs)) { prefs.edit { putString(KeyPriors.MODE_PREF, chosen) }; wrote = true }
        if (KeyTargets.freeTurnsOnPauseButton(prefs, chosen)) wrote = true
        return wrote
    }
}

/**
 * The wizard step: two cards with a picture and one sentence each, "Continue", and where to change it later. [header] is the step indicator; [onDone] returns to the wizard.
 * [chosen] (the selected card; [KeysSetup.INITIAL] until the person taps one) is held by the wizard, next to its step, and changed through [onChoose]: state saved inside this function
 * is lost when the wizard's layout changes on a rotation, because the step then sits at another place in the composition.
 */
@Composable
fun KeysSetupStep(chosen: String?, onChoose: (String) -> Unit, header: @Composable () -> Unit = {}, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    val bg = Color(ContextCompat.getColor(ctx, R.color.setup_step_background))
    @Composable fun Option(mode: String, @StringRes name: Int, @StringRes text: Int, @DrawableRes picture: Int, @StringRes description: Int) {
        val on = chosen == mode
        Spacer(Modifier.height(4.dp))
        Column(
            Modifier.fillMaxWidth().selectable(selected = on, role = Role.RadioButton) { onChoose(mode) }
                .background(bg).border(if (on) 3.dp else 0.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent).padding(16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = on, onClick = null)
                Text(stringResource(name), Modifier.padding(start = 8.dp))
            }
            Text(stringResource(text), Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodyLarge)
            Image(painterResource(picture), stringResource(description), Modifier.fillMaxWidth(0.7f).align(Alignment.CenterHorizontally), contentScale = ContentScale.FillWidth)
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        header()
        Column(Modifier.fillMaxWidth().background(bg).padding(16.dp)) {
            Text(stringResource(R.string.vb_keys_setup_title))
            Text(stringResource(R.string.vb_keys_setup_intro), style = MaterialTheme.typography.bodyLarge)
        }
        Option(KeysSetup.BALANCED, R.string.vb_keys_setup_balanced, R.string.vb_keys_setup_balanced_text, R.drawable.setup_keys_balanced, R.string.vb_keys_setup_balanced_picture)
        Option(KeysSetup.FREE, R.string.vb_keys_setup_free, R.string.vb_keys_setup_free_text, R.drawable.setup_keys_free, R.string.vb_keys_setup_free_picture)
        Text(stringResource(R.string.vb_keys_setup_later), Modifier.padding(horizontal = 16.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(4.dp))
        val ready = KeysSetup.canContinue(chosen)   // grayed and inert until a card is chosen
        Row(
            Modifier.fillMaxWidth().clickable(enabled = ready) {
                if (KeysSetup.apply(prefs, chosen)) dev.vibeboard.collect.VbCollect.refreshConfig(ctx)
                onDone()
            }.background(bg).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { Text(stringResource(R.string.vb_keys_setup_continue), Modifier.weight(1f), color = if (ready) Color.Unspecified else LocalContentColor.current.copy(alpha = 0.38f)) }
    }
}
