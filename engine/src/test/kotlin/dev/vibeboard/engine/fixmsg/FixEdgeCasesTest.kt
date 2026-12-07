// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.fixmsg

import dev.vibeboard.engine.decode.Lexicon
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Fix this message: words it must leave alone (names after abbreviations, mixed-case words, pieces of a word cut by a selection) and pairs the user blocked. */
class FixEdgeCasesTest {
    private val lex = Lexicon.of(
        "phone" to 100L, "smith" to 100L, "bean" to 50L, "been" to 500L, "receive" to 100L, "don't" to 400L, "go" to 300L, "but" to 300L, "it" to 800L, "fine" to 100L,
        "my" to 900L, "like" to 500L, "a" to 900L, "lot" to 90L, "met" to 200L, "today" to 120L, "so" to 700L, "the" to 1000L, "ten" to 300L, "pads" to 20L, "pdf" to 20L, "see" to 300L,
        "this" to 400L, "are" to 300L, "i" to 900L, "dr" to 10L, "mr" to 10L, "camel" to 10L, "case" to 100L, "ebay" to 5L, "pay" to 100L, "bay" to 100L, "him" to 300L, "came" to 200L,
    )
    private val flat = WindowScorer { _, s -> DoubleArray(s.size) { i -> if (i == 0) 0.0 else 50.0 } }   // the model loves every change
    private fun editable(text: String) = FixWords.tokenize(text).filter { it.editable }.map { it.core }

    @Test fun nameAfterAbbreviationIsLeftAlone() {
        assertTrue("Smyth" !in editable("I met Dr. Smyth today"), "editable: " + editable("I met Dr. Smyth today"))
        assertTrue("Bean" !in editable("so we met Mr. Bean today"))
        assertTrue("Smyth" !in editable("so we met prof. Smyth today, e.g. Smyth"))
        val r = MessageFixer.propose("I met Dr. Smyth today", lex, flat)
        assertTrue(r.proposals.none { it.typed == "Smyth" }, "proposals: " + r.proposals.map { it.typed + ">" + it.proposed })
    }

    @Test fun realSentenceEndsStillStartASentence() {
        assertTrue("Smyth" in editable("I met him. Smyth came"))
        assertTrue("Smyth" in editable("I met him! Smyth came"))
        assertTrue("Smyth" in editable("I met him.\nSmyth came"))
    }

    @Test fun mixedCaseWordsAreLeftAlone() {
        val bad = listOf("iPhone", "camelCase", "eBay").filter { w -> w in editable("I like my $w a lot") }
        assertEquals(emptyList(), bad, "editable mixed-case words")
        assertTrue("PDFs" !in editable("see this. PDFs are fine"))
        val r = MessageFixer.propose("I like my iPhone a lot", lex, flat)
        assertTrue(r.proposals.none { it.typed == "iPhone" }, "proposals: " + r.proposals.map { it.typed + ">" + it.proposed })
    }

    @Test fun plainWordsAreStillEditable() {
        assertTrue("Hello" in editable("Hello there"))
        assertTrue("there" in editable("Hello there"))
        assertTrue("I'm" in editable("I'm here"))
        assertTrue("Hello" !in editable("so Hello there"))   // a capitalized word inside a sentence is a name
    }

    @Test fun selectionThatCutsAWordIsNotFixed() {
        val text = "so I recieved the pakage"
        val reg = FixField.region(text, 0, text.indexOf("recieved") + 6)!!
        val sub = text.substring(reg[0], reg[1])
        val cut = FixField.cutEdges(text, reg[0], reg[1])
        assertEquals(listOf(false, true), cut.toList())
        val r = MessageFixer.propose(sub, lex, flat, cutStart = cut[0], cutEnd = cut[1])
        assertTrue(r.proposals.none { it.end == sub.length }, "a proposal for the word cut by the selection: " + r.proposals.map { it.typed + ">" + it.proposed })
    }

    @Test fun selectionThatCutsTheStartOfAWordIsNotFixed() {
        val text = "so I recieve the"
        val a = text.indexOf("recieve") + 2
        val cut = FixField.cutEdges(text, a, text.length)
        assertEquals(listOf(true, false), cut.toList())
        val sub = text.substring(a)
        val r = MessageFixer.propose(sub, lex, flat, cutStart = cut[0], cutEnd = cut[1])
        assertTrue(r.proposals.none { it.start == 0 }, "proposals: " + r.proposals.map { it.typed + ">" + it.proposed })
    }

    @Test fun selectionOnWordBoundariesCutsNothing() {
        val text = "so I recieve the pakage"
        assertEquals(listOf(false, false), FixField.cutEdges(text, 5, 12).toList())
        assertEquals(listOf(false, false), FixField.cutEdges(text, 0, text.length).toList())
        assertEquals(listOf(false, false), FixField.cutEdges("a (b) c", 3, 4).toList())
    }

    @Test fun blockedPairIsNeverProposed() {
        val text = "so teh fine"
        val plain = MessageFixer.propose(text, lex, flat).proposals.single { it.typed == "teh" }
        assertEquals("the", plain.proposed)
        val blocked = MessageFixer.propose(text, lex, flat, isBlocked = { t, o -> t == "teh" && o == "the" })
        assertTrue(blocked.proposals.none { it.proposed == "the" }, "proposals: " + blocked.proposals.map { it.typed + ">" + it.proposed })
        // the blocked candidate is dropped before scoring, so the next best one can still win
        assertEquals("ten", blocked.proposals.single { it.typed == "teh" }.proposed)
    }

    @Test fun blockingOnePairLeavesOtherWordsAlone() {
        val r = MessageFixer.propose("so teh recieve fine", lex, flat, isBlocked = { t, o -> t == "teh" && o == "the" })
        assertTrue(r.proposals.any { it.typed == "recieve" && it.proposed == "receive" })
    }
}
