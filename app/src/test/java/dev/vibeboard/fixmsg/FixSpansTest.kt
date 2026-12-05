// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import android.content.Context
import android.text.Spanned
import android.text.style.SuggestionSpan
import android.view.inputmethod.InputConnectionWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The visible mark of a fix: each corrected word is committed with a suggestion span that is flagged as an autocorrection and has the replaced word as its alternative. */
@RunWith(RobolectricTestRunner::class)
class FixSpansTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun theSpanIsAnAutocorrectionWithTheOriginalAsItsAlternative() {
        val s = FixSpans.mark(context, "receive", "recieve")
        assertEquals("receive", s.toString())
        val spans = (s as Spanned).getSpans(0, s.length, SuggestionSpan::class.java)
        assertEquals(1, spans.size)
        assertEquals(listOf("recieve"), spans[0].suggestions.toList())
        assertTrue(spans[0].flags and SuggestionSpan.FLAG_AUTO_CORRECTION != 0)
        assertEquals(0, s.getSpanStart(spans[0])); assertEquals(7, s.getSpanEnd(spans[0]))        // the whole word
    }

    private class Recorder : InputConnectionWrapper(null, false) {
        var committed: CharSequence? = null; var sel: Pair<Int, Int>? = null
        override fun setSelection(start: Int, end: Int): Boolean { sel = start to end; return true }
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean { committed = text; return true }
    }

    @Test fun theEditorCommitsAFixWithTheSpanAndATypedTextPlain() {
        val ic = Recorder()
        val ed = IcEditor(ic, context)
        assertTrue(ed.replace(4, 11, "receive", "recieve"))
        assertEquals(4 to 11, ic.sel)
        val c = ic.committed
        assertNotNull(c); assertEquals("receive", c.toString())
        assertEquals(listOf("recieve"), (c as Spanned).getSpans(0, c.length, SuggestionSpan::class.java).single().suggestions.toList())
        assertTrue(ed.replace(4, 11, "recieve"))                                                      // an undo puts the typed word back without a mark
        assertTrue(ic.committed !is Spanned || (ic.committed as Spanned).getSpans(0, 7, SuggestionSpan::class.java).isEmpty())
        assertEquals("recieve", ic.committed.toString())
    }
}
