// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.Keep
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Even with the test hook on (or in a debug build), no pressed key goes to the log while the field is private (password, no personalized learning, unknown editor). */
@RunWith(RobolectricTestRunner::class)
class DiagLogTypedPrivateTest {
    @AfterTest fun back() { DiagLog.debugBuildForTest = null; TestHook.set(false); Keep.resetForTest() }

    @Test fun noTypedContentInAPrivateFieldEvenWithTheHookOn() {
        TestHook.set(true); DiagLog.debugBuildForTest = false; Keep.setPrivate(true); ShadowLog.clear()
        var built = false
        DiagLog.typed("VbSymbolPos") { built = true; "long press: tap=q applied=w" }
        assertEquals(0, ShadowLog.getLogs().count { it.tag == "VbSymbolPos" }, "a private field logs no pressed key")
        assertEquals(false, built)
        DiagLog.debugBuildForTest = true
        DiagLog.typed("VbSymbolPos") { "long press: tap=e" }
        assertEquals(0, ShadowLog.getLogs().count { it.tag == "VbSymbolPos" }, "also in a debug build")
    }

    @Test fun anOrdinaryFieldStillLogsWithTheHookOn() {
        TestHook.set(true); DiagLog.debugBuildForTest = false; Keep.setPrivate(false); ShadowLog.clear()
        DiagLog.typed("VbSymbolPos") { "long press: tap=r" }
        assertEquals(1, ShadowLog.getLogs().count { it.tag == "VbSymbolPos" && it.msg.contains("tap=r") })
    }
}
