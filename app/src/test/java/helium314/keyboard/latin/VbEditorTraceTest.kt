// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import dev.vibeboard.typing.EditorTrace
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The editor trace records numbers only, only when switched on, never in password fields. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
class VbEditorTraceTest : VbInputHarness() {
    @AfterTest fun off() { EditorTrace.start(false, false, null, 0, 0, false) }

    @Test fun `off by default, nothing is recorded and the connection is not wrapped`() {
        EditorTrace.start(false, false, null, 0, 0, false)
        type("hello, ")
        assertEquals(0, EditorTrace.size())
        assertEquals("", EditorTrace.export())
    }

    @Test fun `on, every call is a line of numbers and no text is in it`() {
        EditorTrace.start(true, false, "com.example.app", 0x20001, 0x6, false)
        type("qzxqzx, ")
        backspace()
        backspace()
        val lines = EditorTrace.export().lines().filter { it.isNotEmpty() }
        assertTrue(lines.size > 10, lines.size.toString())
        assertTrue(lines.first().contains("onStartInput") && lines.first().contains("pkg=com.example.app") && lines.first().contains("inputType=0x20001"))
        assertTrue(lines.any { it.contains("call=setComposingText") && Regex("args=\\[len=\\d+,1]").containsMatchIn(it) })
        assertTrue(lines.any { it.contains("call=deleteSurroundingText") || it.contains("call=sendKeyEvent") })
        assertTrue(lines.any { it.contains("call=getTextBeforeCursor") && Regex("res=\\[len=\\d+ fp=[0-9a-f]+]").containsMatchIn(it) })
        assertTrue(lines.all { Regex("^t=\\d+ (call|cb)=\\w+ args=\\[[^\\]]*] res=\\[[^\\]]*] \\| cursor=-?\\d+ composing=-?\\d+ cache=-?\\d+/[0-9a-f]+ tag=\\S*$").matches(it) }, lines.firstOrNull { !Regex("^t=\\d+ (call|cb)=\\w+ ").containsMatchIn(it) })
        assertFalse(EditorTrace.export().contains("qzx"), "typed text must not be in the trace")
        assertTrue(lines.any { it.contains("tag=key") })
    }

    @Test fun `selection updates are recorded with all six numbers`() {
        EditorTrace.start(true, false, null, 0, 0, false)
        type("ab")
        latinIME.onUpdateSelection(2, 2, 0, 0, -1, -1)
        assertTrue(EditorTrace.export().lines().any { it.contains("cb=onUpdateSelection") && it.contains("old=2,2 new=0,0 composing=-1,-1") })
    }

    @Test fun `a password field records nothing, and switching off clears the ring`() {
        EditorTrace.start(true, true, "p", 0x81, 0, false)
        type("secret")
        assertEquals(0, EditorTrace.size())
        EditorTrace.start(true, false, "p", 0x1, 0, false)
        type("ab")
        assertTrue(EditorTrace.size() > 0)
        EditorTrace.start(false, false, "p", 0x1, 0, false)
        assertEquals(0, EditorTrace.size())
    }

    @Test fun `the ring keeps the last 600 entries`() {
        EditorTrace.start(true, false, null, 0, 0, false)
        repeat(400) { key('a'.code) }
        assertEquals(EditorTrace.CAPACITY, EditorTrace.size())
        assertEquals(EditorTrace.CAPACITY, EditorTrace.export().lines().count { it.isNotEmpty() })
    }
}
