// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research.rec

import android.text.InputType
import android.view.inputmethod.EditorInfo
import dev.vibeboard.research.ResearchHook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The recorder records only in the typing test's own recording field of this app while a recorded session is armed: a normal field, a password field and another app's field record nothing. */
@RunWith(RobolectricTestRunner::class)
class ScopeTest {
    private val own = "dev.vibeboard.keyboard"
    private val text = InputType.TYPE_CLASS_TEXT

    private fun field(pkg: String?, options: String?, type: Int = text, ime: Int = 0) = EditorInfo().also { it.packageName = pkg; it.privateImeOptions = options; it.inputType = type; it.imeOptions = ime }
    private fun recorder() = ResearchRecorder(RuntimeEnvironment.getApplication())
    private fun starts(r: ResearchRecorder, f: EditorInfo): Boolean { r.onStartInput(f, f.packageName); return r.recording }

    @Test fun nothingRecordsWhileNoSessionIsArmed() {
        val r = recorder()
        assertFalse(r.armed)
        assertFalse(starts(r, field(RuntimeEnvironment.getApplication().packageName, Scope.marker("anything"))))
        assertFalse(Scope.allows(own, own, Scope.marker("t"), text, 0, null)); assertFalse(Scope.allows(own, own, Scope.marker(""), text, 0, ""))
    }

    @Test fun onlyTheMarkedFieldOfThisAppRecords() {
        val r = recorder(); val me = RuntimeEnvironment.getApplication().packageName
        val t = r.arm(1)
        assertTrue(r.armed)
        assertTrue("the recording field", starts(r, field(me, Scope.marker(t))))
        r.onFinishInput(); assertFalse("it ended", r.recording)
        assertFalse("a normal field of this app", starts(r, field(me, null)))
        assertFalse("another marker", starts(r, field(me, "something=else")))
        assertFalse("the key of the marker without a token", starts(r, field(me, Scope.MARKER_KEY)))
        assertFalse("another app's field that carries the marker", starts(r, field("com.other.app", Scope.marker(t))))
        assertFalse("a field without a package", starts(r, field(null, Scope.marker(t))))
        assertFalse("the marker of another session", starts(r, field(me, Scope.marker(t + "0"))))
        assertFalse("no field at all", run { r.onStartInput(null, null); r.recording })
        assertTrue("the marker among other private options", starts(r, field(me, "a=b," + Scope.marker(t) + ",c=d")))
        assertFalse("a marker that only contains the right one", starts(r, field(me, "x" + Scope.marker(t))))
    }

    @Test fun passwordAndIncognitoFieldsNeverRecordEvenWithTheRightMarker() {
        val r = recorder(); val me = RuntimeEnvironment.getApplication().packageName
        val t = r.arm(1); val m = Scope.marker(t)
        for (v in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD))
            assertFalse("text password variation $v", starts(r, field(me, m, text or v)))
        assertFalse("number password", starts(r, field(me, m, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)))
        assertFalse("incognito", starts(r, field(me, m, text, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)))
        assertTrue("an ordinary text field with the marker", starts(r, field(me, m, text or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT)))
    }

    @Test fun aSessionsTokenDiesWithTheSession() {
        val r = recorder(); val me = RuntimeEnvironment.getApplication().packageName
        val t1 = r.arm(1)
        assertTrue(starts(r, field(me, Scope.marker(t1))))
        r.disarm(); assertFalse(r.recording); assertFalse(r.armed)
        assertFalse("a stale marker after the session", starts(r, field(me, Scope.marker(t1))))
        val t2 = r.arm(1)
        assertNotEquals(t1, t2); assertEquals(18, t2.length)
        assertFalse("the old session's marker", starts(r, field(me, Scope.marker(t1))))
        assertTrue(starts(r, field(me, Scope.marker(t2))))
    }

    @Test fun theKeyboardsHookReachesTheRecorderAndNothingElseDoes() {
        val r = recorder(); val me = RuntimeEnvironment.getApplication().packageName
        ResearchHook.recorder = r
        try {
            val t = r.arm(1)
            ResearchHook.onStartInput(field(me, Scope.marker(t)), me); assertTrue(ResearchHook.recording)
            ResearchHook.onFinishInput(); assertFalse(ResearchHook.recording)
            ResearchHook.onStartInput(field(me, null), me); assertFalse(ResearchHook.recording)
            ResearchHook.onStartInput(field("com.other.app", Scope.marker(t)), "com.other.app"); assertFalse(ResearchHook.recording)
        } finally { ResearchHook.recorder = null }
    }
}
