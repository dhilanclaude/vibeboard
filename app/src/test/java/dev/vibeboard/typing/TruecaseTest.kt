// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class TruecaseTest {
    @AfterTest fun clean() { LearnedCapitals.model.clear() }

    @Test fun `sentence starts, I forms and day names get capitals`() {
        assertEquals("I went to paris on Monday. I'm sure its fine, don't worry. Ok", Truecase.apply("i went to paris on monday. i'm sure its fine, don't worry. ok", false))
        assertEquals("Hello there! How are you? Fine", Truecase.apply("hello there! how are you? fine", true))
        assertEquals("hello there! How are you?\nFine", Truecase.apply("hello there! how are you?\nfine", false))
    }

    @Test fun `a cut text does not start a sentence, abbreviations and numbers do not end one`() {
        assertEquals("and then we left. The end", Truecase.apply("and then we left. the end", false))
        assertEquals("version 3.14 is out, see google.com for e.g. details", Truecase.apply("version 3.14 is out, see google.com for e.g. details", false))
    }

    @Test fun `words with a capital stay and learned forms are applied`() {
        repeat(3) { LearnedCapitals.model.observe("gpu", "GPU", true) }
        assertEquals("my GPU and my iPhone, NASA said", Truecase.apply("my gpu and my iPhone, NASA said", false))
        assertEquals("may march august", Truecase.apply("may march august", false))
    }
}
