// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WordChanceTest {
    private val chance = WordChance(Lexicon.of("car" to 100L, "card" to 60L, "care" to 40L, "cat" to 50L, "don't" to 30L, "dog" to 70L))

    @Test fun sharesOfTheWordsThatBeginSo() {
        assertEquals(mapOf("car" to 0.5, "card" to 0.3, "care" to 0.2), chance.of("car").mapValues { Math.round(it.value * 1e5) / 1e5 })
        assertEquals(mapOf("card" to 1.0), chance.of("card"))
        assertEquals(1.0, chance.of("ca").values.sum(), 1e-5)
        assertEquals(setOf("car"), chance.of("car", 0.4).keys)
    }

    @Test fun noWordBeginsSo() {
        for (p in listOf("x", "carz", "ca5", "é")) assertTrue(chance.of(p).isEmpty(), p)
        assertEquals(setOf("don't"), chance.of("don'").keys)
    }

    @Test fun theSameAsCountingAllWords() {
        val rnd = java.util.Random(5)
        val words = (0 until 3000).map { (0 until 2 + rnd.nextInt(6)).map { 'a' + rnd.nextInt(5) }.joinToString("") }.distinct()
        val counts = words.associateWith { 1L + rnd.nextInt(100000) }
        val c = WordChance(Lexicon.of(*counts.map { it.key to it.value }.toTypedArray()))
        for (p in listOf("a", "ab", "abc", "ea", "dcb", words[7])) {
            val below = counts.filterKeys { it.startsWith(p) }
            val total = below.values.sum().toDouble()
            val expected = below.mapValues { it.value / total }.filterValues { it >= 0.021 }
            val got = c.of(p)
            for ((w, x) in expected) assertEquals(x, got[w] ?: 0.0, 1e-3, "$p $w")
            assertTrue(got.values.all { it >= 0.0199 } && got.keys.all { it.startsWith(p) })
        }
    }
}
