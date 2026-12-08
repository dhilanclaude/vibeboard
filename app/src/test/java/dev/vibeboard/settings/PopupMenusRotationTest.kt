// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test

/**
 * "Long-press menus": the page the person picked (and the selected key, the open dialogs) must survive the activity being re-created on a rotation; they were plain remember
 * state, so the screen went back to the letters page with no key selected.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class PopupMenusRotationTest {
    @get:Rule val rule = createComposeRule()
    @Suppress("unused") private val latinIME = Robolectric.setupService(LatinIME::class.java)

    @Test fun thePickedPageSurvivesARecreation() {
        helium314.keyboard.settings.SettingsActivity.settingsContainer = helium314.keyboard.settings.SettingsContainer(latinIME)
        val tester = StateRestorationTester(rule)
        tester.setContent { androidx.compose.material3.MaterialTheme { PopupMenusScreen(onClickBack = {}) } }
        val symbols = latinIME.getString(R.string.vb_pages_symbols)
        val pageNote = latinIME.getString(R.string.vb_pages_note)
        rule.onNode(hasContentDescription(latinIME.getString(R.string.vb_pages_button, symbols))).performScrollTo().performClick()
        rule.onNodeWithText(pageNote, substring = true).assertIsDisplayed()
        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(pageNote, substring = true).assertIsDisplayed()   // still on the Symbols page, not back on the letters
    }
}
