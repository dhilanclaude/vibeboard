// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A store file that can never be read is set aside (NAME.bad-TIME, the last two kept) and saving goes on; the health counter is told. */
class SecureStoreBadFileTest {
    private val dir = createTempDirectory("vbbad").toFile()
    private val file = File(dir, "sub/x.bin")
    private var wall = 1000L
    private var clock = 1_000_000L
    private val cipher = FakeCipher()
    private var bad = 0

    /** [rejects]: mergeOlder says false for stored bytes that start with this letter */
    private class Text(var s: String = "", var n: Long = 0, val rejects: Char? = null) : StorePayload {
        override fun changeCount() = n
        override fun clear() { s = ""; n++ }
        override fun encode() = s.toByteArray()
        override fun mergeOlder(bytes: ByteArray): Boolean {
            if (rejects != null && bytes.isNotEmpty() && bytes[0].toInt().toChar() == rejects) return false
            s = String(bytes) + s; return true
        }
    }

    private fun store(p: StorePayload) = SecureStore(file, cipher, p, { clock }, { true }, { wall++ })
    private fun asides() = file.parentFile.listFiles()!!.filter { it.name.startsWith("x.bin.bad-") }.sortedBy { it.name }

    @AfterTest fun tearDown() { SecureStore.onBadFile = null; dir.deleteRecursively() }

    @Test fun badHeaderIsSetAsideAndSavingContinues() {
        SecureStore.onBadFile = { bad++ }
        file.parentFile.mkdirs()
        file.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7))
        val p = Text("abc", 1)
        val s = store(p)
        assertEquals(SecureStore.State.READY, s.load())
        assertEquals(1, bad)
        assertFalse(file.exists())
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7), asides().single().readBytes())
        assertTrue(s.save(force = true))
        val q = Text(); assertEquals(SecureStore.State.READY, store(q).load())
        assertEquals("abc", q.s)
    }

    @Test fun decryptedButUnparsableFileIsSetAsideToo() {
        val first = Text("Xold", 1); val s0 = store(first); s0.load(); assertTrue(s0.save(force = true))
        val onDisk = file.readBytes()
        SecureStore.onBadFile = { bad++ }
        val p = Text("new", 1, rejects = 'X')
        val s = store(p)
        assertEquals(SecureStore.State.READY, s.load())
        assertEquals(1, bad)
        assertContentEquals(onDisk, asides().single().readBytes())
        assertTrue(s.save(force = true))
        val q = Text(); store(q).load()
        assertEquals("new", q.s)
    }

    @Test fun onlyTheLastTwoAsideFilesAreKept() {
        file.parentFile.mkdirs()
        for (i in 1..4) {
            file.writeBytes(byteArrayOf(i.toByte(), 0, 0, 0, 0, 0))
            assertEquals(SecureStore.State.READY, store(Text()).load())
        }
        val kept = asides()
        assertEquals(2, kept.size)
        assertEquals(listOf<Byte>(3, 4), kept.map { it.readBytes()[0] })
    }

    @Test fun pruneBadSortsByTimeNotByName() {
        file.parentFile.mkdirs()
        for (t in listOf(9L, 100L, 20L)) File(dir, "sub/x.bin.bad-$t").writeText("t")
        File(dir, "sub/x.bin.bad-notanumber").writeText("keep")
        SecureStore.pruneBad(file.parentFile, "x.bin")
        assertEquals(setOf("x.bin.bad-100", "x.bin.bad-20", "x.bin.bad-notanumber"), file.parentFile.list()!!.toSet())
    }
}
