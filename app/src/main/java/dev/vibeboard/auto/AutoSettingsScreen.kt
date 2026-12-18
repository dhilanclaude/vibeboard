// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.vibeboard.llm.LlmPrefs
import dev.vibeboard.llm.LlmRuntime
import dev.vibeboard.llm.LlmStrategy
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SearchSettingsScreen
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.PreferenceCategory
import helium314.keyboard.settings.preferences.SwitchPreference

/**
 * The words of "Automatic (currently X)" and the one plain line of reason, for every setting the keyboard may choose. Used by the screen and by the rows of the settings it controls
 * (the language model screen). A setting the person set by hand reads "Set by you"; with the switch off nothing here says anything.
 */
object AutoText {
    class Line(val name: String, val manual: Boolean, val current: String, val reason: String?) {
        /** "Automatic (currently X)" or "Set by you: X" */
        fun title(ctx: Context): String = if (manual) ctx.getString(R.string.vb_auto_manual, current) else ctx.getString(R.string.vb_auto_automatic, current)
        /** the title and the reason in two lines */
        fun text(ctx: Context): String = title(ctx) + (reason?.let { "\n$it" } ?: "") + (if (manual) "\n" + ctx.getString(R.string.vb_auto_back_hint) else "")
    }

    private fun armName(ctx: Context, preset: Int) = ctx.getString(when (preset) { 0 -> R.string.vb_auto_arr_standard; 2 -> R.string.vb_auto_arr_fast; else -> R.string.vb_auto_arr_other })

    /** the line for [key] (one of [AutoSettings.KEYS]); null when automatic is off */
    @JvmStatic fun line(ctx: Context, prefs: SharedPreferences, key: String): Line? {
        if (!AutoSettings.enabled(prefs)) return null
        val r = AutoSettings.rows(prefs).firstOrNull { it.key == key } ?: return null
        val manual = r.state == 1
        val modelInstalled = try { LlmRuntime.modelInstalled(ctx) } catch (_: Throwable) { false }
        val (asked, need, _) = AutoSettings.progress()
        val (step, steps) = AutoSettings.tourPosition()
        return when (key) {
            AutoSettings.K_WAIT -> {
                val v = ctx.getString(R.string.vb_auto_wait_value, r.value)
                val reason = when {
                    manual -> null
                    !modelInstalled -> ctx.getString(R.string.vb_auto_needs_model)
                    r.phase == AutoRules.LEARNING -> ctx.getString(R.string.vb_auto_wait_learning, asked, need)
                    r.changes == 0 -> ctx.getString(R.string.vb_auto_wait_kept, (r.evidence / 10).toInt().coerceAtLeast(0))
                    else -> ctx.getString(R.string.vb_auto_wait_changed, (r.evidence / 10).toInt().coerceAtLeast(0))
                }
                Line(ctx.getString(R.string.vb_auto_wait_name), manual, v, reason)
            }
            AutoSettings.K_PRESET, AutoSettings.K_SPIN -> {
                val v = if (key == AutoSettings.K_PRESET) armName(ctx, r.value) else ctx.getString(if (r.value == 1) R.string.vb_auto_spin_sleep else R.string.vb_auto_spin_spin)
                val otherManual = AutoSettings.isManual(prefs, if (key == AutoSettings.K_PRESET) AutoSettings.K_SPIN else AutoSettings.K_PRESET)
                val reason = when {
                    manual -> null
                    !modelInstalled -> ctx.getString(R.string.vb_auto_needs_model)
                    otherManual -> ctx.getString(R.string.vb_auto_manual_arr)
                    r.phase == AutoRules.LEARNING -> ctx.getString(R.string.vb_auto_arr_learning, (step + 1).coerceAtMost(steps), steps)
                    r.changes == 0 -> ctx.getString(R.string.vb_auto_arr_kept)
                    else -> ctx.getString(R.string.vb_auto_arr_changed, r.evidence.toInt())
                }
                Line(ctx.getString(if (key == AutoSettings.K_PRESET) R.string.vb_auto_arrangement_name else R.string.vb_auto_spin_name), manual, v, reason)
            }
            AutoSettings.K_SAMPLE -> {
                val v = ctx.getString(R.string.vb_auto_sample_value, r.value)
                val reason = when {
                    manual -> null
                    !modelInstalled -> ctx.getString(R.string.vb_auto_needs_model)
                    r.phase == AutoRules.LEARNING -> ctx.getString(R.string.vb_auto_sample_learning, asked, need)
                    r.changes == 0 -> ctx.getString(R.string.vb_auto_sample_kept)
                    else -> ctx.getString(R.string.vb_auto_sample_changed)
                }
                Line(ctx.getString(R.string.vb_auto_sample_name), manual, v, reason)
            }
            AutoSettings.K_LEARN -> {
                val tp = AutoSettings.typingProgress(); val seen = tp[0]; val need = tp[1]; val events = tp[6]
                val manualL = manual
                val reason = when {
                    manualL -> null
                    r.value == 1 -> ctx.getString(R.string.vb_auto_learn_changed, (r.evidence / 10).toInt().coerceAtLeast(0))
                    r.phase == AutoRules.LEARNING -> ctx.getString(R.string.vb_auto_learn_learning, seen, events, need)
                    else -> ctx.getString(R.string.vb_auto_learn_kept)
                }
                Line(ctx.getString(R.string.vb_learned_weights), manual, ctx.getString(if (r.value == 1) R.string.vb_auto_on else R.string.vb_auto_off), reason)
            }
            AutoSettings.K_SPELL -> {
                val (seen, need) = AutoSettings.typingProgress().let { it[2] to it[3] }
                val reason = when {
                    manual -> null
                    r.phase == AutoRules.LEARNING -> ctx.getString(R.string.vb_auto_spell_learning, seen, need)
                    r.changes > 0 -> ctx.getString(R.string.vb_auto_spell_changed, (r.evidence / 10).toInt().coerceAtLeast(0))
                    else -> ctx.getString(R.string.vb_auto_spell_kept)
                }
                Line(ctx.getString(R.string.vb_spelling_channel), manual, ctx.getString(if (r.value == 1) R.string.vb_auto_on else R.string.vb_auto_off), reason)
            }
            AutoSettings.K_FORGIVE -> {
                val pr = AutoSpace.progress()
                val reason = when {
                    manual -> null
                    r.phase == AutoRules.LEARNING -> ctx.getString(R.string.vb_auto_space_learning, pr[0].toInt(), pr[2].toInt())
                    r.value == 1 -> ctx.getString(R.string.vb_auto_space_on, pr[1].toInt(), pr[0].toInt())
                    else -> ctx.getString(R.string.vb_auto_space_kept, pr[1].toInt(), pr[0].toInt())
                }
                Line(ctx.getString(R.string.vb_space_forgiving), manual, ctx.getString(if (r.value == 1) R.string.vb_auto_on else R.string.vb_auto_off), reason)
            }
            AutoSettings.K_FN -> {
                val (seen, need) = AutoSettings.typingProgress().let { it[4] to it[5] }
                val reason = when {
                    manual -> null
                    r.phase == AutoRules.LEARNING -> ctx.getString(R.string.vb_auto_fn_learning, seen, need)
                    r.changes > 0 -> ctx.getString(R.string.vb_auto_fn_changed, (r.evidence / 10).toInt().coerceAtLeast(0))
                    else -> ctx.getString(R.string.vb_auto_fn_kept)
                }
                Line(ctx.getString(R.string.vb_function_keys_title), manual, ctx.getString(if (r.value == 1) R.string.vb_auto_on else R.string.vb_auto_off), reason)
            }
            else -> {
                val name = when (key) { AutoSettings.K_PUNCT -> R.string.vb_punct_model_title; AutoSettings.K_SPLIT -> R.string.vb_eager_split; AutoSettings.K_REPAIR -> R.string.vb_repair_missing_spaces; AutoSettings.K_STRAY -> R.string.vb_repair_stray_spaces; AutoSettings.K_NUMROW -> R.string.vb_number_row_touch_title; else -> return null }
                val (seen, need) = AutoSettings.duelProgress(key).let { it[0] to it[1] }
                val reason = when {
                    manual -> null
                    r.phase == AutoRules.LEARNING -> ctx.getString(R.string.vb_auto_duel_learning, seen, need)
                    r.changes > 0 -> ctx.getString(R.string.vb_auto_duel_changed, (r.evidence / 10).toInt().coerceAtLeast(0))
                    else -> ctx.getString(R.string.vb_auto_duel_kept)
                }
                Line(ctx.getString(name), manual, ctx.getString(if (r.value == 1) R.string.vb_auto_on else R.string.vb_auto_off), reason)
            }
        }
    }

    /** the context weight learns by itself (a label only: nothing is chosen here): "Automatic (currently learned 0.85)" or "the standard weight" */
    @JvmStatic fun gammaLine(ctx: Context, prefs: SharedPreferences): Line? {
        if (!AutoSettings.enabled(prefs)) return null
        val manual = prefs.contains(AutoSettings.K_GAMMA) && !prefs.getBoolean(AutoSettings.K_GAMMA, true)   // switched off by the person
        val g = try { dev.vibeboard.collect.VbLearner.learnedGamma(dev.vibeboard.engine.KeyPriors.mode) } catch (_: Throwable) { null }
        val v = if (g != null) ctx.getString(R.string.vb_auto_gamma_learned, String.format(java.util.Locale.ROOT, "%.2f", g)) else ctx.getString(R.string.vb_auto_gamma_standard)
        return Line(ctx.getString(R.string.vb_learn_gamma_title), manual, v, if (manual) null else ctx.getString(R.string.vb_auto_gamma_reason))
    }

    /** the settings that already decide by themselves: only the label (not stored by this feature) */
    @JvmStatic fun strategyLine(ctx: Context, prefs: SharedPreferences, effective: Int): Line? {
        if (!AutoSettings.enabled(prefs)) return null
        val manual = prefs.contains(LlmPrefs.STRATEGY)
        return Line(ctx.getString(R.string.vb_auto_strategy_name), manual, if (manual) LlmStrategy.name(effective) else ctx.getString(R.string.vb_auto_strategy_auto), if (manual) null else ctx.getString(R.string.vb_auto_builtin_strategy))
    }
    @JvmStatic fun threadsLine(ctx: Context, prefs: SharedPreferences, count: Int): Line? {
        if (!AutoSettings.enabled(prefs)) return null
        val manual = prefs.contains(LlmPrefs.THREADS) && LlmPrefs.threadChoice(prefs) != 0
        return Line(ctx.getString(R.string.vb_auto_arrangement_name), manual, ctx.getString(R.string.vb_auto_threads_count, count), if (manual) null else ctx.getString(R.string.vb_auto_builtin_threads))
    }
    @JvmStatic fun idleLine(ctx: Context, prefs: SharedPreferences, choice: String): Line? {
        if (!AutoSettings.enabled(prefs)) return null
        val manual = prefs.contains(LlmPrefs.IDLE_UNLOAD)
        val v = ctx.getString(if (choice == "never") R.string.vb_auto_idle_never else R.string.vb_auto_idle_10m)
        return Line(ctx.getString(R.string.vb_auto_idle_name), manual, v, if (manual) null else ctx.getString(R.string.vb_auto_builtin_idle))
    }

    /** the name of a log key index for the "What changed" list */
    @JvmStatic fun keyName(ctx: Context, idx: Int): String = ctx.getString(when (idx) { 0 -> R.string.vb_auto_wait_name; 1 -> R.string.vb_auto_arrangement_name; 2 -> R.string.vb_auto_spin_name; 4 -> R.string.vb_learned_weights; 5 -> R.string.vb_spelling_channel; 6 -> R.string.vb_function_keys_title; 7 -> R.string.vb_punct_model_title; 8 -> R.string.vb_eager_split; 9 -> R.string.vb_repair_missing_spaces; 10 -> R.string.vb_repair_stray_spaces; 11 -> R.string.vb_number_row_touch_title; 12 -> R.string.vb_space_forgiving; else -> R.string.vb_auto_sample_name })

    /** a logged value in words, by key index */
    @JvmStatic fun valueText(ctx: Context, idx: Int, v: Int): String = when (idx) {
        0 -> ctx.getString(R.string.vb_auto_wait_value, v)
        4, 5, 6, 7, 8, 9, 10, 11, 12 -> ctx.getString(if (v == 1) R.string.vb_auto_on else R.string.vb_auto_off)
        1 -> armName(ctx, v / 2)   // the log holds the arm id: preset x 2 + (1 when the threads sleep)
        2 -> ctx.getString(if (v == 1) R.string.vb_auto_spin_sleep else R.string.vb_auto_spin_spin)
        else -> ctx.getString(R.string.vb_auto_sample_value, v)
    }

    /** the one line the main settings entry shows */
    @JvmStatic fun entrySummary(ctx: Context): String {
        val p = ctx.prefs()
        return ctx.getString(if (AutoSettings.enabled(p)) R.string.vb_auto_summary_on else R.string.vb_auto_summary_off)
    }
}

/** Settings > Let the keyboard choose: the switch, every setting it controls with "Automatic (currently X)" and its reason, a way back for settings the person changed, and what changed. */
@Composable
fun AutoSettingsScreen(onClickBack: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = ctx.prefs()
    var tick by remember { mutableIntStateOf(0) }
    var askOff by rememberSaveable { mutableStateOf(false) }
    SearchSettingsScreen(onClickBack = onClickBack, title = stringResource(R.string.vb_auto_title), settings = emptyList()) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
            Text(stringResource(R.string.vb_auto_intro), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            SwitchPreference(
                name = stringResource(R.string.vb_auto_title),
                key = AutoSettings.PREF_ON,
                default = AutoSettings.DEFAULT_ON,
                description = stringResource(R.string.vb_auto_switch_summary),
                allowCheckedChange = { on -> if (!on) { askOff = true; false } else true },
            ) { AutoSettings.refresh(ctx, prefs); tick++ }
            val tk = tick
            val on = AutoSettings.enabled(prefs)
            val manual = AutoSettings.manualKeys(prefs)
            // always on the screen (a search result must land on it); it does something only while some setting is the person's own
            Preference(
                name = stringResource(R.string.vb_auto_back_all),
                description = stringResource(R.string.vb_auto_back_all_summary, manual.size),
                enabled = on && manual.isNotEmpty(),
                onClick = { AutoSettings.backToAutomatic(ctx, prefs); tick++ },
            )
            if (on) {
                PreferenceCategory(stringResource(R.string.vb_auto_settings_category))
                for (key in AutoSettings.KEYS) {
                    val l = AutoText.line(ctx, prefs, key) ?: continue
                    Preference(name = l.name, description = l.text(ctx), onClick = { if (l.manual) { AutoSettings.backToAutomatic(ctx, prefs, key); tick++ } })
                }
                AutoText.gammaLine(ctx, prefs)?.let { l -> Preference(name = l.name, description = l.text(ctx), onClick = { }) }
                PreferenceCategory(stringResource(R.string.vb_auto_changes_category))
                val log = AutoSettings.changes()
                if (log.isEmpty()) Text(stringResource(R.string.vb_auto_no_changes), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                else for (e in log.asReversed()) Text(
                    stringResource(if (e[3].toInt() == AutoRules.Reason.SAFETY || e[3].toInt() == AutoRules.Reason.CRASH) R.string.vb_auto_change_line_safety else R.string.vb_auto_change_line, AutoText.keyName(ctx, e[0].toInt()), AutoText.valueText(ctx, e[0].toInt(), e[1].toInt()), AutoText.valueText(ctx, e[0].toInt(), e[2].toInt()), e[4]),
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (tk < 0) Text("")
        }
        if (askOff) AlertDialog(
            onDismissRequest = { askOff = false },
            title = { Text(stringResource(R.string.vb_auto_off_title)) },
            text = { Text(stringResource(R.string.vb_auto_off_text)) },
            confirmButton = { TextButton(onClick = { AutoSettings.keepChosenAsManual(ctx, prefs); prefs.edit().putBoolean(AutoSettings.PREF_ON, false).apply(); AutoSettings.refresh(ctx, prefs); askOff = false; tick++ }) { Text(stringResource(R.string.vb_auto_off_keep)) } },
            dismissButton = { TextButton(onClick = { prefs.edit().putBoolean(AutoSettings.PREF_ON, false).apply(); AutoSettings.refresh(ctx, prefs); askOff = false; tick++ }) { Text(stringResource(R.string.vb_auto_off_standard)) } },
        )
    }
}
