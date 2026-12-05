// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The status row of "Fix message" has one height in every state, so that the keyboard does not grow or shrink (and the app behind it does not jump) when the progress line is
 * replaced by the summary or by "No changes found" at the moment a corrected word flashes.
 */
@RunWith(RobolectricTestRunner::class)
class FixPanelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val longNote = "No changes found.\nFix message is not tuned for this model; fewer fixes are proposed. And a good deal more text so that it cannot fit in two lines of a narrow phone."

    private fun height(p: FixMessagePanel, widthPx: Int = 1080): Int {
        p.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        return p.measuredHeight
    }

    @Test fun checkingSummaryAndMessagesHaveTheSameFixedHeight() {
        val p = FixMessagePanel(context)
        val h = p.statusHeightPx()
        assertTrue(h > 0)
        assertEquals(h, height(p), "a new panel is already at its final height")
        p.showWorking { }
        assertEquals(h, height(p), "checking")
        p.showSummary("1 fix: test. Tap to review.") { }
        assertEquals(h, height(p), "summary")
        p.showSummary("3 fixes: message, receive, tomorrow. Tap to review.\nFix message is not tuned for this model; fewer fixes are proposed.") { }
        assertEquals(h, height(p), "summary with the note of an untuned model")
        p.showMessage("No changes found.") { }
        assertEquals(h, height(p), "no changes")
        p.showMessage(longNote) { }
        assertEquals(h, height(p), "a long message is cut off, the row does not grow")
        p.showMessage("This app does not let the keyboard read the whole text.") { }
        assertEquals(h, height(p), "a refusal")
    }

    @Test fun theSameOnANarrowScreenAndWithTheFontScaled() {
        val p = FixMessagePanel(context)
        val h = p.statusHeightPx()
        for (w in listOf(480, 720, 1440)) {
            p.showWorking { }; assertEquals(h, height(p, w), "checking at $w")
            p.showSummary("12 fixes: message, receive, tomorrow, ... Tap to review.\nFix message is not tuned for this model; fewer fixes are proposed.") { }; assertEquals(h, height(p, w), "summary at $w")
            p.showMessage(longNote) { }; assertEquals(h, height(p, w), "message at $w")
        }
    }

    @Test fun theReviewIsTheOnlyFaceThatIsTallerAndOnlyTheUserOpensIt() {
        val p = FixMessagePanel(context)
        p.showReview(listOf(FixMessagePanel.Row(0, "teh", "the", true, "see", "cat"), FixMessagePanel.Row(1, "recieve", "receive", true, "will", "it")), { }, { }, { })
        assertTrue(height(p) > p.statusHeightPx())
        p.showWorking { }
        assertEquals(p.statusHeightPx(), height(p))                                                     // and back to the status height
    }
}
