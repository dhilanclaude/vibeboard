// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** "Erase collected data" leaves nothing of a store on the phone: not the files an earlier problem set aside (NAME.bad-TIME, NAME.lost-N) either. */
class SecureStoreEraseTest {
    private val dir = createTempDirectory("vberase").toFile()
    private val file = File(dir, "x.bin")
    private var wall = 1000L

    private class Text(var s: String = "", var n: Long = 0) : StorePayload {
        override fun changeCount() = n
        override fun clear() { s = ""; n++ }
        override fun encode() = s.toByteArray()
        override fun mergeOlder(bytes: ByteArray): Boolean { s = String(bytes) + s; return true }
    }

    @AfterTest fun tearDown() { dir.deleteRecursively() }

    @Test fun eraseDeletesTheSetAsideFilesToo() {
        val s = SecureStore(file, FakeCipher(), Text("abc", 1), { 1_000_000L }, { true }, { wall++ })
        s.load()
        assertTrue(s.save(force = true))
        File(dir, "x.bin.bad-5").writeBytes(byteArrayOf(1, 2, 3))
        File(dir, "x.bin.bad-9").writeBytes(byteArrayOf(1, 2, 3))
        File(dir, "x.bin.lost-1").writeBytes(byteArrayOf(4, 5, 6))
        File(dir, "other.bin.bad-5").writeBytes(byteArrayOf(7))   // another store's
        s.erase()
        assertEquals(listOf("other.bin.bad-5"), dir.listFiles()!!.map { it.name }.sorted())
    }
}
