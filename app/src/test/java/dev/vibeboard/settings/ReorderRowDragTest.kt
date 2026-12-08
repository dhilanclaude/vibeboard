// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import helium314.keyboard.settings.dialogs.ReorderDialog
import helium314.keyboard.settings.preferences.ReorderSwitchItem
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The reorder dialogs (keyboard and popup order, toolbar, ...): a row is dragged by a long press anywhere on it, and a row's switch is the whole row since dev186.
 * Dragging a row must move it and leave its switch as it was.
 */
@RunWith(RobolectricTestRunner::class)
class ReorderRowDragTest {
    @get:Rule val rule = createComposeRule()

    private val toggles = mutableListOf<String>()

    private fun showDialog(oldRow: Boolean) {
        rule.setContent {
            MaterialTheme {
                ReorderDialog(
                    onDismissRequest = {}, onConfirmed = {}, items = listOf("alpha", "bravo", "charlie"), getKey = { it },
                    displayItem = { name ->
                        if (oldRow) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(name, Modifier.weight(1f))
                                Switch(checked = false, onCheckedChange = { toggles += name })
                            }
                        } else ReorderSwitchItem(name, {}, false) { toggles += name }
                    },
                )
            }
        }
    }

    private fun dragFirstRowDown(): List<String> {
        rule.onNodeWithText("alpha").performTouchInput {
            down(center)
            advanceEventTime(900)
            moveBy(Offset(0f, 40f))
            advanceEventTime(100)
            moveBy(Offset(0f, 200f))
            advanceEventTime(100)
            up()
        }
        rule.waitForIdle()
        return listOf("alpha", "bravo", "charlie").sortedBy { rule.onNodeWithText(it).getUnclippedBoundsInRoot().top.value }
    }

    @Test fun controlTheOldRowCanBeDraggedAndNothingToggles() {
        showDialog(oldRow = true)
        val order = dragFirstRowDown()
        println("OLD ROW: order=$order toggles=$toggles")
        assertTrue(order.first() != "alpha", "control: the old row drags: $order")
    }

    @Test fun theWholeRowSwitchCanBeDraggedAndDragDoesNotToggle() {
        showDialog(oldRow = false)
        val order = dragFirstRowDown()
        println("NEW ROW: order=$order toggles=$toggles")
        assertTrue(order.first() != "alpha", "the new row must drag as the old one did: $order")
        assertEquals(emptyList(), toggles, "a drag must not toggle the switch")
    }
}
