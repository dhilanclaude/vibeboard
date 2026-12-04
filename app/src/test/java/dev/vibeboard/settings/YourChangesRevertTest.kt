// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import android.content.SharedPreferences
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The revert is one apply(): the in-memory values change at once and the main thread does not wait for the disk (no commit). */
@RunWith(RobolectricTestRunner::class)
class YourChangesRevertTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    /** a preferences object that passes everything on and records the editor calls */
    private fun recording(real: SharedPreferences, calls: MutableList<String>): SharedPreferences {
        val editor = real.edit()
        var self: Any? = null
        val ed = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { _, m, a ->
            calls.add(m.name)
            val r = m.invoke(editor, *(a ?: emptyArray()))
            if (r === editor) self else r
        } as SharedPreferences.Editor
        self = ed
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, m, a ->
            if (m.name == "edit") ed else m.invoke(real, *(a ?: emptyArray()))
        } as SharedPreferences
    }

    @Test fun revertUsesApplyNotCommitAndKeepsTheReturnValue() {
        val real = context.getSharedPreferences("vb_yc_revert_test", Context.MODE_PRIVATE)
        real.edit().clear().commit()
        real.edit().putInt("a", 1).putBoolean("b", true).putInt("c", 3).commit()
        val calls = ArrayList<String>()
        val rows = listOf(
            YourChanges.Row("a", "A", "r", 1, 0, setOf("a")),
            YourChanges.Row("b", "B", "r", true, false, setOf("b", "b2")),
        )
        val n = YourChanges.revert(context, recording(real, calls), rows)
        assertEquals(2, n)
        assertTrue("apply" in calls, "the edit is applied")
        assertFalse("commit" in calls, "no disk write is waited for")
        assertFalse(real.contains("a")); assertFalse(real.contains("b")); assertTrue(real.contains("c"), "in-memory values changed at once, others stay")
        assertEquals(0, YourChanges.revert(context, recording(real, calls), emptyList()))
    }
}
