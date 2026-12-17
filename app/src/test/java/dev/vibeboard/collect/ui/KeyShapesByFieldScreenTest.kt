// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.vibeboard.collect.FieldTable
import dev.vibeboard.engine.FieldShapes
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.prefs
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The page "Key shapes by field type", composed for real: a tap on a box must redraw that box at once, both ways (on to off and off to on). A box that kept showing its old state until the page
 * was opened again looked like "the box cannot be unchecked": the cell read the stored value itself while nothing it was given had changed, so it was skipped when the page was composed again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h2000dp-xxhdpi")
class KeyShapesByFieldScreenTest {
    @get:Rule val rule = createComposeRule()
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun name(res: Int) = context.getString(res)

    /** the box of a cell: its description reads "row, column, state." */
    private fun cell(row: Int, col: Int) = SemanticsMatcher("cell ${name(row)} / ${name(col)}") { n ->
        val d = n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(" ") ?: ""
        d.startsWith(name(row) + ", " + name(col) + ",") && n.config.getOrNull(SemanticsProperties.ToggleableState) != null
    }

    private fun shown(row: Int, col: Int): ToggleableState = rule.onNode(cell(row, col)).fetchSemanticsNode().config[SemanticsProperties.ToggleableState]

    private fun show(targets: String = "protected") {
        context.prefs().edit().clear().putString(dev.vibeboard.engine.KeyPriors.MODE_PREF, targets).commit()
        rule.setContent { MaterialTheme { KeyShapesByFieldScreen(onClickBack = {}) } }
        rule.waitForIdle()
    }

    private fun tapAndCheck(row: FieldShapes.Row, rowName: Int, colName: Int, col: FieldTable.Col) {
        val p = context.prefs()
        val before = FieldTable.isOn(row, col, p)
        assertEquals(if (before) ToggleableState.On else ToggleableState.Off, shown(rowName, colName), "start state of $row/$col")
        rule.onNode(cell(rowName, colName)).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(!before, FieldTable.isOn(row, col, p), "stored value after a tap of $row/$col")
        assertEquals(if (before) ToggleableState.Off else ToggleableState.On, shown(rowName, colName), "the box of $row/$col must show the new state at once")
        rule.onNode(cell(rowName, colName)).performClick()
        rule.waitForIdle()
        assertEquals(before, FieldTable.isOn(row, col, p), "stored value after the second tap of $row/$col")
        assertEquals(if (before) ToggleableState.On else ToggleableState.Off, shown(rowName, colName), "the box of $row/$col must show the state of the second tap at once")
    }

    @Test fun everyColumnRedrawsAfterATapBothWays() {
        show()
        tapAndCheck(FieldShapes.Row.EMAIL, R.string.vb_ft_row_email, R.string.vb_ft_col_shapes_long, FieldTable.Col.SHAPES)
        tapAndCheck(FieldShapes.Row.EMAIL, R.string.vb_ft_row_email, R.string.vb_ft_col_shift_long, FieldTable.Col.SHIFT)
        tapAndCheck(FieldShapes.Row.EMAIL, R.string.vb_ft_row_email, R.string.vb_ft_col_pos_long, FieldTable.Col.POSITIONS)
        tapAndCheck(FieldShapes.Row.EMAIL, R.string.vb_ft_row_email, R.string.vb_ft_col_words_long, FieldTable.Col.WORDS)
    }

    @Test fun shiftCellsAreDisabledWithoutKeyTargetsAndSaySo() {
        show(targets = "off")
        rule.onNode(cell(R.string.vb_ft_row_email, R.string.vb_ft_col_shift_long)).performScrollTo().assertIsNotEnabled()
        rule.onNode(cell(R.string.vb_ft_row_email, R.string.vb_ft_col_shapes_long)).assertIsEnabled()
        rule.onNode(hasText(name(R.string.vb_key_shapes_shift_off_note))).assertExists()
    }

    @Test fun learnWordsInThePasswordRowAsksFirstThenUnchecks() {
        show()
        val p = context.prefs()
        val key = FieldTable.key(FieldShapes.Row.PASSWORD, FieldTable.Col.WORDS)
        assertEquals(ToggleableState.Off, shown(R.string.vb_ft_row_password, R.string.vb_ft_col_words_long))
        rule.onNode(cell(R.string.vb_ft_row_password, R.string.vb_ft_col_words_long)).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(false, p.contains(key), "nothing is stored before the warning is confirmed")
        assertEquals(ToggleableState.Off, shown(R.string.vb_ft_row_password, R.string.vb_ft_col_words_long))
        rule.onNodeWithText(name(R.string.vb_fs_warn_confirm)).performClick()
        rule.waitForIdle()
        assertEquals(true, p.getBoolean(key, false))
        assertEquals(ToggleableState.On, shown(R.string.vb_ft_row_password, R.string.vb_ft_col_words_long), "the red box is checked after the confirm")
        rule.onNode(cell(R.string.vb_ft_row_password, R.string.vb_ft_col_words_long)).performClick() // turning it off never asks
        rule.waitForIdle()
        assertEquals(false, p.getBoolean(key, true))
        assertEquals(ToggleableState.Off, shown(R.string.vb_ft_row_password, R.string.vb_ft_col_words_long), "the red box is unchecked at once")
    }

    @Test fun resetRedrawsTheBoxes() {
        show()
        val p = context.prefs()
        val wasOn = FieldTable.isOn(FieldShapes.Row.EMAIL, FieldTable.Col.SHAPES, p)
        rule.onNode(cell(R.string.vb_ft_row_email, R.string.vb_ft_col_shapes_long)).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(if (wasOn) ToggleableState.Off else ToggleableState.On, shown(R.string.vb_ft_row_email, R.string.vb_ft_col_shapes_long))
        rule.onNode(hasText(name(R.string.vb_ft_reset))).performScrollTo().performClick()
        rule.onNodeWithText(name(R.string.vb_ft_reset_confirm)).performClick()
        rule.waitForIdle()
        assertEquals(if (wasOn) ToggleableState.On else ToggleableState.Off, shown(R.string.vb_ft_row_email, R.string.vb_ft_col_shapes_long), "reset shows the defaults at once")
    }
}
