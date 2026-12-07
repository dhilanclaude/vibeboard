// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Profile
import dev.vibeboard.engine.decode.Lexicon
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertNull

/** Bug hunt 6, letter C: the model runtime's shadows and caches. */
@RunWith(RobolectricTestRunner::class)
class VbHunt6CTest {
    private fun symbolsPage(): KeyGeometry {
        val p = Profile.of(false, 1080, 600, 100f, 120f, "symbols", signature = "symbols-sig-hunt6c")
        return KeyGeometry(p, mapOf('1'.code to floatArrayOf(50f, 60f), '2'.code to floatArrayOf(150f, 60f)))
    }

    @Test fun aLayoutWithoutTheLettersIsNotUsableAndAsksNothingWithoutThrowing() {
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true
        DecoderShadow.installLexiconForTest(Lexicon.of("the" to 100000L, "and" to 90000L))
        val g = symbolsPage()
        assertNull(DecoderShadow.liveState(g))
        assertNull(DecoderShadow.liveState(g))
        assertNull(DecoderShadow.shadowState(g))
    }
}
