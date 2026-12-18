// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import dev.vibeboard.llm.LlmAuto
import dev.vibeboard.llm.LlmPrefs
import dev.vibeboard.typing.VbTypingSettings
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The resolver and the upgrade rule: a stored value is the person's and always wins; only a setting with no stored value can be automatic; the automatic value is never written to the
 * setting's own preference; "back to automatic" removes the stored value; the state is numbers only and survives a restart.
 */
@RunWith(RobolectricTestRunner::class)
class AutoSettingsTest {
    private lateinit var prefs: android.content.SharedPreferences

    @Before fun fresh() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("vb_auto_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        AutoSettings.resetForTest()
        AutoSettings.refresh(prefs)
    }

    /** a decision as the chooser would make it, through the same state machine, without a phone */
    private fun decideWait(value: Int) {
        val f = AutoSettings::class.java.getDeclaredField("states"); f.isAccessible = true
        @Suppress("UNCHECKED_CAST") val st = f.get(AutoSettings) as Array<AutoRules.ChooserState>
        st[AutoSettings.C_WAIT] = AutoRules.ChooserState(AutoRules.DECIDED, value, 100, changes = 1)
    }

    @Test fun theSwitchIsOnByDefault() { assertTrue(AutoSettings.DEFAULT_ON); assertTrue(AutoSettings.enabled(prefs)) }

    @Test fun nothingDecidedMeansTheDefault() {
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_WAIT))
        assertEquals(80, VbTypingSettings.llmWaitMs(prefs))
    }

    @Test fun anAutomaticValueActsWhereNothingIsStored() {
        decideWait(100)
        assertEquals(100, VbTypingSettings.llmWaitMs(prefs))
        assertFalse(prefs.contains(AutoSettings.K_WAIT), "the automatic value is not written to the setting's preference")
    }

    @Test fun aValueTheyAlreadySetStaysManualEvenIfItEqualsTheDefault() {
        prefs.edit().putInt(AutoSettings.K_WAIT, 80).commit()     // set by hand before the feature existed: equal to the default, still theirs
        decideWait(120)
        assertEquals(80, VbTypingSettings.llmWaitMs(prefs))
        assertTrue(AutoSettings.isManual(prefs, AutoSettings.K_WAIT))
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_WAIT))
        assertEquals(1, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_WAIT }.state)
    }

    @Test fun theUpgradeRuleOnlySettingsAtTheirDefaultBecomeAutomatic() {
        // an upgraded install: the wait was set by hand, the preset was not
        prefs.edit().putInt(AutoSettings.K_WAIT, 40).commit()
        val rows = AutoSettings.rows(prefs).associateBy { it.key }
        assertEquals(1, rows[AutoSettings.K_WAIT]!!.state)       // manual
        assertEquals(0, rows[AutoSettings.K_PRESET]!!.state)     // automatic
        assertEquals(0, rows[AutoSettings.K_SPIN]!!.state)
        assertEquals(0, rows[AutoSettings.K_SAMPLE]!!.state)
    }

    @Test fun aManualChangeTakesTheSettingOutOfAutomatic() {
        decideWait(100)
        assertEquals(100, VbTypingSettings.llmWaitMs(prefs))
        prefs.edit().putInt(AutoSettings.K_WAIT, 50).commit()    // the person moves the slider
        assertEquals(50, VbTypingSettings.llmWaitMs(prefs))
        assertEquals(1, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_WAIT }.state)
    }

    @Test fun backToAutomaticRemovesTheStoredValues() {
        prefs.edit().putInt(AutoSettings.K_WAIT, 50).putBoolean(AutoSettings.K_SPIN, false).putString(AutoSettings.K_SAMPLE, "2").commit()
        assertEquals(3, AutoSettings.manualKeys(prefs).size)
        AutoSettings.backToAutomatic(RuntimeEnvironment.getApplication(), prefs)
        assertTrue(AutoSettings.manualKeys(prefs).isEmpty())
        assertEquals(80, VbTypingSettings.llmWaitMs(prefs))
    }

    @Test fun withTheSwitchOffNothingIsAutomatic() {
        decideWait(100)
        prefs.edit().putBoolean(AutoSettings.PREF_ON, false).commit()
        AutoSettings.refresh(prefs)
        assertEquals(80, VbTypingSettings.llmWaitMs(prefs))
        assertEquals(-1, LlmAuto.preset)
        assertEquals(2, AutoSettings.rows(prefs).first().state)
    }

    @Test fun keepWhatItChoseWritesTheValuesAsTheirOwn() {
        decideWait(100)
        AutoSettings.keepChosenAsManual(RuntimeEnvironment.getApplication(), prefs)
        assertEquals(100, prefs.getInt(AutoSettings.K_WAIT, -1))
        prefs.edit().putBoolean(AutoSettings.PREF_ON, false).commit(); AutoSettings.refresh(prefs)
        assertEquals(100, VbTypingSettings.llmWaitMs(prefs))
    }

    @Test fun theThreadResolverFollowsTheAutomaticArrangementOnlyWhenNothingIsStored() {
        LlmAuto.preset = 2; LlmAuto.wait = 0
        assertEquals(2, LlmPrefs.threadPreset(prefs)); assertFalse(LlmPrefs.wait(prefs))
        prefs.edit().putInt(LlmPrefs.THREAD_PRESET, 0).putBoolean(LlmPrefs.WAIT, true).commit()
        assertEquals(0, LlmPrefs.threadPreset(prefs)); assertTrue(LlmPrefs.wait(prefs))
        LlmAuto.preset = -1; LlmAuto.wait = -1
    }

    @Test fun theStateIsNumbersOnlyAndSurvivesARestart() {
        decideWait(100)
        AutoSettings.onAsked(true, 20f, 10f)
        val text = AutoSettings.encode()
        assertTrue(text.all { it.isDigit() || it == ',' || it == '-' }, "numbers and commas only")
        assertTrue(text.length < 1024, "under 1 KB")
        AutoSettings.resetForTest(); AutoSettings.refresh(prefs)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_WAIT))
        AutoSettings.decode(text)
        assertEquals(100, AutoSettings.valueFor(prefs, AutoSettings.K_WAIT))
    }

    @Test fun anotherRuleVersionInTheStoredStateIsIgnored() {
        decideWait(100)
        val parts = AutoSettings.encode().split(',').toMutableList(); parts[1] = (AutoRules.RULE_VERSION + 5).toString()
        AutoSettings.resetForTest(); AutoSettings.refresh(prefs)
        AutoSettings.decode(parts.joinToString(","))
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_WAIT))
    }

    @Test fun anUnreadableStateIsIgnored() {
        AutoSettings.resetForTest()
        try { AutoSettings.decode("1,1,xyz") } catch (_: Exception) { /* the loader catches this; decode may throw */ }
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_WAIT))
    }

    @Test fun theExportMemberIsNumbersAndKeyNames() {
        decideWait(100)
        val j = AutoSettings.exportJson(prefs)
        assertTrue(j.startsWith("{\"v\":1,\"on\":1")); assertTrue(j.contains("\"vb_llm_wait_ms\",0,1,100"))
        assertFalse(j.contains("hello"), "no letters except the field and key names")
    }

    @Test fun setupAsksWithYesPreselectedAndNoStoresTheSwitchOff() {
        assertEquals(AutoSetup.YES, AutoSetup.INITIAL)
        assertFalse(AutoSetup.apply(prefs, AutoSetup.YES)); assertFalse(prefs.contains(AutoSettings.PREF_ON))
        assertTrue(AutoSetup.apply(prefs, AutoSetup.NO)); assertFalse(AutoSettings.enabled(prefs))
        assertTrue(AutoSetup.apply(prefs, AutoSetup.YES)); assertTrue(AutoSettings.enabled(prefs)); assertFalse(prefs.contains(AutoSettings.PREF_ON))
    }

    @Test fun onAskedFillsTheWindowsAndNeverBreaksWithTheSwitchOff() {
        AutoSettings.onAsked(true, 30f, 40f); AutoSettings.onAsked(false, null, null)
        assertEquals(2, AutoSettings.progress().first)
        prefs.edit().putBoolean(AutoSettings.PREF_ON, false).commit(); AutoSettings.refresh(prefs)
        AutoSettings.onAsked(true, 30f, 40f)
        assertEquals(2, AutoSettings.progress().first)
    }

    @Test fun theWizardAsksAfterTheKeyTargetsAndBeforeTheSwitch() {
        val W = dev.vibeboard.llm.LlmSetup.WizardStep.AUTO
        assertEquals(W, dev.vibeboard.llm.LlmSetup.wizardStep(true, false, true, keysStepDone = true, autoStepDone = false))
        assertEquals(dev.vibeboard.llm.LlmSetup.WizardStep.KEYS, dev.vibeboard.llm.LlmSetup.wizardStep(true, false, true, keysStepDone = false, autoStepDone = false))
        assertEquals(dev.vibeboard.llm.LlmSetup.WizardStep.SWITCH, dev.vibeboard.llm.LlmSetup.wizardStep(true, false, true, keysStepDone = true, autoStepDone = true))
        assertEquals(5, dev.vibeboard.llm.LlmSetup.WizardStep.SWITCH.number)
    }

    @Test fun theScreenAlwaysShowsTheValueInEffect() {
        // nothing stored, the keyboard chose spinning and a wait of 100: what a switch thumb and a slider show is what is in effect
        decideWait(100); LlmAuto.preset = 2; LlmAuto.wait = 0
        assertEquals(100, VbTypingSettings.llmWaitMs(prefs)); assertFalse(LlmPrefs.wait(prefs)); assertEquals(2, LlmPrefs.threadPreset(prefs))
        val rows = AutoSettings.rows(prefs)
        assertEquals(100, rows.first { it.key == AutoSettings.K_WAIT }.value)
        // the person taps the switch to on: manual at the value tapped to, and the screen follows
        prefs.edit().putBoolean(LlmPrefs.WAIT, true).commit()
        assertTrue(LlmPrefs.wait(prefs)); assertEquals(1, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_SPIN }.state)
        LlmAuto.preset = -1; LlmAuto.wait = -1
    }

    @Test fun theSwitchAndTheSliderOfTheModelScreenAreRenderedFromTheResolvedValue() {
        // the stored defaults stay literal (VbDefaultsTest) and the rows pass the resolved value as `shown`
        val src = java.io.File("src/main/java/dev/vibeboard/llm/LanguageModelScreen.kt").readText()
        assertTrue(src.contains("shown = LlmPrefs.wait(prefs)"), "the Threads wait switch must show the value in effect")
        assertTrue(src.contains("shown = dev.vibeboard.typing.VbTypingSettings.llmWaitMs(prefs)"), "the model wait slider must show the value in effect")
        assertTrue(src.contains("default = true,"), "the stored default of the switch stays literal")
        val sw = java.io.File("src/main/java/helium314/keyboard/settings/preferences/SwitchPreference.kt").readText()
        assertTrue(sw.contains("prefs.getBoolean(key, shown ?: default)"))
    }

    @Test fun theKeyTargetModeAndTheTouchTailAreNeverAutomatic() {
        assertTrue("vb_touch_tail" in AutoSettings.NEVER_AUTOMATIC); assertTrue("vb_key_targets" in AutoSettings.NEVER_AUTOMATIC)
        assertTrue(AutoSettings.KEYS.none { it in AutoSettings.NEVER_AUTOMATIC }, "no controlled setting is a never-automatic one")
        assertTrue(AutoSettings.rows(prefs).none { it.key in AutoSettings.NEVER_AUTOMATIC })
        val exp = AutoSettings.exportJson(prefs)
        assertFalse(exp.contains("vb_touch_tail") || exp.contains("vb_key_targets"), "neither is in the auto export")
        // the only settings that may be automatic in phase A
        assertEquals(setOf("vb_llm_wait_ms", "vb_llm_thread_preset", "vb_llm_threads_wait", "vb_shadow_sample_every", "vb_learned_weights", "vb_spelling_channel", "vb_function_key_targets", "vb_punct_model", "vb_eager_split", "vb_repair_missing_spaces", "vb_repair_stray_spaces", "vb_number_row_by_touch", "vb_space_forgiving"), AutoSettings.KEYS.toSet())
    }

    @Test fun aSettingSetByHandShowsTheValueTheySet() {
        decideWait(120)
        prefs.edit().putInt(AutoSettings.K_WAIT, 50).putInt(LlmPrefs.THREAD_PRESET, 2).putBoolean(LlmPrefs.WAIT, false).putString(AutoSettings.K_SAMPLE, "2").commit()
        val r = AutoSettings.rows(prefs).associateBy { it.key }
        assertEquals(50, r[AutoSettings.K_WAIT]!!.value); assertEquals(2, r[AutoSettings.K_PRESET]!!.value); assertEquals(0, r[AutoSettings.K_SPIN]!!.value); assertEquals(2, r[AutoSettings.K_SAMPLE]!!.value)
        assertTrue(AutoSettings.rows(prefs).filter { it.key in setOf(AutoSettings.K_WAIT, AutoSettings.K_PRESET, AutoSettings.K_SPIN, AutoSettings.K_SAMPLE) }.all { it.state == 1 })
    }

    @Test fun backToAutomaticForOneSettingClearsOnlyThatStoredValue() {
        val app = RuntimeEnvironment.getApplication()
        prefs.edit().putInt(AutoSettings.K_WAIT, 50).putInt(LlmPrefs.THREAD_PRESET, 2).commit()
        assertFalse(AutoSettings.backToAutomatic(app, prefs, AutoSettings.K_SPIN), "nothing stored: nothing to clear")
        assertTrue(AutoSettings.backToAutomatic(app, prefs, AutoSettings.K_WAIT))
        assertFalse(prefs.contains(AutoSettings.K_WAIT)); assertTrue(prefs.contains(LlmPrefs.THREAD_PRESET), "the other manual setting stays")
        assertEquals(80, VbTypingSettings.llmWaitMs(prefs))
        assertEquals(0, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_WAIT }.state)
        assertFalse(AutoSettings.backToAutomatic(app, prefs, "vb_touch_tail"), "a setting that is never automatic is not handled here")
        // the model screen places the row under the three settings
        val src = java.io.File("src/main/java/dev/vibeboard/llm/LanguageModelScreen.kt").readText()
        for (k in listOf("K_WAIT", "K_SPIN", "K_PRESET")) assertTrue(src.contains("AutoBackRow(dev.vibeboard.auto.AutoSettings.$k)"), "no Back to automatic under $k")
    }
}
