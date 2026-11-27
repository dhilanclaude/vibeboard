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
 * The key targets mode (stored as [dev.vibeboard.engine.KeyPriors.MODE_PREF]: "off", "protected" or "free") as two rows: a master switch (key targets on) and
 * a "Protected" switch that is grayed while the master is off. Master on and Protected on is "protected", master on and Protected off is "free", master off is
 * "off": the mode is the only thing the keyboard reads, so "both" cannot be represented. While the master is off the position of the Protected switch is
 * remembered in [PREF_PROTECTED] (a new preference, default on) and comes back when the master is switched on.
 */
object KeyTargetsRow {
    const val PREF_PROTECTED = "vb_key_targets_protected"
    const val DEFAULT_PROTECTED = true
    private const val OFF = "off"; private const val PROTECTED = "protected"; private const val FREE = "free"

    private fun mode(prefs: SharedPreferences): String = dev.vibeboard.engine.KeyPriors.modeFrom(prefs).pref

    fun master(prefs: SharedPreferences): Boolean = mode(prefs) != OFF

    /** the Protected switch: the mode while the master is on, the remembered position while it is off */
    fun protected(prefs: SharedPreferences): Boolean = when (mode(prefs)) {
        PROTECTED -> true
        FREE -> false
        else -> prefs.getBoolean(PREF_PROTECTED, DEFAULT_PROTECTED)
    }

    fun setMaster(prefs: SharedPreferences, on: Boolean) {
        val p = protected(prefs)
        prefs.edit {
            putBoolean(PREF_PROTECTED, p)
            putString(dev.vibeboard.engine.KeyPriors.MODE_PREF, if (!on) OFF else if (p) PROTECTED else FREE)
        }
    }

    fun setProtected(prefs: SharedPreferences, protected: Boolean) {
        val on = master(prefs)
        prefs.edit {
            putBoolean(PREF_PROTECTED, protected)
            if (on) putString(dev.vibeboard.engine.KeyPriors.MODE_PREF, if (protected) PROTECTED else FREE)
        }
    }
}
