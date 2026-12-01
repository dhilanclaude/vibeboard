// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Handles in the personal store: their own class ("@" + handle), known from the second use, never words, never contexts, kept by encode / merge. */
class PersonalHandlesTest {
    private fun handles(m: PersonalModel) = ArrayList<String>().also { l -> m.forEachHandle { h, _ -> l += h } }.sorted()
    private fun words(m: PersonalModel) = ArrayList<String>().also { l -> m.forEachWord { w, _ -> l += w } }.sorted()

    @Test fun handlesAreTheirOwnClass() {
        val a = PersonalModel(); val b = PersonalModel()
        for (m in listOf(a, b)) { repeat(2) { m.observe("hello", null, null, 1) }; repeat(2) { m.observe("world", "hello", null, 1) } }
        a.observe("@johnsmith", null, null, 1)
        assertEquals(emptyList(), handles(a), "known from the second use")
        assertEquals(1, a.handleUses("johnsmith"))
        a.observe("@johnsmith", null, null, 1)
        assertEquals(listOf("johnsmith"), handles(a))
        assertEquals(words(b), words(a)); assertEquals(b.topWords(10), a.topWords(10)); assertEquals(b.counts().words, a.counts().words)
        assertEquals(-1, a.userF("johnsmith"))
        // a handle is no context and has none
        a.observe("how", "@johnsmith", null, 1)
        assertEquals(0.0, a.countOf("how", "@johnsmith"))
        a.observe("@janedoe", "hello", null, 1)
        assertEquals(0.0, a.countOf("@janedoe", "hello"))
        assertTrue(a.continuations(listOf("hello"), 5).none { it.startsWith("@") })
        // kept by the store's encoding (the file and the learned-data backup)
        val c = PersonalModel(); assertTrue(c.mergeOlder(a.encode(withBuckets = false)))
        assertEquals(listOf("johnsmith"), handles(c))
        assertTrue(c.removeWord("@johnsmith")); assertEquals(emptyList(), handles(c))
    }

    @Test fun aTokenIsKnownFromItsSecondUseOrARestoreNotFromTheFirst() {
        val m = PersonalModel()
        assertFalse(m.handleKnown('/', "test"), "never kept")
        m.observe("/test", null, null, 1)
        assertEquals(1, m.handleUses('/', "test"))
        assertFalse(m.handleKnown('/', "test"), "kept once: counted, not known (the correctors do not protect it yet)")
        m.observe("/test", null, null, 1)
        assertTrue(m.handleKnown('/', "test"), "kept twice: known like a word")
        assertFalse(m.handleKnown('!', "test"), "another sign is another token")
        // a restore makes it known at once
        m.observe("!help", null, null, 1)
        assertFalse(m.handleKnown('!', "help"))
        assertTrue(m.markKnown("!help"))
        assertTrue(m.handleKnown('!', "help"), "restored: known at once")
        // fixed by hand more often than kept: not known any more
        repeat(3) { m.noteFixed("/test") }
        assertFalse(m.handleKnown('/', "test"))
    }

    @Test fun everySignIsItsOwnClassOfOneTable() {
        val m = PersonalModel()
        repeat(2) { m.observe("hello", null, null, 1) }
        for (key in listOf("/test", "!help", "\\alpha", "\$x", ":smile", ".env", "-v", "@jane", "#tag", "~https://example.org/page")) repeat(2) { m.observe(key, "hello", null, 1) }
        for (kind in "/!\\\$:.-@#~") assertEquals(1, ArrayList<String>().also { l -> m.forEachHandle(kind) { h, _ -> l += h } }.size, "kind $kind")
        val l = ArrayList<String>(); m.forEachHandle('/') { h, _ -> l += h }; assertEquals(listOf("test"), l)
        assertEquals(2, m.handleUses('/', "test")); assertEquals(0, m.handleUses('!', "test"))
        assertEquals(emptyList(), words(m).filter { it != "hello" }, "no sign entry is a word")
        assertEquals(0.0, m.countOf("/test", "hello"), "no pairs")
        assertTrue(m.removeWord("/test")); assertEquals(0, m.handleUses('/', "test"))
        val c = PersonalModel(); assertTrue(c.mergeOlder(m.encode(withBuckets = false)))
        assertEquals(2, c.handleUses('~', "https://example.org/page"))
    }

    @Test fun addressesKeptInALongerFormAreCutAndMerged() {
        val m = PersonalModel()
        repeat(2) { m.observe("~https://example.org/docs/a/b", null, null, 1) }
        m.observe("~https://example.org/docs/c", null, null, 1)
        m.observe("~https://example.org/other/x", null, null, 1)
        m.observe("~https://user:pw@example.org/secret", null, null, 1)
        val cut: (String) -> String? = { a -> if (a.contains("@")) null else a.split('/').take(4).joinToString("/") }
        assertTrue(m.renameAddresses(cut))
        val l = ArrayList<String>(); m.forEachHandle('~') { h, _ -> l += h }
        assertEquals(listOf("https://example.org/docs"), l, "the three docs entries became one, known (3 uses); the others are used once")
        assertEquals(3, m.handleUses('~', "https://example.org/docs"))
        assertEquals(1, m.handleUses('~', "https://example.org/other"))
        assertEquals(0, m.handleUses('~', "https://user:pw@example.org/secret"), "an address with user-info is dropped")
        assertEquals(0, m.handleUses('~', "https://example.org/docs/a/b"))
        assertEquals(false, m.renameAddresses(cut), "nothing left to change")
    }

    @Test fun forEachTokenListsATokenTypedOnceThatForEachHandleDoesNotGiveOut() {
        val m = PersonalModel()
        m.observe("~sam@example.com", null, null, 1); m.observe("/qwix", null, null, 1)
        fun all(kind: Char) = ArrayList<Triple<String, Int, Boolean>>().also { l -> m.forEachToken(kind) { h, f, k -> l += Triple(h, f, k) } }
        assertEquals(emptyList(), ArrayList<String>().also { l -> m.forEachHandle('~') { h, _ -> l += h } }, "the readers that act on tokens see known ones only")
        assertEquals(listOf("sam@example.com"), all('~').map { it.first }); assertFalse(all('~')[0].third, "typed once: stored, not known")
        assertEquals(listOf("qwix"), all('/').map { it.first }); assertTrue(all('@').isEmpty(), "each sign its own class")
        m.observe("~sam@example.com", null, null, 1)
        assertTrue(all('~')[0].third, "known from the second use")
        assertTrue(m.removeWord("~sam@example.com")); assertTrue(all('~').isEmpty())
    }
}
