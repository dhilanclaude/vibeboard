// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The stored form of e-mail addresses ([AddressRule.storedEmail]) and which committed words belong to one ([EmailTokens]). */
class EmailTokensTest {
    @Test fun theStoredForm() {
        for ((text, want) in listOf(
            "write to Sam.Jones@Example.com" to "sam.jones@example.com", "(sam@example.com)." to "sam@example.com", "<sam@example.com>," to "sam@example.com",
            "mailto:sam@example.com" to "sam@example.com", "sam_j+x%y@mail.example.co.uk" to "sam_j+x%y@mail.example.co.uk", "o'neil@example.org" to "o'neil@example.org", "7@example.org" to "7@example.org"))
            assertEquals(want, AddressRule.storedEmail(text), text)
        for (text in listOf("", "sam", "sam@", "@sam", "@example.com", "sam@example", "sam@example.c", "sam@example.c0", "sam@@example.com", "a@b@example.com", ".sam@example.com", "sam.@example.com",
            "sa..m@example.com", "sam@-example.com", "sam@example..com", "sam@example.com/x", "https://user@example.com", "user:pw@example.com", "sam@example.com x", "___@example.com", "a".repeat(65) + "@example.com"))
            assertNull(AddressRule.storedEmail(text), text)
    }

    @Test fun anEntryIsAWebAddressOrAnEmailAddressAndNothingElse() {
        assertEquals("sam@example.com", AddressRule.storedEntry("sam@example.com")); assertEquals("https://example.org/docs", AddressRule.storedEntry("https://example.org/docs/a"))
        assertNull(AddressRule.storedEntry("https://user:pw@example.org/secret"))
        assertTrue(AddressRule.isEmailEntry("sam@example.com")); assertFalse(AddressRule.isEmailEntry("https://example.org/a")); assertFalse(AddressRule.isEmailEntry("Sam@example.com")); assertFalse(AddressRule.isEmailEntry("sam"))
    }

    @Test fun theWordThatTheCacheHoldsTwiceIsThereOnce() {
        assertEquals("to sam@example.org", EmailTokens.once("to sam@example.orgorg", "org", "org")); assertEquals("so I", EmailTokens.once("so iI", "i", "I"))
        assertEquals("to sam@example.org", EmailTokens.once("to sam@example.org", "org", "org")); assertEquals("x", EmailTokens.once("x", "", "x")); assertNull(EmailTokens.once(null, "a", "a"))
    }

    private val kept = ArrayList<String>(); private val learned = ArrayList<String>()
    private var open = true
    private val e = EmailTokens { kept += it }
    private fun commit(word: String, text: String, sep: String?, mayHold: Boolean = true) = e.commit(word, text, sep, mayHold, { open }) { learned += word }
    private fun at() = e.typed('@'.code)

    @Test fun thePiecesOfAnAddressAreNoWords() {
        for (second in listOf("to sam.jones@example", "to sam. jones@example")) {   // joined at once, or only when the period after the host's first part comes
            kept.clear()
            commit("sam", "to sam", "."); at(); commit("jones@example", second, "."); commit("com", "to sam.jones@example.com", " ")
            assertEquals(listOf("sam.jones@example.com"), kept); assertEquals(emptyList<String>(), learned)
        }
    }

    @Test fun theLastWordOfASentenceBeforeAnAddressIsAWord() {
        commit("me", "ask me", "."); at(); commit("sam@example", "ask me. sam@example", "."); commit("com", "ask me. sam@example.com", " ")
        assertEquals(listOf("sam@example.com"), kept); assertEquals(listOf("me"), learned)
    }

    @Test fun ordinaryWordsAreLearnedInTheirOrder() {
        commit("see", "see", " "); commit("you", "you", "."); assertEquals(listOf("see"), learned)
        commit("then", "then", " ")
        assertEquals(listOf("see", "you", "then"), learned); assertTrue(kept.isEmpty())
        commit("foo", "foo", "_"); commit("bar", "foo_bar", " ")
        assertEquals(listOf("see", "you", "then", "foo", "bar"), learned)
    }

    @Test fun anAddressAtTheEndOfASentence() {
        at(); commit("sam@example", "sam@example", "."); commit("com", "sam@example.com", "."); assertTrue(kept.isEmpty())
        commit("Then", "Then", " ")
        assertEquals(listOf("sam@example.com"), kept); assertEquals(listOf("Then"), learned)
    }

    @Test fun onlyAnAddressWhoseAtSignWasTypedIsKeptAndOnlyOnce() {
        commit("com", "sam@example.com", " ")
        assertTrue(kept.isEmpty()); assertTrue(learned.isEmpty())
        e.typedText("@example.com"); commit("com", "sam@example.com", ","); e.fieldEnded("sam@example.com")
        assertEquals(listOf("sam@example.com"), kept)
        at(); e.cursorJumped(); e.fieldEnded("sam@example.com"); assertEquals(1, kept.size)
        at(); e.picked("sam@example.com"); e.fieldEnded("sam@example.com"); assertEquals(2, kept.size)
    }

    @Test fun theEndOfTheFieldKeepsTheAddressBeingTypedAndLearnsTheWordsHeld() {
        commit("sam", "sam", "."); at(); e.fieldEnded("sam.jones@example.com")
        assertEquals(listOf("sam.jones@example.com"), kept); assertTrue(learned.isEmpty())
        commit("bye", "bye", "."); e.fieldEnded("bye.")
        assertEquals(listOf("bye"), learned); assertEquals(1, kept.size)
        at(); e.fieldEnded("sam@exam"); assertEquals(1, kept.size)
    }

    @Test fun aHeldWordIsNotLearnedOnceItsGateClosedAndAWordThatMayNotBeLearnedIsNotHeld() {
        commit("secret", "secret", "."); open = false; commit("next", "next", " ")
        assertEquals(listOf("next"), learned)
        learned.clear(); commit("x", "x", ".", mayHold = false); assertEquals(listOf("x"), learned)
    }

    @Test fun aHeldWordThatIsDeletedIsNeitherLearnedNorUnlearned() {
        commit("sam", "sam", "."); assertTrue(e.forget("sam")); assertFalse(e.forget("sam"))
        commit("next", "next", " "); assertEquals(listOf("next"), learned)
    }

    @Test fun aWordHeldWhenTheStoreIsErasedIsNeverLearned() {
        commit("see", "see", " "); commit("you", "see you", "."); assertEquals(listOf("see"), learned)   // "you" is held for the next commit
        EmailTokens.resetAll()                                                                              // Forget all / Erase
        commit("then", "see you. then", " ")
        assertEquals(listOf("see", "then"), learned); assertTrue(kept.isEmpty())
        // an "@" typed before the erase does not keep an address after it
        at(); EmailTokens.resetAll(); commit("sam@example.com", "sam@example.com", " ")
        assertTrue(kept.isEmpty())
    }
}
