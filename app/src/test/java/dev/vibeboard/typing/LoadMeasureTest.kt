// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.view.KeyEvent
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import dev.vibeboard.collect.ShareAllowlist
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The timed input connection (LoadPerf step 1): forwards every call with the same result, and counts what the keyboard asks of the editor. */
@RunWith(RobolectricTestRunner::class)
class LoadMeasureTest {
    private val records = ArrayList<Triple<String, Float, Int>>()

    @BeforeTest fun setUp() {
        IcStats.resetForTest()
        records.clear()
        IcStats.collectingTest = true
        IcStats.sink = { s, ms, n -> records.add(Triple(s, ms, n)) }
    }
    @AfterTest fun tearDown() { IcStats.resetForTest() }

    private fun named(stage: String) = records.filter { it.first == stage }

    @Test fun everyCallIsForwardedWithTheSameResult() {
        val target = mock(InputConnection::class.java)
        val req = ExtractedTextRequest()
        val et = ExtractedText().also { it.text = "hello" }
        val key = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)
        Mockito.`when`(target.getTextBeforeCursor(5, 1)).thenReturn("abcde")
        Mockito.`when`(target.getTextAfterCursor(3, 0)).thenReturn("xyz")
        Mockito.`when`(target.getExtractedText(req, 0)).thenReturn(et)
        Mockito.`when`(target.getSelectedText(2)).thenReturn("sel")
        Mockito.`when`(target.getCursorCapsMode(7)).thenReturn(4)
        Mockito.`when`(target.commitText("hi", 1)).thenReturn(true)
        Mockito.`when`(target.setComposingText("ab", 1)).thenReturn(true)
        Mockito.`when`(target.setComposingRegion(1, 3)).thenReturn(true)
        Mockito.`when`(target.finishComposingText()).thenReturn(true)
        Mockito.`when`(target.deleteSurroundingText(2, 0)).thenReturn(true)
        Mockito.`when`(target.sendKeyEvent(key)).thenReturn(true)
        Mockito.`when`(target.setSelection(4, 4)).thenReturn(true)
        Mockito.`when`(target.beginBatchEdit()).thenReturn(true)
        Mockito.`when`(target.endBatchEdit()).thenReturn(false)
        val w = TimedInputConnection.wrap(target)!!
        assertEquals("abcde", w.getTextBeforeCursor(5, 1).toString())
        assertEquals("xyz", w.getTextAfterCursor(3, 0).toString())
        assertSame(et, w.getExtractedText(req, 0))
        assertEquals("sel", w.getSelectedText(2).toString())
        assertEquals(4, w.getCursorCapsMode(7))
        assertTrue(w.commitText("hi", 1)); assertTrue(w.setComposingText("ab", 1)); assertTrue(w.setComposingRegion(1, 3)); assertTrue(w.finishComposingText())
        assertTrue(w.deleteSurroundingText(2, 0)); assertTrue(w.sendKeyEvent(key)); assertTrue(w.setSelection(4, 4)); assertTrue(w.beginBatchEdit())
        assertEquals(false, w.endBatchEdit())
        verify(target).getTextBeforeCursor(5, 1); verify(target).getTextAfterCursor(3, 0); verify(target).getExtractedText(req, 0); verify(target).getSelectedText(2)
        verify(target).getCursorCapsMode(7); verify(target).commitText("hi", 1); verify(target).setComposingText("ab", 1); verify(target).setComposingRegion(1, 3)
        verify(target).finishComposingText(); verify(target).deleteSurroundingText(2, 0); verify(target).sendKeyEvent(key); verify(target).setSelection(4, 4)
        verify(target).beginBatchEdit(); verify(target).endBatchEdit()
        // one record per call, under the stage of its kind
        assertEquals(14, records.size)
        for (s in listOf("ic_get_before", "ic_get_after", "ic_get_extracted", "ic_get_selected", "ic_commit", "ic_delete", "ic_key", "ic_select")) assertEquals(1, named(s).size, s)
        assertEquals(3, named("ic_composing").size)
        assertEquals(2, named("ic_batch").size)
        assertEquals(1, named("ic_other").size) // the editor's own caps mode
    }

    @Test fun theSameConnectionGetsTheSameWrapperAndNullStaysNull() {
        val a = mock(InputConnection::class.java); val b = mock(InputConnection::class.java)
        val wa = TimedInputConnection.wrap(a)
        assertSame(wa, TimedInputConnection.wrap(a))
        assertSame(wa, TimedInputConnection.wrap(wa))
        assertTrue(TimedInputConnection.wrap(b) !== wa)
        assertNull(TimedInputConnection.wrap(null))
        // the debug trace's lookup returns the timed connection, also while the trace is off
        EditorTrace.active = false
        assertSame(TimedInputConnection.wrap(b), EditorTrace.wrap(b))
        assertNull(EditorTrace.wrap(null))
    }

    @Test fun anExceptionOfTheEditorPassesThroughAndIsStillTimed() {
        val target = mock(InputConnection::class.java)
        Mockito.`when`(target.getTextBeforeCursor(1, 0)).thenThrow(IllegalStateException("gone"))
        val w = TimedInputConnection.wrap(target)!!
        assertFailsWith<IllegalStateException> { w.getTextBeforeCursor(1, 0) }
        assertEquals(1, named("ic_get_before").size)
    }

    @Test fun aSeparatorEventCountsRoundTripsAndReadsAndCachedReads() {
        val target = mock(InputConnection::class.java)
        Mockito.`when`(target.getTextBeforeCursor(3, 0)).thenReturn("abc")
        val w = TimedInputConnection.wrap(target)!!
        w.getTextBeforeCursor(3, 0) // before the event: not counted in it
        IcStats.begin()
        w.getTextBeforeCursor(3, 0); w.getTextAfterCursor(1, 0); w.commitText("x", 1); w.finishComposingText()
        IcStats.cachedBefore(); IcStats.cachedBefore(); IcStats.cachedCaps()
        assertEquals(4, IcStats.tripsForTest()); assertEquals(2, IcStats.readsForTest())
        IcStats.end(true)
        w.commitText("late", 1) // after the event: not counted in it
        assertEquals(4, named("space_ic").single().third)
        assertEquals(2, named("space_ic_reads").single().third)
        assertEquals(3, named("space_ic_cached").single().third)
        assertEquals(0f, named("space_ic_cached").single().second)
        assertTrue(named("punct_ic").isEmpty())
        // a mark, with no round trip at all, still gives a record (n = 0)
        IcStats.begin(); IcStats.end(false)
        assertEquals(0, named("punct_ic").single().third)
        assertEquals(0, named("punct_ic_reads").single().third)
        // the cached reads are also records of their own, with no time
        assertEquals(2, named("ic_cached_before").size); assertEquals(1, named("ic_cached_caps").size)
        assertTrue(named("ic_cached_before").all { it.second == 0f && it.third == 1 })
    }

    @Test fun nothingIsRecordedOutsideCollectedFields() {
        IcStats.collectingTest = false
        val target = mock(InputConnection::class.java)
        val w = TimedInputConnection.wrap(target)!!
        IcStats.begin(); w.getTextBeforeCursor(1, 0); IcStats.cachedBefore(); IcStats.end(true)
        assertTrue(records.isEmpty())
    }

    @Test fun everyStageIsOnTheShareAllowlistAndTheCpuStagesToo() {
        for (s in IcStats.ALL_STAGES) assertTrue(ShareAllowlist.stageAllowed(s), s)
        assertEquals(11 + 2 + 6, IcStats.ALL_STAGES.size)
        for (s in listOf("touch_main_up", "touch_main_up_cpu", "touch_main_down", "touch_main_down_cpu")) assertTrue(ShareAllowlist.stageAllowed(s), s)
        assertTrue(!ShareAllowlist.stageAllowed("ic_something_else"))
    }

    @Test fun theNewCounterNamesAreAllowed() {
        for (n in listOf("adpf.session_created", "adpf.unavailable", "adpf.reports", "adpf.errors", "priority.raised.main.n4", "priority.raised.handler.n2", "priority.refused.model.n8",
            "priority.lowered.compare.5", "priority.lowered.log_bg.10", "priority.raised.model.n4")) assertTrue(ShareAllowlist.counterAllowed(n), n)
        for (n in listOf("adpf.reports.x", "priority.raised.main", "priority.raised.other.n4", "priority.raised.main.n4.x", "adpf")) assertTrue(!ShareAllowlist.counterAllowed(n), n)
    }
}
