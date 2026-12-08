// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import helium314.keyboard.settings.dialogs.MultiListPickerDialog
import helium314.keyboard.settings.preferences.ReorderSwitchItem
import helium314.keyboard.settings.screens.ColorSettingRow
import helium314.keyboard.settings.screens.SwitchWithDefaultRow
import helium314.keyboard.settings.screens.SubtypeToggleRow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Second round of TalkBack fixes: the remaining switches in the helium314 settings screens must be named and at least 48 dp. */
@RunWith(RobolectricTestRunner::class)
class A11yBughunt13cTest {
    @get:Rule val rule = createComposeRule()

    private fun role(r: Role) = SemanticsMatcher("role is $r") { it.config.getOrNull(SemanticsProperties.Role) == r }

    @Test
    fun multiListPickerRowIsOneNamedSwitch() {
        rule.setContent { MaterialTheme { MultiListPickerDialog(
            onDismissRequest = {}, onConfirmed = {}, initialSelection = emptyList(), items = listOf(1, 2), getItemName = { "item $it" }, title = { Text("T") },
        ) } }
        rule.onNode(role(Role.Switch) and hasText("item 1")).assertExists().assertHeightIsAtLeast(48.dp)
        rule.onNode(role(Role.Switch) and hasText("item 2")).assertExists()
    }

    @Test
    fun reorderItemIsOneNamedSwitch() {
        var checked by mutableStateOf(false)
        rule.setContent { MaterialTheme { ReorderSwitchItem("Clipboard", {}, checked) { checked = it } } }
        rule.onNode(role(Role.Switch) and hasText("Clipboard")).assertExists().assertHeightIsAtLeast(48.dp)
        rule.onNode(hasText("Clipboard")).performClick()
        assertTrue(checked)
    }

    @Test
    fun subtypeRowSwitchIsNamedAndTextIsAButton() {
        var toggled: Boolean? = null
        var opened = false
        rule.setContent { MaterialTheme { SubtypeToggleRow("English (US)", null, false, { opened = true }, { toggled = it }) } }
        rule.onNode(role(Role.Switch) and hasContentDescription("English (US)")).assertExists().performClick()
        assertEquals(true, toggled)
        rule.onNode(role(Role.Button) and hasText("English (US)")).assertExists().assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(opened)
    }

    @Test
    fun colorRowSwitchIsNamedAndSwatchIsAButton() {
        var auto: Boolean? = null
        rule.setContent { MaterialTheme { ColorSettingRow("Key text", Color.Red, "Automatic", true, {}, { auto = it }) } }
        rule.onNode(role(Role.Switch) and hasContentDescription("Key text")).assertExists().performClick()
        assertEquals(false, auto)
        rule.onNode(role(Role.Button) and hasText("Key text", substring = true)).assertExists().assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun switchWithDefaultRowIsOneSwitchAndDefaultButton() {
        var checked = false
        rule.setContent { MaterialTheme { SwitchWithDefaultRow("Number row", checked, { checked = it }, false, {}) } }
        rule.onNode(role(Role.Switch) and hasText("Number row")).assertExists().assertHeightIsAtLeast(48.dp)
        rule.onNode(role(Role.Switch)).performClick()
        assertTrue(checked)
    }
}
