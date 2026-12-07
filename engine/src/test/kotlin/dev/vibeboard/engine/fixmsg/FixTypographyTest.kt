// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.fixmsg

import dev.vibeboard.engine.decode.Lexicon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Two bugs of the bug hunt: the apostrophe of a proposed word follows the text's typography, and a selection in the middle of a sentence does not start one. */
class FixTypographyTest {
    private val lex = Lexicon.of("don't" to 400L, "it's" to 300L, "fine" to 200L, "but" to 300L, "go" to 300L, "so" to 500L, "paris" to 50L, "is" to 600L, "nice" to 80L, "i" to 900L)
    private val sure = WindowScorer { _, s -> DoubleArray(s.size) { i -> if (i == 0) 0.0 else 30.0 } }       // every candidate gains 30 nats

    private fun dont(text: String) = MessageFixer.propose(text, lex, sure).proposals.single { it.typed == "dont" }.proposed

    @Test fun theApostropheFollowsTheTypographyOfTheText() {
        assertEquals("don’t", dont("it’s fine but dont go"))              // the text uses the curly one: so does the fix
        assertEquals("don't", dont("it's fine but dont go"))                        // the straight one
        assertEquals("don't", dont("so dont go"))                                    // none in the text: what the keyboard types
        assertEquals("don’t", dont("it’s fine it’s fine but dont go it's"))   // the more frequent wins
    }

    @Test fun anExplicitApostropheWins() {
        assertEquals("don’t", MessageFixer.propose("so dont go", lex, sure, apostrophe = '’').proposals.single { it.typed == "dont" }.proposed)
        assertEquals("don't", MessageFixer.propose("it’s fine but dont go", lex, sure, apostrophe = '\'').proposals.single { it.typed == "dont" }.proposed)
    }

    @Test fun theStyleIsDetectedBetweenLettersOnly() {
        assertEquals('’', FixWords.apostropheOf("it’s"))
        assertEquals('\'', FixWords.apostropheOf("'quoted' words"))                                    // quote marks are not apostrophes: the default
        assertEquals('’', FixWords.apostropheOf("nothing", default = '’'))
    }

    @Test fun aSelectionInTheMiddleOfASentenceDoesNotStartOne() {
        assertTrue(FixWords.startsSentenceAfter(""))
        assertTrue(FixWords.startsSentenceAfter("  "))
        assertTrue(FixWords.startsSentenceAfter("It is fine. "))
        assertTrue(FixWords.startsSentenceAfter("Is it? "))
        assertFalse(FixWords.startsSentenceAfter("Ask Dr. "))                              // an abbreviation does not end a sentence
        assertTrue(FixWords.startsSentenceAfter("one\n"))
        assertFalse(FixWords.startsSentenceAfter("we went to "))
        assertFalse(FixWords.startsSentenceAfter("we went to"))
    }

    @Test fun aCapitalizedFirstWordOfAMidSentenceSelectionIsAName() {
        val scorer = WindowScorer { _, s -> DoubleArray(s.size) { i -> if (i == 0) 0.0 else 30.0 } }
        val text = "Pais is nice"                                                                    // "Pais" would be fixed to "Paris" if it were editable
        assertTrue(MessageFixer.propose(text, lex, scorer).proposals.any { it.typed == "Pais" && it.proposed == "Paris" })            // at a sentence start it is a word
        assertTrue(MessageFixer.propose(text, lex, scorer, startsSentence = false).proposals.none { it.typed == "Pais" })              // in the middle of one it is a name
        // and the text before the selection decides, as the field does
        val field = "we flew to Pais is nice"
        val a = field.indexOf("Pais")
        assertFalse(FixWords.startsSentenceAfter(field.substring(0, a)))
    }
}
