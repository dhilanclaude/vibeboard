// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.edit
import helium314.keyboard.latin.R

/** When the setup wizard offers the language model step, and how the settings entry describes the model. */
object LlmSetup {
    const val PREF_SEEN = "vb_llm_setup_seen"

    /**
     * The optional last step of the setup wizard is offered once: not again after it was opened (imported or skipped), and
     * never when a model is already imported. The wizard completes normally either way.
     */
    fun offerStep(prefs: SharedPreferences, modelInstalled: Boolean): Boolean = !modelInstalled && !prefs.getBoolean(PREF_SEEN, false)

    fun markSeen(prefs: SharedPreferences) = prefs.edit { putBoolean(PREF_SEEN, true) }

    const val PREF_AUTO_SHOWN = "vb_llm_setup_auto_shown"

    /**
     * The model step opens by itself ONCE, when the wizard first reaches its last step (the keyboard is enabled and selected), because the setup strongly suggests a model; after that it is
     * only the row on that step, and not at all once it was opened and left or a model is installed. Never more than once.
     */
    fun autoOpen(prefs: SharedPreferences, modelInstalled: Boolean): Boolean = offerStep(prefs, modelInstalled) && !prefs.getBoolean(PREF_AUTO_SHOWN, false)

    fun markAutoShown(prefs: SharedPreferences) = prefs.edit { putBoolean(PREF_AUTO_SHOWN, true) }

    const val PREF_BROWSER_TRIP = "vb_llm_setup_browser_trip"

    /**
     * The model step sent the person to the download page. Back from the browser normally lands on the step again (the browser opens on top of the app's task); where it does not
     * (the app's activity was ended meanwhile, or it was started again from the launcher), the setup opens at the model step once, with the import button, instead of the
     * settings: [browserTripPending] says so until the step is shown again ([endBrowserTrip]) or a model is installed.
     */
    fun markBrowserTrip(prefs: SharedPreferences) = prefs.edit { putBoolean(PREF_BROWSER_TRIP, true) }
    fun endBrowserTrip(prefs: SharedPreferences) { if (prefs.contains(PREF_BROWSER_TRIP)) prefs.edit { remove(PREF_BROWSER_TRIP) } }
    fun browserTripPending(prefs: SharedPreferences, modelInstalled: Boolean): Boolean = !modelInstalled && prefs.getBoolean(PREF_BROWSER_TRIP, false)

    enum class Summary { NONE, KNOWN, UNVERIFIED }

    /** what the entry on the main settings screen shows: nothing imported, a model we know by name, or some GGUF file */
    fun summary(installed: InstalledModel?): Summary = when {
        installed == null -> Summary.NONE
        installed.known != null -> Summary.KNOWN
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
        LlmSetup.Summary.KNOWN -> stringResource(R.string.vb_llm_entry_summary_known, installed!!.known!!.title)
        LlmSetup.Summary.UNVERIFIED -> stringResource(R.string.vb_llm_entry_summary_unverified)
    }
}
