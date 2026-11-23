// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import kotlin.test.Test
import kotlin.test.assertEquals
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
}
