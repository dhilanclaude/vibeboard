// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A release-configured keyboard with the test hook off writes no typed content to the log; the hook (or a debug build) brings the line back for device tests. */
@RunWith(RobolectricTestRunner::class)
class DiagLogTypedTest {
    @AfterTest fun back() { DiagLog.debugBuildForTest = null; TestHook.set(false) }

    @Test fun aReleaseBuildWithTheHookOffEmitsNoTypedContent() {
        DiagLog.debugBuildForTest = false; TestHook.set(false); ShadowLog.clear()
        var built = false
        DiagLog.typed("VbSymbolPos") { built = true; "long press: tap=q applied=w" }
        assertEquals(0, ShadowLog.getLogs().count { it.tag == "VbSymbolPos" }, "nothing written")
        assertEquals(false, built, "the line is not even built")
    }

    @Test fun theHookOrADebugBuildWritesIt() {
        DiagLog.debugBuildForTest = true; ShadowLog.clear()
        DiagLog.typed("VbSymbolPos") { "long press: tap=q" }
        assertEquals(1, ShadowLog.getLogs().count { it.tag == "VbSymbolPos" && it.msg.contains("tap=q") })
        DiagLog.debugBuildForTest = false; TestHook.set(true); ShadowLog.clear()
        DiagLog.typed("VbSymbolPos") { "long press: tap=w" }
        assertTrue(ShadowLog.getLogs().any { it.msg.contains("tap=w") })
    }

    @Test fun noOtherDiagLogLineCarriesTheTypedCharacters() {
        val bad = mutableListOf<String>()
        java.io.File("src/main/java").walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") && it.name != "DiagLog.kt" }.forEach { f ->
            f.readLines().forEachIndexed { i, l -> if (Regex("DiagLog\\.[di]\\(").containsMatchIn(l) && Regex("toChar\\(\\)|\\.word\\b|typedText|committed").containsMatchIn(l)) bad += "${f.name}:${i + 1}" }
        }
        assertEquals(emptyList(), bad, "use DiagLog.typed for a line with typed content")
    }
}
