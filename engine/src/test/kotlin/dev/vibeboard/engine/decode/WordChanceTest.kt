// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WordChanceTest {
    private val lex = Lexicon.of("car" to 100L, "card" to 60L, "care" to 40L, "cat" to 50L, "don't" to 30L, "dog" to 70L)

    @Test fun sharesOfTheWordsThatBeginSo() {
        assertEquals(mapOf("car" to 0.5, "card" to 0.3, "care" to 0.2), WordChance.of(lex, "car").mapValues { Math.round(it.value * 1e9) / 1e9 })
        assertEquals(mapOf("card" to 1.0), WordChance.of(lex, "card"))
        assertEquals(1.0, WordChance.of(lex, "ca").values.sum(), 1e-9)
        assertEquals(setOf("car"), WordChance.of(lex, "car", 0.4).keys)
    }

    @Test fun noWordBeginsSo() {
        for (p in listOf("x", "carz", "ca5", "é")) assertTrue(WordChance.of(lex, p).isEmpty(), p)
        assertEquals(setOf("don't"), WordChance.of(lex, "don'").keys)
    }
}
