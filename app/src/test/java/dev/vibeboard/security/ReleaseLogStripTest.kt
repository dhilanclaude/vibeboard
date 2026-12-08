// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.security

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Release builds drop the verbose, debug and info log calls (warnings and errors stay), and the diagnostic lines the device tests read are not among the dropped calls. */
class ReleaseLogStripTest {
    private val rules get() = File("proguard-rules.pro").readText()

    private fun block(cls: String): String {
        val start = rules.indexOf("-assumenosideeffects class $cls")
        assertTrue(start >= 0, "a rule for $cls")
        return rules.substring(start, rules.indexOf('}', start))
    }

    @Test fun theFrameworkLogAndTheAppsOwnLogDropVerboseDebugAndInfo() {
        for (cls in listOf("android.util.Log", "helium314.keyboard.latin.utils.Log")) {
            val b = block(cls)
            for (lv in listOf("v", "d", "i")) assertTrue(Regex("static\\s+\\w+\\s+$lv\\(\\.\\.\\.\\);").containsMatchIn(b), "$cls.$lv")
            for (lv in listOf("w", "e", "wtf")) assertTrue(!Regex("static\\s+\\w+\\s+$lv\\(").containsMatchIn(b), "$cls.$lv stays")
        }
    }

    @Test fun diagnosticLinesTheDeviceTestsReadAreNotWrittenWithTheDroppedCalls() {
        val bad = mutableListOf<String>()
        File("src/main/java/dev/vibeboard").walkTopDown().filter { it.isFile && it.extension == "kt" && it.name != "DiagLog.kt" }.forEach { f ->
            f.readLines().forEachIndexed { i, l -> if (Regex("android\\.util\\.Log\\.[vdi]\\(").containsMatchIn(l) && !l.contains("\"irrelevant\"")) bad += "${f.name}:${i + 1}" }
        }
        File("src/main/java/helium314/keyboard/settings/SettingsJump.kt").readLines().forEachIndexed { i, l -> if (Regex("android\\.util\\.Log\\.[vdi]\\(").containsMatchIn(l)) bad += "SettingsJump.kt:${i + 1}" }
        assertEquals(emptyList(), bad, "use DiagLog for lines that device tests read from logcat")
    }
}
