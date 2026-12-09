// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.llm.LlmSetup
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The key targets step of the setup wizard: Balanced (the default) or Free, neither preselected, written to the existing preference; Free also turns on the pause button unless the
 * person set that switch before (the same rule on the Key targets row of the settings, [KeyTargets.freeTurnsOnPauseButton]).
 */
@RunWith(RobolectricTestRunner::class)
class KeysSetupTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private fun prefs() = ctx.getSharedPreferences("keys-setup-test-" + System.nanoTime(), Context.MODE_PRIVATE)
    private val pause = KeyPriors.PAUSE_KEY_PREF

    @Test fun neitherCardIsPreselectedAndContinueNeedsAChoice() {
        assertNull(KeysSetup.INITIAL, "the step opens with nothing selected")
        assertFalse(KeysSetup.canContinue(KeysSetup.INITIAL), "Continue is not available before a choice")
        assertFalse(KeysSetup.canContinue("protected"))
        assertFalse(KeysSetup.canContinue(""))
        assertTrue(KeysSetup.canContinue(KeysSetup.BALANCED))
        assertTrue(KeysSetup.canContinue(KeysSetup.FREE))
        assertFalse(KeysSetup.apply(prefs(), KeysSetup.INITIAL), "nothing chosen writes nothing, so the shipped default stays")
    }

    @Test fun balancedIsTheShippedDefaultAndNothingIsWrittenWhenItIsChosen() {
        val p = prefs()
        assertEquals(KeysSetup.BALANCED, KeysSetup.current(p), "what the keyboard has without a choice is Balanced, unchanged")
        assertEquals(KeyPriors.DEFAULT_MODE.pref, KeysSetup.BALANCED, "the stored default did not change")
        assertTrue(KeysSetup.offered(p))
        assertFalse(KeysSetup.apply(p, KeysSetup.BALANCED), "continuing with Balanced writes nothing")
        assertEquals(emptySet<String>(), p.all.keys)
    }

    @Test fun freeWritesTheKeyTargetsPreferenceAndTheButtonSwitchAndNothingElse() {
        val p = prefs()
        assertTrue(KeysSetup.apply(p, KeysSetup.FREE))
        assertEquals(mapOf<String, Any?>(KeyPriors.MODE_PREF to "free", pause to true), p.all)
        assertEquals("vb_key_targets", KeyPriors.MODE_PREF, "the key did not change")
        assertEquals(KeysSetup.FREE, KeysSetup.current(p))
        assertFalse(KeysSetup.apply(p, KeysSetup.FREE), "no second write for the same choice")
        assertTrue(KeysSetup.apply(p, KeysSetup.BALANCED), "changing back is written")
        assertEquals(mapOf<String, Any?>(KeyPriors.MODE_PREF to "balanced", pause to true), p.all, "switching away from Free leaves the button as it is")
    }

    // Free turns on the pause button (the strip's diagonal arrows) unless the person set that switch before: setup path
    @Test fun setupFreeTurnsTheButtonOnWhenNeverTouched() {
        val p = prefs()
        assertFalse(p.contains(pause), "a fresh install has no stored value for the switch")
        assertFalse(KeyPriors.PAUSE_KEY_DEFAULT, "the default of the switch itself is unchanged")
        assertTrue(KeysSetup.apply(p, KeysSetup.FREE))
        assertTrue(p.getBoolean(pause, KeyPriors.PAUSE_KEY_DEFAULT))
    }

    @Test fun setupFreeKeepsAButtonTheUserTurnedOff() {
        val p = prefs()
        p.edit().putBoolean(pause, false).commit()   // the switch's row stores a value only when it is toggled: this is an explicit "off"
        assertTrue(KeysSetup.apply(p, KeysSetup.FREE), "the mode is written")
        assertEquals("free", p.getString(KeyPriors.MODE_PREF, null))
        assertFalse(p.getBoolean(pause, true), "the button stays off")
    }

    @Test fun setupFreeKeepsAButtonTheUserTurnedOn() {
        val p = prefs()
        p.edit().putBoolean(pause, true).commit()
        assertTrue(KeysSetup.apply(p, KeysSetup.FREE))
        assertTrue(p.getBoolean(pause, false))
        assertFalse(KeysSetup.apply(p, KeysSetup.FREE))
    }

    @Test fun setupBalancedNeverTouchesTheButton() {
        val p = prefs()
        assertFalse(KeysSetup.apply(p, KeysSetup.BALANCED))
        assertFalse(p.contains(pause))
        p.edit().putBoolean(pause, false).commit()
        KeysSetup.apply(p, KeysSetup.FREE)
        KeysSetup.apply(p, KeysSetup.BALANCED)
        assertFalse(p.getBoolean(pause, true))
    }

    @Test fun anInstallThatAlreadyHasFreeAndNeverTouchedTheButtonGetsItWhenFreeIsChosenInSetup() {
        val p = prefs()
        p.edit().putString(KeyPriors.MODE_PREF, "free").commit()
        assertTrue(KeysSetup.apply(p, KeysSetup.FREE), "the person picked Free: the button follows even though the mode was already Free")
        assertTrue(p.getBoolean(pause, false))
    }

    // settings path: the Key targets row calls this with the chosen value after storing it
    @Test fun settingsFreeTurnsTheButtonOnWhenNeverTouched() {
        val p = prefs()
        p.edit().putString(KeyPriors.MODE_PREF, "free").commit()   // the row has stored the mode
        assertTrue(KeyTargets.freeTurnsOnPauseButton(p, "free"))
        assertEquals(mapOf<String, Any?>(KeyPriors.MODE_PREF to "free", pause to true), p.all)
    }

    @Test fun settingsFreeKeepsExplicitChoices() {
        val off = prefs(); off.edit().putBoolean(pause, false).commit()
        assertFalse(KeyTargets.freeTurnsOnPauseButton(off, "free"))
        assertFalse(off.getBoolean(pause, true), "explicitly off stays off")
        val on = prefs(); on.edit().putBoolean(pause, true).commit()
        assertFalse(KeyTargets.freeTurnsOnPauseButton(on, "free"), "nothing to write")
        assertTrue(on.getBoolean(pause, false), "explicitly on stays on")
    }

    @Test fun settingsOtherModesLeaveTheButtonAsItIs() {
        for (m in listOf("off", "protected", "balanced", "nonsense", null)) {
            val p = prefs()
            assertFalse(KeyTargets.freeTurnsOnPauseButton(p, m), "$m")
            assertFalse(p.contains(pause), "$m")
        }
        val on = prefs(); on.edit().putBoolean(pause, true).commit()
        KeyTargets.freeTurnsOnPauseButton(on, "protected")
        assertTrue(on.getBoolean(pause, false), "leaving Free does not switch it off")
    }

    @Test fun theSwitchIsOnlyEverWrittenByItsOwnRowAndByFree() {
        // the rule reads "no stored value = never touched": a migration that wrote the switch would break it
        assertFalse(DefaultGenerations.clearKeys().contains(pause))
        assertFalse(DefaultGenerations.GENERATIONS.any { g -> g.changes.any { it.key == pause } }, "the defaults migration does not list the switch")
    }

    @Test fun theFirstRunLineAboutLearningIsTheTrueOne() {
        // the wizard's first step, with the learned-data switch in its default position (on)
        assertEquals(
            "Vibeboard learns your words and how you type, on this phone. It keeps numbers about where your taps land and how fast you type, and records nothing in password fields. " +
                "Nothing leaves the phone unless you export or share it yourself, or Android's backup is on. " +
                "Android's backup carries your settings and layouts and a plain copy of what the keyboard learned (your words, typing history and key statistics). It does not carry your clipboard history. " +
                "You can see, switch off or erase all of it in Settings > Your data and privacy.",
            dev.vibeboard.collect.BackupWording.learningLine(ctx, dev.vibeboard.collect.LearnedBackup.DEFAULT))
    }

    @Test fun theStripReadsTheSwitchWhereFreeWritesIt() {
        assertEquals("vb_key_targets_pause_button", pause, "the stored key did not change")
        val p = prefs()
        KeysSetup.apply(p, KeysSetup.FREE)
        assertTrue(p.getBoolean(KeyPriors.PAUSE_KEY_PREF, KeyPriors.PAUSE_KEY_DEFAULT), "what SuggestionStripView.updatePauseKey reads")
    }

    @Test fun onlyTheTwoChoicesAreWrittenAndOtherModesAreNotAsked() {
        val p = prefs()
        assertFalse(KeysSetup.apply(p, "protected"))
        assertFalse(KeysSetup.apply(p, "off"))
        assertFalse(KeysSetup.apply(p, "nonsense"))
        assertEquals(emptySet<String>(), p.all.keys)
        p.edit().putString(KeyPriors.MODE_PREF, "protected").commit()
        assertFalse(KeysSetup.offered(p), "someone who chose Protected is not asked")
        p.edit().putString(KeyPriors.MODE_PREF, "off").commit()
        assertFalse(KeysSetup.offered(p))
        p.edit().putString(KeyPriors.MODE_PREF, "free").commit()
        assertTrue(KeysSetup.offered(p), "Free is preselected for someone who has it")
    }

    @Test fun theStepComesAfterTheModelAndBeforeTheSwitch() {
        fun step(enabled: Boolean, selected: Boolean, model: Boolean, keys: Boolean) = LlmSetup.wizardStep(enabled, selected, model, keys)
        val s = LlmSetup.WizardStep.entries
        assertEquals(listOf(s[0], s[1], s[2], s[3], s[4], s[5], s[6]), s)
        assertEquals(listOf("WELCOME", "ENABLE", "MODEL", "KEYS", "AUTO", "SWITCH", "DONE"), s.map { it.name })
        assertEquals(LlmSetup.WizardStep.MODEL, step(true, false, model = false, keys = false), "the model first")
        assertEquals(LlmSetup.WizardStep.KEYS, step(true, false, model = true, keys = false), "then the key targets, before the switch")
        assertEquals(LlmSetup.WizardStep.SWITCH, step(true, false, model = true, keys = true))
        assertEquals(LlmSetup.WizardStep.DONE, step(true, true, model = true, keys = true))
        assertEquals(LlmSetup.WizardStep.ENABLE, step(false, false, model = true, keys = false), "never before the keyboard is enabled")
        assertEquals(LlmSetup.WizardStep.SWITCH, LlmSetup.wizardStep(true, false, true), "without the flag the old order holds")
    }

    @Test fun theStillsAreSmall() {
        val appDir = File(".").absoluteFile.let { if (File(it, "src/main").isDirectory) it else File(it, "app") }.canonicalFile
        for (dir in listOf("drawable-nodpi", "drawable-night-nodpi")) for (n in listOf("setup_keys_balanced.png", "setup_keys_free.png")) {
            val f = File(appDir, "src/main/res/$dir/$n")
            assertTrue(f.isFile, "$dir/$n exists")
            assertTrue(f.length() in 1..60_000, "$dir/$n is ${f.length()} bytes")
        }
    }
}
