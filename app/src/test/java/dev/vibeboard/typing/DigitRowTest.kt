// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.collect.KeyGeometry
import dev.vibeboard.collect.Profile
import dev.vibeboard.collect.TestKb
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A digit is read as the letter below it only where the QWERTY top row sits under the digit row (audit finding 29). */
class DigitRowTest {
    private fun geometry(letterX: Map<Char, Float>): KeyGeometry {
        val c = HashMap<Int, FloatArray>()
        for ((i, d) in "1234567890".withIndex()) c[d.code] = floatArrayOf(54f + 108f * i, 50f, 108f, 140f)
        for ((ch, x) in letterX) c[ch.code] = floatArrayOf(x, 190f, 108f, 140f)
        return KeyGeometry(Profile.of(false, 1080, 560, TestKb.P, TestKb.ROW_H, "x", signature = "s"), c)
    }
    private val qwerty = "qwertyuiop".withIndex().associate { (i, ch) -> ch to 54f + 108f * i }

    @Test fun theQwertyTopRowUnderTheDigitsFits() = assertTrue(DigitSlips.rowIsQwerty(geometry(qwerty)))

    @Test fun aLayoutWhereAnotherLetterSitsUnderADigitDoesNotFit() {
        // QWERTZ: y is on the bottom row, near the left edge, so the letter that TOP_ROW expects under the 6 is far from it
        assertFalse(DigitSlips.rowIsQwerty(geometry(qwerty + ('y' to 90f))))
    }

    @Test fun noNumberRowOrNoGeometryLeavesTheRuleAsItWas() {
        assertTrue(DigitSlips.rowIsQwerty(null))
        val noDigits = KeyGeometry(Profile.of(false, 1080, 560, TestKb.P, TestKb.ROW_H, "x", signature = "s"), qwerty.mapKeys { it.key.code }.mapValues { floatArrayOf(it.value, 190f, 108f, 140f) })
        assertTrue(DigitSlips.rowIsQwerty(noDigits))
    }
}
