// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import dev.vibeboard.collect.CorrReview
import dev.vibeboard.collect.CorrRow
import dev.vibeboard.collect.ui.BackupSetupRow
import dev.vibeboard.collect.ui.CorrectorChips
import dev.vibeboard.collect.ui.FilterRow
import dev.vibeboard.layout.FnKeys
import dev.vibeboard.llm.ModelDependents
import dev.vibeboard.llm.ModelImport
import dev.vibeboard.llm.ModelStore
import dev.vibeboard.llm.ModelTurnedOnDialog
import dev.vibeboard.llm.TurnOnResult
import dev.vibeboard.llm.TurnOnState
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.dialogs.SliderDialog
import helium314.keyboard.settings.preferences.Preference
import helium314.keyboard.settings.preferences.SwitchPreference
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * TalkBack and touch-size bugs of the Compose settings screens (the semantics tree is what TalkBack walks): a switch or checkbox must be ONE focus stop that carries its
 * label and state (a node with Role.Switch / Role.Checkbox whose merged text has the label, one click action), rows must be at least 48 dp tall, a slider needs a name and
 * a state text, and a glyph that is read aloud as "check mark" needs a description.
 */
@RunWith(RobolectricTestRunner::class)
class A11yBughunt13Test {
    @get:Rule val rule = createComposeRule()
    private val context: Context = RuntimeEnvironment.getApplication()

    @BeforeTest fun clean() { context.prefs().edit().clear().commit() }
    @AfterTest fun cleanAfter() { context.prefs().edit().clear().commit() }

    private fun role(r: Role) = SemanticsMatcher("role is $r") { it.config.getOrNull(SemanticsProperties.Role) == r }
    private val hasClick = SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)

    // ---- 1: the model dialog's switch

    @Test
    fun modelDialogSwitchCarriesItsLabel() {
        val row = ModelDependents.TABLE.first()
        val title = context.getString(row.title)
        val dir = File(context.filesDir, "a11y13-model").apply { mkdirs() }
        val import = ModelImport(context, CoroutineScope(Dispatchers.Default + Job()), { ModelStore(dir) }, {}, turnOn = false)
        rule.setContent { MaterialTheme { ModelTurnedOnDialog(import, listOf(TurnOnResult(row.entry, TurnOnState.ALREADY, false))) } }
        rule.onNode(role(Role.Switch) and hasText(title, substring = true)).assertExists()
        rule.onNode(role(Role.Switch) and hasText(title, substring = true)).assertHeightIsAtLeast(48.dp)
    }

    // ---- 2: the setup wizard's backup row

    @Test
    fun backupSetupSwitchCarriesItsLabel() {
        val title = context.getString(R.string.vb_backup_title)
        rule.setContent { MaterialTheme { BackupSetupRow(Color.White) } }
        rule.onNode(role(Role.Switch) and hasText(title, substring = true)).assertExists()
    }

    // ---- 3: the checkbox row of the slips and import dialogs (their shared composable; the dialogs need the personal store)

    @Test
    fun sharedCheckboxAndSwitchRowsAreOneNamedStop() {
        var checked by mutableStateOf(false)
        rule.setContent { MaterialTheme { Column {
            CheckboxRow(checked, { checked = it }) { Text("some word") }
            SwitchRow(checked, { checked = it }) { Text("some switch") }
        } } }
        rule.onNode(role(Role.Checkbox) and hasText("some word")).assertExists().assertHeightIsAtLeast(48.dp)
        rule.onNode(role(Role.Switch) and hasText("some switch")).assertExists().assertHeightIsAtLeast(48.dp)
        rule.onAllNodes(hasClick, useUnmergedTree = true).assertCountEquals(2)
        rule.onNode(hasText("some word")).performClick()
        assertTrue(checked, "a tap on the label toggles")
    }

    // ---- 4: the correction log's filter row

    @Test
    fun filterRowIsOneCheckboxStop() {
        var on = false
        rule.setContent { MaterialTheme { FilterRow("Only wrong ones", on) { on = it } } }
        rule.onNode(role(Role.Checkbox) and hasText("Only wrong ones")).assertExists().assertHeightIsAtLeast(48.dp)
        rule.onAllNodes(hasClick, useUnmergedTree = true).assertCountEquals(1)
    }

    // ---- 5: the shared preference rows

    @Test
    fun preferenceRowIsAButtonAtLeast48dp() {
        rule.setContent { MaterialTheme { Preference(name = "Plain row", onClick = {}) } }
        rule.onNode(hasText("Plain row") and role(Role.Button)).assertExists().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun switchPreferenceIsOneSwitchStop() {
        rule.setContent { MaterialTheme { SwitchPreference(name = "Switch row", key = "a11y13_switch", default = false) } }
        rule.onNode(role(Role.Switch) and hasText("Switch row")).assertExists().assertHeightIsAtLeast(48.dp)
        rule.onAllNodes(hasClick, useUnmergedTree = true).assertCountEquals(1)
        rule.onNode(role(Role.Switch) and hasText("Switch row")).performClick()
        assertTrue(context.prefs().getBoolean("a11y13_switch", false), "a tap still stores the new value")
    }

    // ---- 6: the slider dialog

    @Test
    fun sliderHasNameAndStateText() {
        rule.setContent { MaterialTheme { SliderDialog(onDismissRequest = {}, onDone = {}, initialValue = 3f, range = 0f..10f, label = "Volume", positionString = { "3 percent" }) } }
        val slider = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
        slider.assert(hasContentDescription("Volume"))
        slider.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "3 percent"))
    }

    // ---- 7: the right/wrong glyphs of the correction log

    @Test
    fun checkAndCrossGlyphsHaveADescription() {
        val row = CorrRow("t", "teh", emptyList(), "the", "teh", "the", "heliboard", "the", "the", "kept")
        rule.setContent { MaterialTheme { CorrectorChips(CorrReview.Item(row, null)) } }
        val glyphs = SemanticsMatcher("has a check or cross glyph") { n ->
            n.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains("✓") || it.text.contains("✗") } == true
        }
        val described = SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)
        val all = rule.onAllNodes(glyphs).fetchSemanticsNodes()
        assertEquals(3, all.size, "keyboard and decoder-with-model chips are right (✓), the decoder chip is wrong (✗)")
        rule.onAllNodes(glyphs and described).assertCountEquals(3)  // the description replaces the glyph that TalkBack would read as "check mark"
    }

    // ---- 8: the popup editor's rows and glyph buttons

    private fun everyDescribedRowIsAButtonOf48dp() {
        val rows = rule.onAllNodes(hasClick and SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
        val n = rows.fetchSemanticsNodes().size
        assertTrue(n > 0, "the dialog lists rows")
        for (i in 0 until n) rows[i].assert(role(Role.Button)).assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun specialKeyRowsAreButtonsOf48dp() {
        rule.setContent { MaterialTheme { dev.vibeboard.settings.SpecialKeyDialog(emptyList(), Color.Black, {}, {}) } }
        everyDescribedRowIsAButtonOf48dp()
    }

    @Test
    fun functionActionRowsAreButtonsOf48dp() {
        rule.setContent { MaterialTheme { dev.vibeboard.settings.FnActionDialog(FnKeys.IDS.first(), null, Color.Black, {}, {}) } }
        everyDescribedRowIsAButtonOf48dp()
    }

    @Test
    fun glyphTextButtonsAre48dp() {
        rule.setContent { MaterialTheme { TextButton(onClick = {}, modifier = Modifier.semantics { contentDescription = "Move up" }) { Text("↑") } } }
        rule.onNode(hasContentDescription("Move up")).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    }
}
