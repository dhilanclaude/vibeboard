// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.engine.decode.UrlLike.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "Recognize web addresses while typing": which tokens are web addresses (the detection rule), and which ordinary writing must never match. Synthetic text only.
 */
class UrlLikeTest {
    private fun kind(text: String, field: Boolean = false) = UrlLike.kindOfText(text, field)

    @Test fun aSchemeIsAnAddressFromTheSlashes() {
        assertEquals(Kind.NONE, kind("https:"))
        assertEquals(Kind.NONE, kind("https:/"))
        assertEquals(Kind.SCHEME, kind("https://"))
        assertEquals(Kind.SCHEME, kind("see https://exam"))
        assertEquals(Kind.SCHEME, kind("ftp://files.example.org/a/b?x=1&y=2"))
        assertEquals(Kind.SCHEME, kind("(https://example.org/path"))
        assertEquals(Kind.NONE, kind("10://"), "a scheme starts with a letter")
    }

    @Test fun wwwIsAnAddressFromItsPeriod() {
        assertEquals(Kind.NONE, kind("www"))
        assertEquals(Kind.WWW, kind("www."))
        assertEquals(Kind.WWW, kind("go to www.exa"))
        assertEquals(Kind.WWW, kind("WWW.Example"))
    }

    @Test fun aHostWithItsTopLevelDomainWrittenOutIsAnAddress() {
        assertEquals(Kind.NONE, kind("github"))
        assertEquals(Kind.NONE, kind("github."))
        assertEquals(Kind.NONE, kind("github.c"))
        assertEquals(Kind.DOMAIN, kind("github.com"))
        assertEquals(Kind.DOMAIN, kind("open github.com"))
        assertEquals(Kind.DOMAIN, kind("en.wikipedia.org"))
        assertEquals(Kind.DOMAIN, kind("bbc.co.uk"))
        assertEquals(Kind.DOMAIN, kind("bbc.co."), "a typed period after a top-level domain keeps it")
        assertEquals(Kind.DOMAIN, kind("github.com:443"))
        assertEquals(Kind.DOMAIN, kind("Github.com"), "an automatic capital at the start")
        assertEquals(Kind.NONE, kind("github.community"), "a longer word is no top-level domain")
        assertEquals(Kind.NONE, kind("end.comfortable"))
    }

    @Test fun aHostWithAPathIsAnAddressWhateverItsLastLabel() {
        assertEquals(Kind.PATH, kind("example.xyzq/"))
        assertEquals(Kind.PATH, kind("example.xyzq/page"))
        assertEquals(Kind.DOMAIN, kind("github.com/torvalds/linux?tab=readme&x=1"), "the top-level domain is known: the host is the cue")
        assertEquals(Kind.NONE, kind("example.xyzq?x=1"), "only a slash makes an unknown last label an address")
    }

    @Test fun aLocalPartBeforeAnAtSignIsAnEmailAddress() {
        assertEquals(Kind.NONE, kind("sam"))
        assertEquals(Kind.EMAIL, kind("sam@"))
        assertEquals(Kind.EMAIL, kind("write sam.jones+x@exa"))
        assertEquals(Kind.NONE, kind("@sam"), "a mention is no address")
        assertEquals(Kind.NONE, kind("@"))
        assertEquals(Kind.NONE, kind("a@b@"), "two at signs")
        assertEquals(Kind.NONE, kind("what is this @"), "the token is after the last space")
    }

    @Test fun anAddressFieldIsTheEvidenceFromTheFirstCharacter() {
        assertEquals(Kind.FIELD, kind("", true))
        assertEquals(Kind.FIELD, kind("wik", true))
    }

    @Test fun ordinaryWritingNeverMatches() {
        for (s in listOf("e.g.", "e.g.the", "i.e.", "U.S.", "U.S.A.", "a.m.", "p.m", "Mr.", "Dr.Smith", "end.Next", "3.14", "10.30", "10.30pm", "1,000.50", "v1.2.3", "192.168.1.1",
            "wait...ok", "and/or", "km/h", "1/2", "/start", "http", "yes.no", "ok.so", "well.it", "the.end", "etc.", "approx.", "so...", "a.b.c", "no.1", "Ph.D", "fig.3",
            "hello,", "(hello)", "can't", "it's", "x=1", "a&b", "what?", "who?!", "#tag", "@name", "100%", "$5.99", "R&D", "so.what?", "end.", "done."))
            assertEquals(Kind.NONE, kind(s), s)
    }

    @Test fun theModeEndsAtASpaceOrALineBreak() {
        assertEquals(Kind.DOMAIN, kind("github.com"))
        assertEquals(Kind.NONE, kind("github.com "))
        assertEquals(Kind.NONE, kind("github.com\n"))
        assertEquals(Kind.NONE, kind("github.com\t"))
        assertEquals(Kind.NONE, kind("see https://example.org and then"))
    }

    @Test fun backspaceIntoTheCueEndsTheMode() {
        assertEquals(Kind.SCHEME, kind("https://a"))
        assertEquals(Kind.NONE, kind("https:/"))
        assertEquals(Kind.DOMAIN, kind("a.org"))
        assertEquals(Kind.NONE, kind("a.or"))
    }

    @Test fun anAddressStaysOneWhileItIsTypedOn() {
        val full = "https://en.wikipedia.org/wiki/Some_page_(x)?a=1&b=2#frag"
        for (i in 8..full.length) assertEquals(Kind.SCHEME, kind(full.substring(0, i)), full.substring(0, i))
        val bare = "github.com/owner/repo-name/issues?q=is%3Aopen"
        for (i in 10..bare.length) assertEquals(Kind.DOMAIN, kind(bare.substring(0, i)), bare.substring(0, i))
    }

    @Test fun theTokenIsTheRunAfterTheLastWhitespaceCutAtTheLimit() {
        assertEquals("b.com", UrlLike.tokenOf("a b.com"))
        assertEquals("", UrlLike.tokenOf("a b.com "))
        assertEquals("", UrlLike.tokenOf(""))
        assertEquals(UrlLike.MAX_RUN, UrlLike.tokenOf("x".repeat(1000)).length)
    }

    @Test fun anEndedTokenIsWholeOnlyWithMoreThanItsCue() {
        assertFalse(UrlLike.wholeAddress("https://"))
        assertFalse(UrlLike.wholeAddress("www."))
        assertFalse(UrlLike.wholeAddress("sam@"))
        assertFalse(UrlLike.wholeAddress("(https://)"))
        assertTrue(UrlLike.wholeAddress("https://example.org"))
        assertTrue(UrlLike.wholeAddress("www.example"), "a host after www is enough")
        assertTrue(UrlLike.wholeAddress("github.com"))
        assertTrue(UrlLike.wholeAddress("github.com."), "a sentence-ending period is not part of it")
        assertTrue(UrlLike.wholeAddress("sam@example.org"))
        assertFalse(UrlLike.wholeAddress("sam@exa"))
        assertTrue(UrlLike.wholeAddress("(en.wikipedia.org/wiki/Cat)"))
    }

    @Test fun everyListedDomainIsLowerCaseLettersAndNoCommonWordFromTheLeftOutSet() {
        for (t in UrlLike.TLDS) { assertEquals(t, t.lowercase()); assertTrue(t.all { it.isLetter() }); assertTrue(t.length >= 2) }
        for (w in listOf("in", "it", "is", "at", "to", "by", "us", "so", "my", "as", "be", "no", "am", "me", "do", "id", "ad", "an", "or")) assertFalse(w in UrlLike.TLDS, w)
    }
}
