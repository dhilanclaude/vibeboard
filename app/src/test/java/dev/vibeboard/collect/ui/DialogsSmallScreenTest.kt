// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import dev.vibeboard.llm.ModelMemo
import dev.vibeboard.llm.ModelRestoreDialog
import helium314.keyboard.latin.R
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test

/**
 * A small phone (360 x 640 dp) with the largest system font (2.0): the text of a dialog is taller than the dialog, and Material's
 * AlertDialog does not scroll its text slot, so the buttons below the first paragraph were cut off and could not be reached
 * (found by the settings screen walk of bug hunt 12: "Import words" showed only its explanation and half of the first button).
 * The content that holds the options must be a scrolling container.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w360dp-h640dp-xxhdpi")
class DialogsSmallScreenTest {
    @get:Rule val rule = createComposeRule()
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun withLargestFont(content: @androidx.compose.runtime.Composable () -> Unit) = rule.setContent {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, 2.0f)) { MaterialTheme { content() } }
    }

    @Test fun importWordsOptionsScrollAtLargestFont() {
        val contacts = context.getString(R.string.vb_import_from_contacts)
        withLargestFont { ImportWordsDialog(onClose = {}) }
        rule.waitForIdle()
        rule.onNode(hasScrollAction() and hasAnyDescendant(hasText(contacts))).assertExists("the options of the Import words dialog are not in a scrolling container: they are cut off at font scale 2.0")
        rule.onNode(hasScrollAction() and hasAnyDescendant(hasText(context.getString(R.string.vb_import_see)))).assertExists()
    }

    @Test fun missingModelNoticeScrollsAtLargestFont() {
        ModelMemo.restoreNotice = ModelMemo.Notice("Some model, Q8_0", 40_000_000L, null)
        try {
            withLargestFont { ModelRestoreDialog() }
            rule.waitForIdle()
            rule.onNode(hasScrollAction() and hasAnyDescendant(hasText("Some model, Q8_0", substring = true))).assertExists("the missing model notice is not in a scrolling container at font scale 2.0")
        } finally { ModelMemo.restoreNotice = null }
    }
}
