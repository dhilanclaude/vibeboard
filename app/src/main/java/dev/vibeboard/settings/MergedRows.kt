// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.SharedPreferences
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.Setting
import helium314.keyboard.settings.SettingsActivity
import helium314.keyboard.settings.dialogs.ListPickerDialog
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.SwitchPreference

/**
 * Settings rows that show one choice and store it in several of the preferences Vibeboard always had. No preference was renamed, removed or given
 * another default: the row reads them as before, writes them as before, and every combination that the old rows could produce is shown as one of the choices.
 */

/** "Underline while typing": the old switches "No underline while typing" (hide) and "Underline only in text fields" (only in text) in one choice. */
enum class UnderlineStyle {
    TEXT_FIELDS, EVERYWHERE, NEVER;

    companion object {
        fun read(prefs: SharedPreferences): UnderlineStyle = when {
            prefs.getBoolean(VbTypingSettings.PREF_HIDE_COMPOSING_UNDERLINE, VbTypingSettings.DEFAULT_HIDE_COMPOSING_UNDERLINE) -> NEVER
            prefs.getBoolean(VbTypingSettings.PREF_UNDERLINE_ONLY_IN_TEXT, VbTypingSettings.DEFAULT_UNDERLINE_ONLY_IN_TEXT) -> TEXT_FIELDS
            else -> EVERYWHERE
        }

        fun write(prefs: SharedPreferences, style: UnderlineStyle) = prefs.edit {
            when (style) {
                NEVER -> putBoolean(VbTypingSettings.PREF_HIDE_COMPOSING_UNDERLINE, true) // the other switch is not touched: it does not matter while this is on
                TEXT_FIELDS -> { putBoolean(VbTypingSettings.PREF_HIDE_COMPOSING_UNDERLINE, false); putBoolean(VbTypingSettings.PREF_UNDERLINE_ONLY_IN_TEXT, true) }
                EVERYWHERE -> { putBoolean(VbTypingSettings.PREF_HIDE_COMPOSING_UNDERLINE, false); putBoolean(VbTypingSettings.PREF_UNDERLINE_ONLY_IN_TEXT, false) }
            }
        }
    }
}

/** "Space after a tapped suggestion": the old switches "Real space after a tapped suggestion" and "Absorb a space typed after picking a suggestion" in one choice. */
enum class PickSpaceStyle {
    AUTOMATIC, REAL, REAL_ABSORB;

    companion object {
        fun read(prefs: SharedPreferences): PickSpaceStyle = when {
            !prefs.getBoolean(VbTypingSettings.PREF_SPACE_AFTER_PICK, VbTypingSettings.DEFAULT_SPACE_AFTER_PICK) -> AUTOMATIC // (absorbing needs the real space)
            prefs.getBoolean(VbTypingSettings.PREF_ABSORB_SPACE_AFTER_PICK, VbTypingSettings.DEFAULT_ABSORB_SPACE_AFTER_PICK) -> REAL_ABSORB
            else -> REAL
        }

        fun write(prefs: SharedPreferences, style: PickSpaceStyle) = prefs.edit {
            when (style) {
                AUTOMATIC -> putBoolean(VbTypingSettings.PREF_SPACE_AFTER_PICK, false)
                REAL -> { putBoolean(VbTypingSettings.PREF_SPACE_AFTER_PICK, true); putBoolean(VbTypingSettings.PREF_ABSORB_SPACE_AFTER_PICK, false) }
                REAL_ABSORB -> { putBoolean(VbTypingSettings.PREF_SPACE_AFTER_PICK, true); putBoolean(VbTypingSettings.PREF_ABSORB_SPACE_AFTER_PICK, true) }
            }
        }
    }
}

/**
 * A list row whose choice is kept in several preferences: [read] gives the choice now, [write] stores one. The row reads again when any
 * preference changes (the settings activity counts the changes).
 */
@Composable
fun <T : Any> MultiKeyListPreference(
    setting: Setting,
    items: List<Pair<String, T>>,
    read: (SharedPreferences) -> T,
    write: (SharedPreferences, T) -> Unit,
) {
    val prefs = LocalContext.current.prefs()
    val changes = (LocalContext.current.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()
    @Suppress("UNUSED_VARIABLE") val recompose = changes?.value // reads the counter, so that the row is composed again when a preference changed
    var showDialog by rememberSaveable { mutableStateOf(false) }
    val selected = items.firstOrNull { it.second == read(prefs) }
    Preference(name = setting.title, description = selected?.first, onClick = { showDialog = true })
    if (showDialog)
        ListPickerDialog(
            onDismissRequest = { showDialog = false },
            items = items,
            onItemSelected = { if (it != selected) write(prefs, it.second) },
            selectedItem = selected,
            title = { Text(setting.title) },
            getItemName = { it.first },
            description = setting.description,
        )
}

/** the Setting rows (created in TextCorrectionScreen's createCorrectionSettings) */
@Composable
fun UnderlineStyleRow(setting: Setting) = MultiKeyListPreference(
    setting,
    listOf(
        stringResource(R.string.vb_underline_style_text) to UnderlineStyle.TEXT_FIELDS,
        stringResource(R.string.vb_underline_style_everywhere) to UnderlineStyle.EVERYWHERE,
        stringResource(R.string.vb_underline_style_never) to UnderlineStyle.NEVER,
    ),
    UnderlineStyle::read, UnderlineStyle::write,
)

@Composable
fun PickSpaceStyleRow(setting: Setting) = MultiKeyListPreference(
    setting,
    listOf(
        stringResource(R.string.vb_pick_space_automatic) to PickSpaceStyle.AUTOMATIC,
        stringResource(R.string.vb_pick_space_real) to PickSpaceStyle.REAL,
        stringResource(R.string.vb_pick_space_real_absorb) to PickSpaceStyle.REAL_ABSORB,
    ),
    PickSpaceStyle::read, PickSpaceStyle::write,
)

/**
 * The key targets rows. One selector for the mode (stored as [dev.vibeboard.engine.KeyPriors.MODE_PREF]: "off" or one of the modes the engine reports, in
 * the order Off, Protected, the others, Free: a mode the engine adds appears without a settings change) and ONE switch "Move key labels" for whichever mode
 * is active. The two stored label switches of the old rows (vb_key_labels_protected, vb_key_labels_free) stay: the row shows the value of the active mode's
 * key (so the picture at an upgrade is the one the old rows gave) and writes all of them, so that switching the mode later does not change the labels.
 */
object KeyTargets {
    /** the stored values of the modes, in order */
    fun modes(): List<String> {
        val on = dev.vibeboard.engine.decode.TapMode.values().filter { it != dev.vibeboard.engine.decode.TapMode.OFF }.map { it.pref }
        return listOf("off") + listOf("protected").filter { it in on } + on.filter { it != "protected" && it != "free" } + listOf("free").filter { it in on }
    }

    fun mode(prefs: SharedPreferences): String = dev.vibeboard.engine.KeyPriors.modeFrom(prefs).pref

    /**
     * The person chose [mode] (on the Key targets row, or in the setup step): Free also turns on "Pause key resizing button", unless the person has set that switch themselves.
     * The switch is stored only when its row is toggled (nothing else writes [dev.vibeboard.engine.KeyPriors.PAUSE_KEY_PREF]; the defaults migration does not list it), so a stored
     * value, on or off, is a choice the person made and no stored value means never touched: no separate marker is needed. Any other mode leaves the button as it is.
     * Returns true when the button was turned on now.
     */
    fun freeTurnsOnPauseButton(prefs: SharedPreferences, mode: String?): Boolean {
        if (mode != "free" || prefs.contains(dev.vibeboard.engine.KeyPriors.PAUSE_KEY_PREF)) return false
        prefs.edit { putBoolean(dev.vibeboard.engine.KeyPriors.PAUSE_KEY_PREF, true) }
        return true
    }

    /** the Move key labels switch: the stored switch of the active mode (off while key targets are off) */
    fun labelsOn(prefs: SharedPreferences): Boolean = dev.vibeboard.engine.KeyPriors.labelsFrom(prefs, dev.vibeboard.engine.KeyPriors.modeFrom(prefs))

    fun setLabels(prefs: SharedPreferences, on: Boolean) = prefs.edit {
        putBoolean(dev.vibeboard.engine.KeyPriors.LABELS_PROTECTED_PREF, on)
        putBoolean(dev.vibeboard.engine.KeyPriors.LABELS_FREE_PREF, on)
    }
}

/** whether the word decoder decides the corrections ("Word decoder decides corrections", experimental): what the rows below it need */
fun decoderCorrectsOn(prefs: SharedPreferences): Boolean = prefs.getBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, VbTypingSettings.DEFAULT_DECODER_CORRECTS)

/**
 * A switch row that is grayed (not hidden) while the setting it depends on is off, and read again when any preference changes. The one convention for rows
 * that act only with another switch on: the row stays findable and says by its look that it does nothing yet.
 */
@Composable
fun DependentSwitchPreference(
    setting: Setting, default: Boolean, enabledWhen: (SharedPreferences) -> Boolean,
    /** the row does nothing without an installed language model: grayed, and its description starts with the reason while none is installed */
    needsModel: Boolean = false,
    /** replaces the generic reason, shown without a model; does not gray the row (for a row that works without a model but is not better then) */
    @androidx.annotation.StringRes noModelNote: Int? = null,
    /** a line that starts the description while [enabledWhen] is false (why the row is grayed) */
    @androidx.annotation.StringRes disabledNote: Int? = null,
    onCheckedChange: (Boolean) -> Unit = {},
) {
    val ctx = LocalContext.current
    val changed = (ctx.getActivity() as? SettingsActivity)?.prefChanged?.collectAsState()?.value   // read: composed again when a preference changed
    val noModel = (needsModel || noModelNote != null) && !dev.vibeboard.llm.LlmRuntime.modelInstalled(ctx)
    val why = if (disabledNote != null && !enabledWhen(ctx.prefs())) stringResource(disabledNote) + "\n" else ""
    val note = why + (if (noModel) stringResource(noModelNote ?: R.string.vb_no_model_note) + "\n" else "")
    // "Let the keyboard choose": a setting it controls shows what is in effect (the stored default of the row stays the literal) and has "Back to automatic" under it while it is the person's own
    androidx.compose.foundation.layout.Column {
        SwitchPreference(
            name = setting.title, key = setting.key, default = default, description = note + setting.description,
            enabled = (enabledWhen(ctx.prefs()) && !(needsModel && noModel)) || (changed ?: 0) < -1,
            shown = if (setting.key in dev.vibeboard.auto.AutoSettings.KEYS) dev.vibeboard.auto.AutoSettings.shownFlag(ctx.prefs(), setting.key, default) else null,
            onCheckedChange = onCheckedChange,
        )
        if (setting.key in dev.vibeboard.auto.AutoSettings.KEYS) dev.vibeboard.auto.AutoBackRow(setting.key)
    }
}
