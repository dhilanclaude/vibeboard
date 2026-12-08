// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The app says it runs on Android 5 (minSdk 21), but a lambda that implements a java.util.function type (IntSupplier, Supplier,
 * Consumer, BiFunction... all API 24) only works there when core library desugaring rewrites the type. Without it the keyboard
 * service died at creation on Android 5 to 6.0 with NoClassDefFoundError: LatinIME$$ExternalSyntheticLambda15 (found by running the
 * settings walk of bug hunt 12 on an API 22 emulator); every test and acceptance run is on a newer system, so nothing else saw it.
 */
class DesugaringTest {
    private fun buildFile(): String {
        val f = listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).firstOrNull { it.isFile }
            ?: fail("app/build.gradle.kts not found from ${File(".").absolutePath}")
        return f.readText()
    }

    @Test fun coreLibraryDesugaringIsOnWhileMinSdkIsBelow24() {
        val text = buildFile()
        val minSdk = Regex("""minSdk\s*=\s*(\d+)""").find(text)?.groupValues?.get(1)?.toInt() ?: fail("no minSdk in the build file")
        if (minSdk >= 24) return
        assertTrue(Regex("""isCoreLibraryDesugaringEnabled\s*=\s*true""").containsMatchIn(text),
            "minSdk is $minSdk but core library desugaring is not enabled: lambdas of java.util.function types crash the keyboard on Android 5 to 6.0")
        assertTrue(text.contains("coreLibraryDesugaring("), "the desugar library dependency is missing")
    }
}
