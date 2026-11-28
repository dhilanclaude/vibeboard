// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.engine.ModelKeyPriors
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs

/**
 * THE TABLE of what an imported language model turns on, in one place. The owner's final-defaults decision edits this list (and nothing else): add, remove or change a row and the
 * "what was turned on" screen, the undo and the removal of the model follow. The logic ([SwitchPlan]) never turns on anything the user set themselves, and writes nothing for a
 * switch that already has the wanted value.
 *
 * A row: the preference, the value to set, the value the preference has when nothing is stored (must equal the setting's own default), the title on the screen, and where the switch is.
 * [dormant]: true while the switch is on but cannot act yet (another setting it needs is off); the screen says so.
 */
object ModelDependents {
    class Row(val entry: TurnOnEntry, @StringRes val title: Int, @StringRes val where: Int, val dormant: (SharedPreferences) -> Boolean = { false })

    val TABLE: List<Row> = listOf(
        // the word decoder as the acting corrector: with a model it beats the inherited autocorrect, without one it does not
        Row(TurnOnEntry(VbTypingSettings.PREF_DECODER_CORRECTS, true, VbTypingSettings.DEFAULT_DECODER_CORRECTS), R.string.vb_decoder_corrects, R.string.vb_model_on_where_correction),
        // ask the model about every word (already on by the app's default: listed as "already on", nothing is written)
        Row(TurnOnEntry(VbTypingSettings.PREF_MODEL_EVERY_WORD, true, VbTypingSettings.DEFAULT_MODEL_EVERY_WORD), R.string.vb_model_every_word, R.string.vb_model_on_where_correction),
        // key targets that use the model's letter table; they act once the Key targets mode is not off
        Row(TurnOnEntry(ModelKeyPriors.PREF, true, ModelKeyPriors.DEFAULT), R.string.vb_key_priors_model_title, R.string.vb_model_on_where_keys,
            dormant = { KeyPriors.modeFrom(it) == dev.vibeboard.engine.decode.TapMode.OFF }),
    )

    fun entries(): List<TurnOnEntry> = TABLE.map { it.entry }
    fun row(key: String): Row? = TABLE.firstOrNull { it.entry.key == key }

    private fun store(ctx: Context) = PrefsSwitchStore(ctx.applicationContext.prefs())

    /** after a model was installed: turn on what it needs; the results say what changed */
    fun turnOn(ctx: Context): List<TurnOnResult> = SwitchPlan.turnOn(store(ctx), entries())
    /** "Undo all" on the screen */
    fun undo(ctx: Context) = SwitchPlan.undo(store(ctx), entries())
    /** after the model was removed */
    fun onModelRemoved(ctx: Context) = SwitchPlan.onModelRemoved(store(ctx), entries())
}
