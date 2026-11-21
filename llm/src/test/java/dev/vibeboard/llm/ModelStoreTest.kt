// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelStoreTest {
    private lateinit var dir: File

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun gguf(n: Int, seed: Int = 1) = "GGUF".toByteArray() + ByteArray(n) { (it * seed).toByte() }
    private fun pinned(b: ByteArray, name: String = "m.gguf") = PinnedModel("m", "m", name, b.size.toLong(), sha(b), "https://example.invalid/m")
    private fun leftovers() = dir.listFiles()!!.filter { it.name.startsWith(".import-") }

    @BeforeTest fun setUp() { dir = File.createTempFile("vb-store", "").apply { delete(); mkdirs() } }
    @AfterTest fun tearDown() { dir.deleteRecursively() }

    @Test fun verifiedImportInstallsAndSurvivesRestart() {
        val data = gguf(100_000)
        val store = ModelStore(dir, listOf(pinned(data)))
        val r = store.stage({ ByteArrayInputStream(data) }, "m.gguf", data.size.toLong())
        assertIs<ImportResult.Verified>(r)
        assertNull(store.installed(), "nothing installed before install()")
        val inst = store.install(r.staged)
        assertNotNull(inst)
        assertEquals(sha(data), inst.sha256)
        assertEquals("m", inst.known?.id)
        assertTrue(data.contentEquals(inst.file.readBytes()))
        assertTrue(leftovers().isEmpty())
        assertEquals(sha(data), ModelStore(dir, listOf(pinned(data))).installed()?.sha256)
    }

    @Test fun unknownHashNeedsConfirmationAndIsNotKept() {
        val data = gguf(5000)
        val store = ModelStore(dir, listOf(pinned(gguf(7000))))
        val r = store.stage({ ByteArrayInputStream(data) }, "other.gguf")
        assertIs<ImportResult.Unknown>(r)
        assertNull(r.staged.known)
        store.discard(r.staged)
        assertTrue(leftovers().isEmpty())
        assertNull(store.installed())
        val again = store.stage({ ByteArrayInputStream(data) }, "other.gguf")
        assertIs<ImportResult.Unknown>(again)
        val inst = store.install(again.staged)
        assertNotNull(inst)
        assertNull(inst.known)
    }

    @Test fun truncatedKnownFileIsCorruptAndLeavesNothing() {
        val data = gguf(50_000)
        val store = ModelStore(dir, listOf(pinned(data, "m.gguf")))
        val r = store.stage({ ByteArrayInputStream(data.copyOf(30_000)) }, "m.gguf")
        assertIs<ImportResult.Corrupt>(r)
        assertTrue(leftovers().isEmpty())
        assertNull(store.installed())
    }

    @Test fun pickerSizeMismatchIsCorrupt() {
        val data = gguf(1000)
        val store = ModelStore(dir, emptyList())
        assertIs<ImportResult.Corrupt>(store.stage({ ByteArrayInputStream(data) }, null, expectedBytes = 2000))
        assertTrue(leftovers().isEmpty())
    }

    @Test fun notAGgufFileIsRefused() {
        val store = ModelStore(dir, emptyList())
        assertIs<ImportResult.NotAModel>(store.stage({ ByteArrayInputStream("hello world".toByteArray()) }, "x.txt"))
        assertIs<ImportResult.NotAModel>(store.stage({ ByteArrayInputStream(ByteArray(0)) }, "empty"))
        assertTrue(leftovers().isEmpty())
    }

    @Test fun readFailureHalfwayLeavesNoPartialFile() {
        val data = gguf(200_000)
        val store = ModelStore(dir, listOf(pinned(data)))
        val broken = object : InputStream() {
            private val inner = ByteArrayInputStream(data)
            private var left = 70_000
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) throw IOException("disk went away")
                val n = inner.read(b, off, minOf(len, left)); left -= maxOf(n, 0); return n
            }
        }
        assertIs<ImportResult.Failed>(store.stage({ broken }, "m.gguf"))
        assertTrue(leftovers().isEmpty())
        assertNull(store.installed())
    }

    @Test fun cancelledImportLeavesNothing() {
        val data = gguf(500_000)
        val store = ModelStore(dir, listOf(pinned(data)))
        var calls = 0
        assertIs<ImportResult.Failed>(store.stage({ ByteArrayInputStream(data) }, "m.gguf", isCancelled = { ++calls > 2 }))
        assertTrue(leftovers().isEmpty())
    }

    @Test fun staleTempFilesAreCleanedOnStart() {
        File(dir, ".import-123").writeText("partial")
        ModelStore(dir, emptyList())
        assertTrue(leftovers().isEmpty())
    }

    @Test fun installReplacesAndDeleteRemoves() {
        val a = gguf(3000, 1)
        val b = gguf(4000, 3)
        val store = ModelStore(dir, listOf(pinned(a), pinned(b)))
        store.install((store.stage({ ByteArrayInputStream(a) }, null) as ImportResult.Verified).staged)
        val second = store.install((store.stage({ ByteArrayInputStream(b) }, null) as ImportResult.Verified).staged)
        assertEquals(sha(b), second?.sha256)
        assertEquals(sha(b), store.installed()?.sha256)
        store.delete()
        assertNull(store.installed())
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun modelChangedBehindOurBackIsNotInstalled() {
        val data = gguf(3000)
        val store = ModelStore(dir, listOf(pinned(data)))
        store.install((store.stage({ ByteArrayInputStream(data) }, null) as ImportResult.Verified).staged)
        File(dir, "model.gguf").appendBytes(byteArrayOf(1))
        assertNull(store.installed())
    }

    @Test fun catalogHashesAreWellFormed() {
        for (m in ModelCatalog.all) {
            assertEquals(64, m.sha256.length)
            assertTrue(m.sha256.all { it in "0123456789abcdef" })
            assertTrue(m.downloadUrl.startsWith("https://huggingface.co/") && m.downloadUrl.endsWith(m.fileName))
            assertTrue(m.downloadUrl.contains(ModelCatalog.COMMIT))
        }
        assertEquals(ModelCatalog.all.size, ModelCatalog.all.map { it.sha256 }.toSet().size)
    }
}
