// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import helium314.keyboard.latin.R

/** When the setup wizard shows the language model step, in which order the steps come, and how the settings entry describes the model. */
object LlmSetup {
    const val PREF_SEEN = "vb_llm_setup_seen"

    /**
     * The steps of the setup wizard, in the order the person goes through them: the welcome screen (stands for "the keyboard is not enabled yet"), enable the keyboard in the
     * system settings, the language model (before the keyboard is switched to, so that nobody takes the switch for the end of the setup and misses it), switch to the
     * the key targets choice ([dev.vibeboard.settings.KeysSetupStep], after the model and before the switch), switch to the keyboard, done. [number] is what the step indicator shows (1 to 6) and what the wizard keeps across a restart.
     */
    enum class WizardStep(val number: Int) { WELCOME(0), ENABLE(1), MODEL(2), KEYS(3), AUTO(4), SWITCH(5), DONE(6) }

    /**
     * The model step is done once a model is installed (imported in the step, or before) or the step was left: "Continue" after an import, or "Continue without a model"
     * ([markSeen]). Not decided by anything else: not by the keyboard being enabled or selected.
     */
    fun modelStepDone(prefs: SharedPreferences, modelInstalled: Boolean): Boolean = modelInstalled || (prefs.getBoolean(PREF_SEEN, false) && !ModelMemo.restoredMissing(prefs))   // restored settings that name a model that is not here: offered again

    /**
     * The step the wizard shows, from the system state and from [modelStepDone]: not enabled -> enable; enabled and the model step not done -> model (also when the keyboard is
     * already selected: the model step is never skipped); then not selected -> switch; selected -> done.
     */
    fun wizardStep(enabled: Boolean, selected: Boolean, modelStepDone: Boolean, keysStepDone: Boolean = true, autoStepDone: Boolean = true): WizardStep = when {
        !enabled -> WizardStep.ENABLE
        !modelStepDone -> WizardStep.MODEL
        !keysStepDone -> WizardStep.KEYS   // after the model, before the switch
        !autoStepDone -> WizardStep.AUTO   // "Let the keyboard choose": after the key targets, before the switch
        !selected -> WizardStep.SWITCH
        else -> WizardStep.DONE
    }

    /** Leaving the model step (imported or skipped) is final: it is not shown again, and the trip to the download page (if one was pending) is over. */
    fun markSeen(prefs: SharedPreferences, modelInstalled: Boolean = false) {
        prefs.edit { putBoolean(PREF_SEEN, true); remove(PREF_BROWSER_TRIP) }
        // the notice is only left when there is a notice: leaving the step with a model installed must not store the acknowledgment, because a backup carries it to a phone where the model is missing
        if (!modelInstalled) ModelMemo.acknowledge(prefs)
    }

    /**
     * The card that suggests a model at the top of the main settings screen: while no model is installed and it was not dismissed. A person who skipped the model step gets it
     * (skipping does not dismiss it); one who imported a model in the step does not.
     */
    fun mainCardShown(modelInstalled: Boolean, dismissed: Boolean): Boolean = !modelInstalled && !dismissed

    const val PREF_BROWSER_TRIP = "vb_llm_setup_browser_trip"

    /**
     * The model step sent the person to the download page. Back from the browser normally lands on the step again (the browser opens on top of the app's task); where it does not
     * (the app's activity was ended meanwhile, or it was started again from the launcher), the setup opens at the model step once, with the import button, instead of the
     * settings: [browserTripPending] makes the settings activity show the wizard, which then starts at the model step because that step is not done ([wizardStep]); the trip ends when the step is shown again
     * ([endBrowserTrip]), when it is left ([markSeen]) or when a model is installed.
     */
    fun markBrowserTrip(prefs: SharedPreferences) = prefs.edit { putBoolean(PREF_BROWSER_TRIP, true) }
    fun endBrowserTrip(prefs: SharedPreferences) { if (prefs.contains(PREF_BROWSER_TRIP)) prefs.edit { remove(PREF_BROWSER_TRIP) } }
    fun browserTripPending(prefs: SharedPreferences, modelInstalled: Boolean): Boolean = !modelInstalled && prefs.getBoolean(PREF_BROWSER_TRIP, false)

    /** the row "The last load of the model did not finish" is on the Language model screen only while a model is installed and its last load did not finish (never grayed out) */
    fun interruptedRowShown(modelInstalled: Boolean, lastLoadDidNotFinish: Boolean): Boolean = modelInstalled && lastLoadDidNotFinish

    enum class Summary { NONE, KNOWN, UNVERIFIED }

    /** what the entry on the main settings screen shows: nothing imported, a model we know by name, or some GGUF file */
    fun summary(installed: InstalledModel?): Summary = when {
        installed == null -> Summary.NONE
        installed.verified -> Summary.KNOWN   // the same check as the Language model screen (InstalledModel.isVerifiedModel): the catalog and the profile table, tt38m and distilgpt2 included
        else -> Summary.UNVERIFIED
    }
}

/** The status line of the "Language model" entry on the main settings screen: "No model imported" or the model's name. */
@Composable
fun llmEntrySummary(): String {
    val ctx = LocalContext.current
    val installed = remember { LlmRuntime.installedModel(ctx) }
    return when (LlmSetup.summary(installed)) {
        LlmSetup.Summary.NONE -> stringResource(R.string.vb_llm_no_model)
        LlmSetup.Summary.KNOWN -> stringResource(R.string.vb_llm_entry_summary_known, installed!!.known?.title ?: installed.displayName ?: "")
        LlmSetup.Summary.UNVERIFIED -> stringResource(R.string.vb_llm_entry_summary_unverified)
    }
}
