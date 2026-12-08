// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import dev.vibeboard.collect.ui.ImportWordsDialog
import helium314.keyboard.latin.R
import helium314.keyboard.settings.SearchScreen
import helium314.keyboard.settings.dialogs.SliderDialog
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test

/** What the person typed or dragged in a settings screen or dialog must survive the activity being re-created on a rotation (these were plain remembered state). */
@RunWith(RobolectricTestRunner::class)
class DraftRotationTest {
    @get:Rule val rule = createComposeRule()
    private fun str(id: Int) = RuntimeEnvironment.getApplication().getString(id)

    @Test fun theSettingsSearchKeepsItsQueryAndStaysOpen() {
        val tester = StateRestorationTester(rule)
        tester.setContent {
            MaterialTheme { SearchScreen<String>(onClickBack = {}, title = { Text("Title") }, filteredItems = { listOf(it) }, itemContent = { Text("found $it") }, content = { Text("plain content") }) }
        }
        rule.onNode(hasContentDescription(str(R.string.label_search_key))).performClick()
        rule.onNode(hasSetTextAction()).performTextInput("swipe")
        rule.onNodeWithText("found swipe").assertExists()
        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("found swipe").assertExists("the query and the open search are lost on a rotation")
    }

    @Test fun theImportWordsDialogKeepsTheTypedList() {
        val tester = StateRestorationTester(rule)
        tester.setContent { MaterialTheme { ImportWordsDialog(onClose = {}) } }
        rule.onNodeWithText(str(R.string.vb_import_from_typed)).performClick()
        rule.onNode(hasSetTextAction()).performTextInput("alpha beta gamma")
        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("alpha beta gamma").assertExists("the typed list is lost on a rotation")
    }

    @Test fun theSliderDialogKeepsTheDraggedValue() {
        val tester = StateRestorationTester(rule)
        tester.setContent { MaterialTheme { SliderDialog(onDismissRequest = {}, onDone = {}, initialValue = 3f, range = 0f..10f) } }
        val slider = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
        rule.onNode(slider).performSemanticsAction(SemanticsActions.SetProgress) { it(7f) }
        rule.onNode(slider).assertRangeInfoEquals(ProgressBarRangeInfo(7f, 0f..10f))
        tester.emulateSavedInstanceStateRestore()
        rule.onNode(slider).assertRangeInfoEquals(ProgressBarRangeInfo(7f, 0f..10f))
    }
}
