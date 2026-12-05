// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research.rec

import android.os.SystemClock
import android.view.MotionEvent
import android.view.inputmethod.EditorInfo
import dev.vibeboard.collect.CollectCodec
import dev.vibeboard.research.ResearchHook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.StringReader
import java.io.StringWriter

/** What the recorder keeps and that it keeps it only inside its scope; the written file reads back as the same session. */
@RunWith(RobolectricTestRunner::class)
class RecordedSessionTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private fun field(token: String?) = EditorInfo().also { it.packageName = ctx.packageName; it.privateImeOptions = token?.let { t -> Scope.marker(t) }; it.inputType = android.text.InputType.TYPE_CLASS_TEXT }
    private fun touch(t: Long, action: Int, x: Float, y: Float) = MotionEvent.obtain(t, t, action, x, y, 0.4f, 0.5f, 0, 1f, 1f, 0, 0)

    @Test fun nothingIsKeptOutsideTheRecordingField() {
        val r = ResearchRecorder(ctx)
        val tok = r.arm(1)
        val s = r.session!!
        // armed, but no recording field has the focus: the keyboard's calls are ignored
        r.onMotion(touch(10, MotionEvent.ACTION_DOWN, 5f, 6f)); r.onBackspace(false, false); r.onRevert("a", "b")
        r.onStartInput(field(null), ctx.packageName)         // a normal field
        r.onMotion(touch(11, MotionEvent.ACTION_DOWN, 5f, 6f))
        r.onStartInput(field(tok + "x"), ctx.packageName)    // a field with another marker
        r.onMotion(touch(12, MotionEvent.ACTION_DOWN, 5f, 6f))
        assertEquals(0, s.touch.size); assertEquals(0, s.backspaces.size); assertEquals(0, s.reverts.size); assertEquals(0, s.picks.size)
        r.onStartInput(field(tok), ctx.packageName)          // the recording field
        r.onMotion(touch(13, MotionEvent.ACTION_DOWN, 5f, 6f)); r.onBackspace(true, false); r.onRevert("teh", "the")
        assertEquals(1, s.touch.size); assertEquals(1, s.backspaces.size); assertEquals(1, s.reverts.size)
        r.onFinishInput()
        r.onMotion(touch(14, MotionEvent.ACTION_UP, 5f, 6f))
        assertEquals("recording stopped with the field", 1, s.touch.size)
        val done = r.disarm()
        assertTrue(done === s); assertNull(r.session)
        r.onStartInput(field(tok), ctx.packageName); r.onMotion(touch(15, MotionEvent.ACTION_DOWN, 1f, 1f))
        assertFalse("a finished session's marker records nothing", r.recording); assertEquals(1, s.touch.size)
    }

    @Test fun everyPointerAndEveryBatchedSampleOfAMotionEventIsKept() {
        val r = ResearchRecorder(ctx); val tok = r.arm(1); r.onStartInput(field(tok), ctx.packageName)
        val s = r.session!!
        val e = MotionEvent.obtain(100, 100, MotionEvent.ACTION_MOVE, 10f, 11f, 0)
        e.addBatch(110, 12f, 13f, 0.3f, 0.4f, 0)          // one batched sample before the current one
        r.onMotion(e)
        assertEquals(2, s.touch.size)
        assertEquals(1.0, s.touch[0][10], 0.0); assertEquals(0.0, s.touch[1][10], 0.0)     // historical, then current
        assertEquals(10.0, s.touch[0][3], 0.01); assertEquals(12.0, s.touch[1][3], 0.01)
        assertEquals(RecordedSession.TOUCH_FIELDS.size, s.touch[0].size)
        // two fingers: the pointer of an ACTION_POINTER_DOWN carries the action, the other is a move
        val props = arrayOf(MotionEvent.PointerProperties().also { it.id = 0; it.toolType = MotionEvent.TOOL_TYPE_FINGER }, MotionEvent.PointerProperties().also { it.id = 1; it.toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().also { it.x = 1f; it.y = 2f; it.touchMajor = 7f }, MotionEvent.PointerCoords().also { it.x = 3f; it.y = 4f; it.touchMajor = 8f })
        val p = MotionEvent.obtain(200, 200, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        r.onMotion(p)
        val last = s.touch.takeLast(2)
        assertEquals(MotionEvent.ACTION_MOVE.toDouble(), last[0][1], 0.0); assertEquals(MotionEvent.ACTION_POINTER_DOWN.toDouble(), last[1][1], 0.0)
        assertEquals(1.0, last[1][2], 0.0); assertEquals(8.0, last[1][6], 0.01)
    }

    @Test fun aSessionWritesAndReadsBackWithEverythingInIt() {
        val r = ResearchRecorder(ctx); val tok = r.arm(7, 1)
        val s = r.session!!
        r.phraseStart(0, 12, "the bus leaves at noon")
        r.textEvent(0, "", "t", 1, 1); r.textEvent(0, "t", "te", 2, 2); r.textEvent(1, "te", "te", 0, 0)
        r.onStartInput(field(tok), ctx.packageName)
        r.onMotion(touch(SystemClock.uptimeMillis(), MotionEvent.ACTION_DOWN, 50f, 60f))
        r.onKeyDecision(null, 50, 60, 116, 116, 116)
        r.onBackspace(false, true); r.onRevert("teh \"q\"", "the")
        s.sync { s.suggestions.add(5L to listOf("the", "tea")); s.picks.add(Triple(6L, "the", 1)); s.keyboards.add(RecordedSession.Keyboard(3L, "ALPHABET", 1080, 600, 4, 5, listOf(doubleArrayOf(113.0, 0.0, 10.0, 100.0, 140.0)), listOf("q"), 0.3))
            s.keyDecisions.add(RecordedSession.KeyDecision(7L, 1, 2, 3, 4, 5, "PROTECTED", listOf(doubleArrayOf(113.0, -1.5, -0.5, -1.0, 0.0))))
            s.wordDecisions.add(RecordedSession.WordDecision(8L, "teh", "teh", "the", listOf(RecordedSession.Ranked("the", -2.0, -1.0, -1.0, false, 1)), 2, "the", true, true, false, 12.5, 30.0, listOf("the", "teh"), listOf(-1.0, -9.0))) }
        r.phraseEnd("the bus leaves at noon", false)
        val out = StringWriter(); r.disarm()!!.writeJson(out)
        val m = CollectCodec.Pull(StringReader(out.toString())).any() as Map<*, *>
        assertEquals("vibeboard-research-session", m["kind"]); assertEquals(1L, m["schema"]); assertEquals(7L, m["number"])
        val phrase = (m["phrases"] as List<*>)[0] as Map<*, *>
        assertEquals("the bus leaves at noon", phrase["target"]); assertEquals(3, (phrase["text_events"] as List<*>).size); assertEquals(0L, phrase["skipped"])
        assertEquals(1, (m["touch"] as List<*>).size); assertEquals(RecordedSession.TOUCH_FIELDS.size, ((m["touch"] as List<*>)[0] as List<*>).size)
        assertEquals(2, (m["key_decisions"] as List<*>).size); assertEquals(1, (m["word_decisions"] as List<*>).size)
        val wd = (m["word_decisions"] as List<*>)[0] as Map<*, *>
        assertEquals("the", wd["output"]); assertEquals(2, (wd["model"] as Map<*, *>)["scores"].let { (it as List<*>).size })
        assertEquals(1, (m["suggestions"] as List<*>).size)
        assertEquals("teh \"q\"", ((m["reverts"] as List<*>)[0] as List<*>)[1])      // quotes survive the writer
        val kb = (m["keyboards"] as List<*>)[0] as Map<*, *>
        assertEquals(1, (kb["keys"] as List<*>).size); assertEquals(4L, kb["pad_left"]); assertEquals(1, (m["backspaces"] as List<*>).size)
        assertEquals(1, (m["picks"] as List<*>).size)
        assertTrue(m["settings"] is Map<*, *>); assertEquals(1L, m["phrase_set"])
    }

    @Test fun theHookCarriesTheKeyboardsCallsToTheArmedRecorder() {
        val r = ResearchRecorder(ctx); ResearchHook.recorder = r
        try {
            val tok = r.arm(1); val s = r.session!!
            ResearchHook.onStartInput(field(tok), ctx.packageName)
            ResearchHook.onBackspace(false, false)
            assertEquals(1, s.backspaces.size)
            ResearchHook.onStartInput(field(null), ctx.packageName)
            ResearchHook.onBackspace(false, false)
            assertEquals(1, s.backspaces.size)
        } finally { ResearchHook.recorder = null }
    }
}
