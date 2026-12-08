// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.vibeboard.auto.AutoSettings
import dev.vibeboard.auto.AutoSetup
import dev.vibeboard.auto.AutoSetupStep
import dev.vibeboard.engine.KeyPriors
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Setup wizard, rotation: what the person picked on the key targets step and on "Let the keyboard choose" must survive the activity being recreated in the other orientation, where the
 * wizard lays its steps out in a Row (wide) instead of a Column (narrow), so that the step sits at another place in the composition (a rememberSaveable inside the step was lost then, and
 * Continue wrote the wrong setting). The harness mirrors WelcomeWizard: the chosen value is held above the layout switch and saved there.
 */
@RunWith(RobolectricTestRunner::class)
class WizardRotationTest {
    @get:Rule val rule = createComposeRule()
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private fun str(id: Int) = ctx.getString(id)

    @Composable
    private fun Layout(wide: Boolean, step: @Composable () -> Unit) {
        if (wide) Row { Box { Text("big") }; Box { step() } } else Column { Text("big"); step() }
    }

    private fun keysHarness(tester: StateRestorationTester, wide: () -> Boolean) = tester.setContent {
        MaterialTheme {
            var chosen by rememberSaveable { mutableStateOf(KeysSetup.INITIAL) }
            Layout(wide()) { KeysSetupStep(chosen, { chosen = it }) {} }
        }
    }

    private fun autoHarness(tester: StateRestorationTester, wide: () -> Boolean) = tester.setContent {
        MaterialTheme {
            var chosen by rememberSaveable { mutableStateOf(AutoSetup.INITIAL) }
            Layout(wide()) { AutoSetupStep(chosen, { chosen = it }) {} }
        }
    }

    @Test fun keysChoiceSurvivesPortraitToLandscapeAndBack() {
        var wide by mutableStateOf(false)
        val tester = StateRestorationTester(rule)
        keysHarness(tester) { wide }
        val free = str(R.string.vb_keys_setup_free)
        val balanced = str(R.string.vb_keys_setup_balanced)
        rule.onNodeWithText(free).assertIsNotSelected()
        rule.onNodeWithText(free).performClick()
        rule.onNodeWithText(free).assertIsSelected()
        wide = true
        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(free).assertIsSelected()
        rule.onNodeWithText(balanced).assertIsNotSelected()
        // the other direction: choose in landscape, rotate to portrait
        rule.onNodeWithText(balanced).performClick()
        rule.onNodeWithText(balanced).assertIsSelected()
        wide = false
        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(balanced).assertIsSelected()
        rule.onNodeWithText(free).assertIsNotSelected()
    }

    @Test fun keysContinueWritesWhatWasChosenBeforeTheRotation() {
        var wide by mutableStateOf(false)
        val tester = StateRestorationTester(rule)
        keysHarness(tester) { wide }
        rule.onNodeWithText(str(R.string.vb_keys_setup_free)).performClick()
        wide = true
        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(str(R.string.vb_keys_setup_continue)).performScrollTo().performClick()
        assertEquals("free", ctx.prefs().getString(KeyPriors.MODE_PREF, null), "Continue stored the choice made before the rotation")
    }

    @Test fun autoChoiceSurvivesPortraitToLandscapeAndBackAndContinueWritesIt() {
        var wide by mutableStateOf(false)
        val tester = StateRestorationTester(rule)
        autoHarness(tester) { wide }
        val yes = str(R.string.vb_auto_setup_yes)
        val no = str(R.string.vb_auto_setup_no)
        rule.onNodeWithText(yes).assertIsSelected()   // the preselected card
        rule.onNodeWithText(no).performClick()
        wide = true
        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(no).assertIsSelected()
        rule.onNodeWithText(yes).assertIsNotSelected()
        wide = false
        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(no).assertIsSelected()
        rule.onNodeWithText(str(R.string.vb_auto_setup_continue)).performClick()
        assertFalse(ctx.prefs().getBoolean(AutoSettings.PREF_ON, true), "No was chosen before the rotations: the switch is stored off")
    }
}
