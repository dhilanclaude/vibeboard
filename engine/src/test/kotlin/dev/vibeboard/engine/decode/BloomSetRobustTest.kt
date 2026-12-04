// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The word set on unusual input: letters whose String lower case differs from the char-wise one, and damaged files. */
class BloomSetRobustTest {
    @Test fun finalSigmaAndDottedIAreFoundInAnyCase() {
        val words = listOf("ΟΔΥΣΣΕΥΣ", "İstanbul", "upvote")
        val set = BloomSet.build(words)
        for (w in words + words.map { it.lowercase() } + words.map { it.uppercase() }) assertTrue(set.contains(w), "no false negative for $w")
    }

    private fun file(k: Int, nbits: Int, bytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { d -> d.writeInt(BloomSet.MAGIC); d.writeByte(1); d.writeByte(k); d.writeShort(0); d.writeInt(nbits); d.writeInt(0); d.write(ByteArray(bytes)) }
        return out.toByteArray()
    }

    @Test fun aDamagedHeaderIsRefusedAtReadNotAtLookup() {
        assertFailsWith<IllegalArgumentException> { BloomSet.read(file(7, 0, 0)) }          // would divide by zero in contains()
        assertFailsWith<IllegalArgumentException> { BloomSet.read(file(7, -8, 0)) }
        assertFailsWith<IllegalArgumentException> { BloomSet.read(file(0, 64, 8)) }         // k = 0 would accept every string
        assertFailsWith<IllegalArgumentException> { BloomSet.read(file(7, 70, 8)) }         // not a whole number of bytes
        assertTrue(BloomSet.read(file(7, 64, 8)).contains("x") == false)
    }

    @Test fun aVeryLongWordIsAnswered() {
        val set = BloomSet.build(listOf("abc"))
        assertTrue(!set.contains("x".repeat(100_000)))
    }
}
