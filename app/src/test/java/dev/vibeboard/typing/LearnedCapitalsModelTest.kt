// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.collect.SecureStore
import dev.vibeboard.collect.FakeCipher
import dev.vibeboard.typing.LearnedCapitals.Obs
import helium314.keyboard.latin.CapsMode
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The rule of the learned capitals and the model behind it, without an editor. */
class LearnedCapitalsModelTest {
    private val C = "John"
    private val L = ""

    @Test fun `a form needs three uses and the recent majority`() {
        assertNull(LearnedCapitals.learnedOf(listOf(C, C)))
        assertEquals(C, LearnedCapitals.learnedOf(listOf(C, C, C)))
        assertEquals(C, LearnedCapitals.learnedOf(listOf(C, C, C, L)))   // one lower case use after: still learned
        assertNull(LearnedCapitals.learnedOf(listOf(C, C, C, L, L)))     // two: back to lower case
        assertEquals(C, LearnedCapitals.learnedOf(listOf(L, L, L, C, C, C))) // old lower case uses weigh less
        assertNull(LearnedCapitals.learnedOf(listOf(C, C, C, L, L, L)))
        assertNull(LearnedCapitals.learnedOf(listOf(C, L, C, L, C, L)))  // the newest weighs most: lower case wins
        assertEquals("JOHN", LearnedCapitals.learnedOf(listOf(C, C, C, "JOHN", "JOHN", "JOHN", "JOHN")))
    }

    @Test fun `classification`() {
        fun c(w: String, m: CapsMode = CapsMode.OFF, start: Boolean = false) = LearnedCapitals.classify(w, m) { start }
        assertTrue(c("john") === Obs.Lower)
        assertEquals("John", (c("John", CapsMode.MANUAL) as Obs.Capital).form)
        assertTrue(c("John", CapsMode.MANUAL, start = true) === Obs.Neutral)  // sentence start: neutral even though the user shifted
        assertTrue(c("John", CapsMode.AUTO) === Obs.Neutral)                  // the keyboard capitalised
        assertNull(c("John", CapsMode.MANUAL_LOCKED))                         // caps lock: only all caps counts
        assertEquals("GPU", (c("GPU", CapsMode.MANUAL_LOCKED) as Obs.Capital).form)
        assertTrue(c("GPU", CapsMode.AUTO_LOCKED) === Obs.Neutral)             // a field that forces capitals: neutral, whatever is typed
        assertTrue(c("gpu", CapsMode.AUTO_LOCKED) === Obs.Neutral)
        assertEquals("iPhone", (c("iPhone", CapsMode.OFF, start = true) as Obs.Capital).form)
        assertNull(c("A", CapsMode.MANUAL)); assertNull(c("a1")); assertNull(c("don't!"))
        assertEquals("NASA's", (c("NASA's") as Obs.Capital).form)
    }

    @Test fun `sentence start`() {
        listOf("", "   ", "ok. ", "ok.", "what? ", "ok!\n", "line\n", "ok. \"", "ok. (", "x… ").forEach { assertTrue(LearnedCapitals.isSentenceStart(it), "'$it'") }
        listOf("so ", "he said \"", "a, ", "mr", "ok: ", "ok.com ").forEach { assertFalse(LearnedCapitals.isSentenceStart(it), "'$it'") }
    }

    @Test fun `only words with a capital get an entry, lower case uses are counted for them`() {
        val m = LearnedCapitals.model; m.clear()
        assertFalse(LearnedCapitals.observe("hello", "hello", CapsMode.OFF) { false })
        assertEquals(0, LearnedCapitals.entryCount())
        repeat(3) { LearnedCapitals.observe("John", "John", CapsMode.MANUAL) { false } }
        assertEquals("John", LearnedCapitals.formFor("john"))
        assertEquals("John", LearnedCapitals.formFor("JOHN")) // the key is case folded
        assertEquals(1, LearnedCapitals.learnedCount())
        // a corrected or picked word is neutral
        assertFalse(LearnedCapitals.observe("John", "john", CapsMode.OFF) { false })
        assertEquals("John", LearnedCapitals.formFor("john"))
        m.clear()
    }

    @Test fun `the least recently used words are dropped at the cap`() {
        val m = LearnedCapitals.CapsModel()
        for (i in 0 until LearnedCapitals.MAX_ENTRIES + 5) m.observe("word$i", "Word$i", true)
        assertEquals(LearnedCapitals.MAX_ENTRIES, m.size())
        assertNull(m.learnedForm("word0"))
        assertEquals(null, m.learnedForm("word${LearnedCapitals.MAX_ENTRIES + 4}")) // one use is not learned, but it is stored
        m.observe("word10", "Word10", true) // touched: goes to the end
        for (i in 0 until 10) m.observe("late$i", "Late$i", true)
        assertEquals(LearnedCapitals.MAX_ENTRIES, m.size())
        assertTrue(m.encode().isNotEmpty())
    }

    @Test fun `the model survives a round trip through the encrypted store and merges older data below newer`() {
        val dir = createTempDirectory("vbcaps").toFile()
        val file = File(dir, "vibeboard/caps.bin")
        val cipher = FakeCipher()
        var clock = 1_000_000L
        val a = LearnedCapitals.CapsModel()
        repeat(3) { a.observe("john", "John", true) }
        a.observe("john", "", false)
        a.observe("nasa", "NASA", true)
        val sa = SecureStore(file, cipher, a, { clock })
        assertEquals(SecureStore.State.READY, sa.load())
        assertTrue(sa.save(force = true))
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("john")) // encrypted
        val b = LearnedCapitals.CapsModel()
        b.observe("john", "John", true) // counted since the start, newer than what is on disk
        b.observe("zed", "Zed", true)
        assertEquals(SecureStore.State.READY, SecureStore(file, cipher, b, { clock }).load())
        assertEquals("John", b.learnedForm("john")) // C C C L C: still learned
        assertEquals(3, b.size())
        // erase removes the file and the words
        val s2 = SecureStore(file, cipher, b, { clock }); s2.load(); s2.erase()
        assertFalse(file.exists()); assertEquals(0, b.size())
    }

    @Test fun `garbage on disk is refused and not merged`() {
        val m = LearnedCapitals.CapsModel()
        assertFalse(m.mergeOlder(byteArrayOf(1, 2, 3)))
        assertFalse(m.mergeOlder(SecureStore.gzip("other\nx\ty".toByteArray())))
        assertEquals(0, m.size())
    }

    @Test fun `forgetting clears every word`() {
        repeat(3) { LearnedCapitals.model.observe("john", "John", true) }
        assertEquals(1, LearnedCapitals.learnedCount())
        LearnedCapitals.forget()
        assertEquals(0, LearnedCapitals.entryCount())
        assertNull(LearnedCapitals.formFor("john"))
    }
}
