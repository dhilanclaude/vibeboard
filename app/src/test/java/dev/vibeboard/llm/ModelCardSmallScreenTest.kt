// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.R
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A narrow screen (the card is laid out in a 130 dp column, which is what a 360 dp phone with the largest system font leaves
 * for the two buttons): the "Import the downloaded file" button must keep a readable width and stay on screen.
 * It was squeezed to a few letters per line, then pushed out of the screen, so a friend could not import a model.
 * (Robolectric's font metrics are small, hence the narrow column instead of a real phone width.)
 */
@RunWith(RobolectricTestRunner::class)
class ModelCardSmallScreenTest {
    @get:Rule val rule = createComposeRule()
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun check(scale: Float) {
        val label = context.getString(R.string.vb_model_card_import)
        val download = context.getString(R.string.vb_model_card_download)
        rule.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, scale)) {
                MaterialTheme { Box(Modifier.width(130.dp)) { MainModelCard() } }
            }
        }
        rule.waitForIdle()
        val imp = rule.onNodeWithText(label).getUnclippedBoundsInRoot()
        val dl = rule.onNodeWithText(download).getUnclippedBoundsInRoot()
        val root = rule.onRoot().getUnclippedBoundsInRoot()
        assertTrue(imp.right - imp.left >= 40.dp, "the import label is squeezed to nothing at font scale $scale: $imp against $dl")
        assertTrue(imp.right <= root.right && imp.left >= root.left, "the import button leaves the screen at font scale $scale: $imp in $root")
    }

    @Test fun importButtonStaysWholeAtNormalFont() = check(1.0f)
    @Test fun importButtonStaysWholeAtLargeFont() = check(1.3f)
    @Test fun importButtonStaysWholeAtLargestFont() = check(2.0f)
}
