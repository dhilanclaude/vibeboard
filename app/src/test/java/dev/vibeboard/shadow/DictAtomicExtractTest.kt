// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import helium314.keyboard.latin.dictionary.DictionaryInfoUtils
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The keyboard's own main dictionary file must not exist half written: the decoder's lexicon build starts when the file exists (DecoderShadow.ownDictionaryPresent) and read
 * the first part only in the first process after an install (0.4.2-dev229: a lexicon with a third of the hyphenated words, acceptance step 28 failed in 4 of 12 fresh runs).
 */
class DictAtomicExtractTest {
    private val dir = File(System.getProperty("java.io.tmpdir"), "vb_atomic_extract_test").apply { deleteRecursively(); mkdirs() }

    @AfterTest fun clean() { dir.deleteRecursively() }

    /** gives [first] bytes, then waits for [release] before the rest (an extraction that is slow on a loaded phone) */
    private class Stalling(first: ByteArray, rest: ByteArray, val reached: CountDownLatch, val release: CountDownLatch) : InputStream() {
        private val a = ByteArrayInputStream(first)
        private val b = ByteArrayInputStream(rest)
        override fun read(): Int { val x = a.read(); if (x >= 0) return x; reached.countDown(); release.await(10, TimeUnit.SECONDS); return b.read() }
        override fun read(buf: ByteArray, off: Int, len: Int): Int {
            val n = a.read(buf, off, len); if (n > 0) return n
            reached.countDown(); if (!release.await(10, TimeUnit.SECONDS)) throw IOException("test timeout")
            return b.read(buf, off, len)
        }
    }

    @Test fun targetDoesNotExistWhileTheCopyIsRunning() {
        val target = File(dir, "main.dict")
        val first = ByteArray(5000) { 1 }; val rest = ByteArray(7000) { 2 }
        val reached = CountDownLatch(1); val release = CountDownLatch(1)
        var error: Throwable? = null
        val t = Thread { try { DictionaryInfoUtils.copyToNewFileAtomically(Stalling(first, rest, reached, release), target) } catch (e: Throwable) { error = e } }
        t.start()
        assertTrue(reached.await(10, TimeUnit.SECONDS), "the copy reached its stall")
        assertFalse(target.exists(), "the dictionary file is not there while it is being written")
        assertFalse(dir.listFiles().orEmpty().any { it.name.substringBefore("_") == "main" || it.name == "main.dict" }, "no file a dictionary lookup would take")
        release.countDown(); t.join(10_000)
        error?.let { fail("copy failed: $it") }
        assertContentEquals(first + rest, target.readBytes())
        assertEquals(listOf("main.dict"), dir.list().orEmpty().toList(), "the temporary file is gone")
    }

    @Test fun aFailedCopyLeavesNothing() {
        val target = File(dir, "main.dict")
        val broken = object : InputStream() {
            var n = 0
            override fun read(): Int = if (n++ < 100) 7 else throw IOException("read failed")
            override fun read(buf: ByteArray, off: Int, len: Int): Int { if (n >= 100) throw IOException("read failed"); val k = minOf(len, 100 - n); for (i in 0 until k) buf[off + i] = 7; n += k; return k }
        }
        try { DictionaryInfoUtils.copyToNewFileAtomically(broken, target); fail("expected the failure") } catch (_: IOException) {}
        assertEquals(emptyList<String>(), dir.list().orEmpty().toList())
    }

    @Test fun aFailedCopyKeepsAFileThatWasThere() {
        val target = File(dir, "main.dict"); target.writeBytes(byteArrayOf(9, 9, 9))
        val broken = object : InputStream() { override fun read(): Int = throw IOException("read failed"); override fun read(b: ByteArray, o: Int, l: Int): Int = throw IOException("read failed") }
        try { DictionaryInfoUtils.copyToNewFileAtomically(broken, target); fail("expected the failure") } catch (_: IOException) {}
        assertContentEquals(byteArrayOf(9, 9, 9), target.readBytes())
        assertEquals(listOf("main.dict"), dir.list().orEmpty().toList())
    }

    @Test fun createsTheFolderAndReplacesAnOldFile() {
        val target = File(File(dir, "sub"), "main.dict")
        DictionaryInfoUtils.copyToNewFileAtomically(ByteArrayInputStream(byteArrayOf(1, 2, 3)), target)
        assertContentEquals(byteArrayOf(1, 2, 3), target.readBytes())
        DictionaryInfoUtils.copyToNewFileAtomically(ByteArrayInputStream(byteArrayOf(4, 5)), target)
        assertContentEquals(byteArrayOf(4, 5), target.readBytes())
        assertEquals(listOf("main.dict"), target.parentFile!!.list().orEmpty().toList())
    }
}
