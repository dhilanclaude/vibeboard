// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.security

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * minSdk is 21 and the desugared library covers java.util.function and java.time, not InputStream methods that came with Android 13 (API 33): a call to one of them compiles and passes
 * every JVM test and then throws NoSuchMethodError on the phone (a restore of the backup's copies did). A JVM unit test cannot see that, so the source is scanned.
 */
class ApiLevelCallsTest {
    @Test fun noInputStreamMethodOfApi33IsCalledFromAppCode() {
        val bad = mutableListOf<String>()
        val re = Regex("\\.(readNBytes|readAllBytes|transferTo)\\(")
        File("src/main/java").walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.forEach { f ->
            f.readLines().forEachIndexed { i, l -> if (re.containsMatchIn(l) && !l.trimStart().startsWith("//")) bad += "${f.name}:${i + 1}" }
        }
        assertEquals(emptyList(), bad, "InputStream.readNBytes, readAllBytes and transferTo need API 33; use a read loop or kotlin's readBytes()")
    }
}
