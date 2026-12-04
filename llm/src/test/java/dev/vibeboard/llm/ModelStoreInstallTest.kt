// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** install() never deletes the old model before the new one is in place; a failure keeps the old model and info. */
class ModelStoreInstallTest {
    private lateinit var dir: File
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun gguf(seed: Int) = GgufTestFile.bytes(vocab = 10, seed = seed, tensorElements = 4000L + seed)
    private fun pinned(b: ByteArray) = PinnedModel("m", "m", "m.gguf", b.size.toLong(), sha(b), "https://example.invalid/m")

    @BeforeTest fun setUp() { dir = File.createTempFile("vb-inst", "").apply { delete(); mkdirs() } }
    @AfterTest fun tearDown() { dir.deleteRecursively() }

    private fun stage(store: ModelStore, b: ByteArray) =
        (store.stage({ ByteArrayInputStream(b) }, "m.gguf", b.size.toLong()) as ImportResult.Verified).staged

    @Test fun failureWhileWritingTheInfoKeepsTheOldModelAndInfo() {
        val a = gguf(1); val b = gguf(2)
        val store = ModelStore(dir, listOf(pinned(a), pinned(b)))
        assertNotNull(store.install(stage(store, a)))
        val model = File(dir, "model.gguf"); val info = File(dir, "model.info")
        val modelBytes = model.readBytes(); val infoBytes = info.readBytes()
        val staged = stage(store, b)
        File(dir, ".import-info").mkdirs()   // the temporary info file cannot be written (as on a full disk)
        assertNull(store.install(staged))
        assertContentEquals(modelBytes, model.readBytes())
        assertContentEquals(infoBytes, info.readBytes())
        assertEquals(sha(a), store.installed()?.sha256)
        assertTrue(!staged.file.exists())
    }

    @Test fun replacingAnInstalledModelWorks() {
        val a = gguf(1); val b = gguf(2)
        val store = ModelStore(dir, listOf(pinned(a), pinned(b)))
        assertNotNull(store.install(stage(store, a)))
        assertEquals(sha(b), store.install(stage(store, b))?.sha256)
        assertEquals(sha(b), ModelStore(dir, listOf(pinned(a), pinned(b))).installed()?.sha256)
        assertTrue(dir.listFiles()!!.none { it.name.startsWith(".import-") })
    }
}
