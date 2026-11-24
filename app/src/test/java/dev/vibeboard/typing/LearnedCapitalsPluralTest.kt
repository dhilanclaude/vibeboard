// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import helium314.keyboard.latin.CapsMode
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Acronym plurals and words typed both ways (docs/engine-decoder.md, sections "Acronym plurals" and "Words typed both ways"). Synthetic words. */
class LearnedCapitalsPluralTest {
    @BeforeTest fun clean() { LearnedCapitals.model.clear(); LearnedCapitals.isDictionaryWord = { it in setOf("its", "ids", "was") } }
    @AfterTest fun reset() { LearnedCapitals.model.clear(); LearnedCapitals.isDictionaryWord = { true } }

    /** the user typed [typed] and it was committed as [chosen] (a field where learned forms apply unless [formsApply] is false) */
    private fun use(typed: String, chosen: String = typed, formsApply: Boolean = true) =
        LearnedCapitals.observe(chosen, typed, CapsMode.OFF, formsApply) { false }
    private fun caps(word: String, n: Int) = repeat(n) { use(word) }

    @Test fun `the plural and possessive of a learned acronym come out in its form`() {
        caps("LLM", 3)
        assertEquals("LLM", LearnedCapitals.formFor("llm"))
        assertEquals("LLMs", LearnedCapitals.formFor("llms"))
        assertEquals("LLM's", LearnedCapitals.formFor("llm's"))
        assertEquals("LLM’s", LearnedCapitals.formFor("llm’s"))
        assertNull(LearnedCapitals.formFor("llmss"))
        assertNull(LearnedCapitals.formFor("Llms"), "typed with a capital: as typed")
    }

    @Test fun `an ordinary word ending in s stays a word`() {
        caps("IT", 3); caps("ID", 3); caps("WA", 3)
        assertNull(LearnedCapitals.formFor("its"), "its is a dictionary word")
        assertNull(LearnedCapitals.formFor("ids"))
        assertNull(LearnedCapitals.formFor("was"))
        caps("John", 3)
        assertEquals("John", LearnedCapitals.formFor("john"))
        assertNull(LearnedCapitals.formFor("johns"), "a learned name is no acronym")
        LearnedCapitals.isDictionaryWord = { true }
        caps("GPU", 3)
        assertNull(LearnedCapitals.formFor("gpus"), "until the dictionary can be asked, no plural is made")
    }

    @Test fun `the user's own lower-case use of the plural wins`() {
        caps("LLM", 3)
        assertEquals("LLMs", LearnedCapitals.formFor("llms"))
        use("llms")                                   // the form was undone and llms committed as typed: two lower-case observations of llms
        assertNull(LearnedCapitals.formFor("llms"))
        assertEquals("LLM", LearnedCapitals.formFor("llm"), "the base is untouched")
        // the plural typed in capitals by the user is its own learned form, whatever the base
        caps("GPUs", 3)
        assertEquals("GPUs", LearnedCapitals.formFor("gpus"))
    }

    @Test fun `a word typed both ways is offered, not applied`() {
        // LOL, lol, LOL, lol, LOL, LOL: LOL is the recent majority, but the window holds two lower-case uses
        use("LOL"); use("lol", formsApply = false); use("LOL"); use("lol", formsApply = false); caps("LOL", 2)
        assertNull(LearnedCapitals.formFor("lol"))
        assertEquals("LOL", LearnedCapitals.offeredFor("lol"))
        // one clear habit: GPU always in capitals, one lower-case use among them
        caps("GPU", 4); use("gpu", formsApply = false)
        assertEquals("GPU", LearnedCapitals.formFor("gpu"))
        assertNull(LearnedCapitals.offeredFor("gpu"), "an automatic form is not offered as well")
    }

    @Test fun `a restored form counts twice`() {
        caps("LOL", 3)
        assertEquals("LOL", LearnedCapitals.formFor("lol"))
        use("lol")                                    // converted, then restored: committed as typed
        assertNull(LearnedCapitals.formFor("lol"))
        // a lower-case use where learned forms do not apply (no conversion to undo) counts once
        LearnedCapitals.model.clear(); caps("NASA", 3); use("nasa", formsApply = false)
        assertEquals("NASA", LearnedCapitals.formFor("nasa"))
    }

    @Test fun `the plural of an acronym typed both ways is offered like its base`() {
        use("LLM"); use("llm", formsApply = false); use("LLM"); use("llm", formsApply = false); caps("LLM", 2)
        assertNull(LearnedCapitals.formFor("llm"))
        assertNull(LearnedCapitals.formFor("llms"))
        assertEquals("LLMs", LearnedCapitals.offeredFor("llms"))
    }

    @Test fun `converted uses are neutral`() {
        caps("LOL", 3)
        repeat(5) { use("lol", chosen = "LOL") }      // the keyboard converted them and the user kept them
        assertEquals("LOL", LearnedCapitals.formFor("lol"))
    }
}
