// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.Context
import dev.vibeboard.engine.ModelKeyPriors
import dev.vibeboard.typing.VbTypingSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The table of what an imported model turns on, on real preferences: turned on, user touched, undo, model removed, and the setup step shown once. */
@RunWith(RobolectricTestRunner::class)
class ModelDependentsTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private fun prefs() = ctx.getSharedPreferences("model-dependents-test-" + System.nanoTime(), Context.MODE_PRIVATE)
    private fun store() = PrefsSwitchStore(prefs())

    @Test fun theTableIsTheDecoderEveryWordAndTheModelKeyTargetsWithTheAppsOwnDefaults() {
        val rows = ModelDependents.TABLE.associate { it.entry.key to it.entry }
        assertEquals(setOf(VbTypingSettings.PREF_DECODER_CORRECTS, VbTypingSettings.PREF_MODEL_EVERY_WORD, ModelKeyPriors.PREF), rows.keys)
        assertEquals(VbTypingSettings.DEFAULT_DECODER_CORRECTS, rows[VbTypingSettings.PREF_DECODER_CORRECTS]!!.default)
        assertEquals(VbTypingSettings.DEFAULT_MODEL_EVERY_WORD, rows[VbTypingSettings.PREF_MODEL_EVERY_WORD]!!.default)
        assertEquals(ModelKeyPriors.DEFAULT, rows[ModelKeyPriors.PREF]!!.default)
        assertTrue(rows.values.all { it.on }, "every row turns its switch on")
    }

    @Test fun importTurnsOnWhatIsOffAndLeavesDefaultsAlone() {
        val p = prefs(); val s = PrefsSwitchStore(p)
        val r = SwitchPlan.turnOn(s, ModelDependents.entries())
        val newly = r.filter { it.newly }.map { it.entry.key }.toSet()
        assertTrue(VbTypingSettings.PREF_DECODER_CORRECTS in newly)
        assertEquals(!ModelKeyPriors.DEFAULT, ModelKeyPriors.PREF in newly, "the model table is turned on only where it is not already on by default (generation 1: it is)")
        assertTrue(p.getBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false) && p.getBoolean(ModelKeyPriors.PREF, ModelKeyPriors.DEFAULT))
        // every-word asking is on by the app's own default today: nothing is written for it
        assertEquals(VbTypingSettings.DEFAULT_MODEL_EVERY_WORD, p.getBoolean(VbTypingSettings.PREF_MODEL_EVERY_WORD, VbTypingSettings.DEFAULT_MODEL_EVERY_WORD))
        if (VbTypingSettings.DEFAULT_MODEL_EVERY_WORD) assertFalse(p.contains(VbTypingSettings.PREF_MODEL_EVERY_WORD))
    }

    @Test fun whatTheUserTurnedOffBeforeStaysOffAndUndoAndRemovalWork() {
        val p = prefs(); val s = PrefsSwitchStore(p)
        p.edit().putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false).apply()   // the user's own choice
        SwitchPlan.turnOn(s, ModelDependents.entries())
        assertFalse(p.getBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true), "never turned on over the user's choice")
        assertTrue(p.getBoolean(ModelKeyPriors.PREF, ModelKeyPriors.DEFAULT))
        SwitchPlan.onModelRemoved(s, ModelDependents.entries())           // the model was removed
        assertFalse(p.contains(ModelKeyPriors.PREF), "back to the no-model behavior")
        assertFalse(p.getBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true), "the user's choice stays")
        SwitchPlan.turnOn(s, ModelDependents.entries()); SwitchPlan.undo(s, ModelDependents.entries())
        assertFalse(p.contains(ModelKeyPriors.PREF)); assertFalse(SwitchPlan.turnOn(s, ModelDependents.entries()).any { it.newly }, "undone: not turned on again")
    }

    @Test fun theSetupStepOpensByItselfOnceAndNeverWhenAModelIsThere() {
        val p = prefs()
        assertTrue(LlmSetup.autoOpen(p, modelInstalled = false))
        LlmSetup.markAutoShown(p)
        assertFalse(LlmSetup.autoOpen(p, modelInstalled = false), "once")
        assertTrue(LlmSetup.offerStep(p, modelInstalled = false), "the row on the last step stays until skipped or done")
        assertFalse(LlmSetup.autoOpen(prefs(), modelInstalled = true))
        val q = prefs(); LlmSetup.markSeen(q)
        assertFalse(LlmSetup.autoOpen(q, modelInstalled = false), "skipped: never again")
    }
}
