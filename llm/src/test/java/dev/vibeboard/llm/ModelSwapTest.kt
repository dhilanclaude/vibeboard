// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Importing another model over the first one: identity, profile, checks on import, and the engine switching without a restart. */
class ModelSwapTest {
    private val dir = Files.createTempDirectory("vbmodels").toFile()
    private val engines = ArrayList<LlmEngine>()
    @AfterTest fun clean() { engines.forEach { it.shutdown() }; dir.deleteRecursively() }

    private fun stream(b: ByteArray): () -> InputStream = { ByteArrayInputStream(b) }
    private fun import(store: ModelStore, b: ByteArray, name: String? = "m.gguf"): InstalledModel {
        val r = store.stage(stream(b), name, b.size.toLong())
        val staged = when (r) { is ImportResult.Verified -> r.staged; is ImportResult.Unknown -> r.staged; else -> error("import gave ${r::class.simpleName}") }
        return store.install(staged)!!
    }

    private fun engine(backend: FakeBackend) = LlmEngine(backend, "", LlmEngine.Settings(threads = 1)).also { engines += it }
    private fun scoreOnce(e: LlmEngine): LlmOutcome<ScoreResult> {
        val latch = CountDownLatch(1); val out = AtomicReference<LlmOutcome<ScoreResult>>()
        e.score(ScoreRequest("hello ", listOf("world"))) { out.set(it); latch.countDown() }
        assertTrue(latch.await(10, TimeUnit.SECONDS)); return out.get()
    }

    @Test fun anotherModelHasAnotherIdentityWhateverItsFileIsCalled() {
        val store = ModelStore(File(dir, "a"))
        val a = import(store, GgufTestFile.bytes(vocab = 100, seed = 1))
        val b = import(store, GgufTestFile.bytes(vocab = 250, seed = 2))   // installed over the first: the same file path
        assertEquals(a.file.path, b.file.path)
        assertNotEquals(a.identity, b.identity)
        assertEquals(250, store.installed()!!.gguf!!.vocabSize)
        assertEquals(b.identity, store.installed()!!.identity, "read back from the info file")
        // same bytes again: the same model
        assertEquals(b.identity, import(store, GgufTestFile.bytes(vocab = 250, seed = 2)).identity)
    }

    @Test fun identityIsKeptWithTheHeaderFactsAndAnOldInfoFileStillWorks() {
        val store = ModelStore(File(dir, "b"))
        val m = import(store, GgufTestFile.bytes(vocab = 77, name = "Named"))
        assertEquals("Named", m.displayName)
        // an info file from before the header facts were kept: two lines only
        File(dir, "b/model.info").writeText(m.sha256 + "\n" + m.sizeBytes + "\n")
        val old = ModelStore.installedIn(File(dir, "b"))!!
        assertEquals(m.identity, old.identity)
        assertEquals(77, old.gguf!!.vocabSize, "read from the model file")
    }

    @Test fun unknownModelsGetTheGenericProfileAndKnownOnesTheirOwn() {
        val store = ModelStore(File(dir, "c"))
        val m = import(store, GgufTestFile.bytes())
        assertFalse(m.profile.known); assertEquals(ModelProfiles.GENERIC, m.profile); assertFalse(m.verified)
        val smol = ModelProfiles.SMOLLM2_135M_Q8_0
        assertEquals(smol, ModelProfiles.forFile("813966e2b5e5aba261f6f198849a13b815db3c77bf4e389e72aa1e0f35a0d455", 144_810_560L))
        assertEquals(ModelProfiles.LFM_350M, ModelProfiles.forFile(ModelCatalog.Q4_K_M.sha256, ModelCatalog.Q4_K_M.sizeBytes))
        assertEquals(ModelProfiles.GENERIC, ModelProfiles.forFile(smol.id, 5), "a name is not an identity")
        assertEquals(ModelProfiles.GENERIC, ModelProfiles.forFile("813966e2b5e5aba261f6f198849a13b815db3c77bf4e389e72aa1e0f35a0d455", 144_810_561L), "same hash, other size: not the file")
        // the first model's values are the ones the rule had before there was a table
        assertEquals(0.2, ModelProfiles.LFM_350M.ngramWeight); assertEquals(0.45, ModelProfiles.LFM_350M.modelWeight)
        assertTrue(smol.modelWeight > ModelProfiles.LFM_350M.modelWeight)
    }

    @Test fun importChecksTheFileAndTheRoom() {
        val store = ModelStore(File(dir, "d"))
        val text = "this is not a model, just some text".toByteArray()
        val r1 = store.stage(stream(text), "x.gguf", text.size.toLong())
        assertIs<ImportResult.NotAModel>(r1)
        assertTrue("not a GGUF" in r1.reason)
        // a big file with the wrong magic is refused at the first block, not after copying all of it
        var read = 0L
        val big = object : InputStream() {
            override fun read(): Int = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int { if (read > 50_000_000) return -1; java.util.Arrays.fill(b, off, off + len, 'x'.code.toByte()); read += len; return len }
        }
        assertIs<ImportResult.NotAModel>(store.stage({ big }, "x.gguf", 50_000_000))
        assertTrue(read < 1_000_000, "stopped after $read bytes")
        // cut short: the header is fine, the tensor is not all there
        val cut = GgufTestFile.bytes(dropDataBytes = 40)
        val r2 = store.stage(stream(cut), "cut.gguf", cut.size.toLong())
        assertIs<ImportResult.NotAModel>(r2); assertTrue("cut short" in r2.reason)
        // no room: nothing is copied
        val tight = ModelStore(File(dir, "e"), freeSpace = { 10L shl 20 })
        val good = GgufTestFile.bytes()
        val r3 = tight.stage(stream(good), "m.gguf", 100L shl 20)
        assertIs<ImportResult.NoSpace>(r3); assertTrue("Not enough free space" in r3.reason, r3.reason)
        assertTrue(File(dir, "e").list()!!.none { it.startsWith(".import-") })
        // and nothing was installed by the failures
        assertNull(store.installed())
    }

    @Test fun theEngineSwitchesToTheOtherModelAtTheSamePathWithoutARestart() {
        val store = ModelStore(File(dir, "f"))
        val backend = FakeBackend()
        val e = engine(backend)
        val seen = ArrayList<Int>()
        e.modelListener = LlmEngine.ModelListener { seen += it }
        val a = import(store, GgufTestFile.bytes(vocab = 100, seed = 1))
        e.setModel(a.file.path, false, a.identity, a.profile.priming)
        val g1 = e.generation
        assertIs<LlmOutcome.Done<*>>(scoreOnce(e))
        assertEquals(1, backend.loadCount.get())
        // the same model again (the screen calling modelChanged after nothing changed): nothing happens
        e.setModel(a.file.path, false, a.identity, a.profile.priming)
        assertEquals(g1, e.generation); assertIs<LlmOutcome.Done<*>>(scoreOnce(e)); assertEquals(1, backend.loadCount.get())
        // another model imported over it
        val b = import(store, GgufTestFile.bytes(vocab = 250, seed = 2))
        assertEquals(a.file.path, b.file.path)
        e.setModel(b.file.path, false, b.identity, b.profile.priming)
        assertNotEquals(g1, e.generation)
        assertEquals(listOf(g1, e.generation), seen, "the listener heard of the first model and of the second")
        assertIs<LlmOutcome.Done<*>>(scoreOnce(e))
        assertEquals(2, backend.loadCount.get(), "the model was loaded again")
        assertEquals(1, backend.unloadCount.get(), "and the old one unloaded first")
        // removal
        e.setModel(null)
        assertEquals(3, seen.size)
        assertIs<LlmOutcome.NoModel>(scoreOnce(e))
    }

    @Test fun waitingRequestsForTheOldModelAreAnsweredSuperseded() {
        val backend = FakeBackend(stepDelayMs = 60)
        val e = engine(backend)
        val f = File(dir, "p.gguf").also { it.writeText("x") }
        e.setModel(f.path, true, "one")
        val results = ArrayList<LlmOutcome<ScoreResult>>(); val latch = CountDownLatch(2)
        e.score(ScoreRequest("a ", listOf("x"))) { synchronized(results) { results += it }; latch.countDown() }   // runs (slowly)
        Thread.sleep(40)
        e.scoreLow(ScoreRequest("b ", listOf("y"))) { synchronized(results) { results += it }; latch.countDown() }
        e.predict("c ", 3, { emptyList() }) { _ -> }   // waits behind the running job
        e.setModel(f.path, true, "two")
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        synchronized(results) { assertEquals(2, results.size); assertTrue(results.any { it is LlmOutcome.Superseded }, "the low-priority request of the old model is answered superseded") }
    }

    @Test fun theProfilesPrimingTextReachesTheBackendOnlyWhenItIsNotTheDefault() {
        val f = File(dir, "q.gguf").also { it.writeText("x") }
        val backend = FakeBackend(); val e = engine(backend)
        e.setModel(f.path, true, "one", ModelProfiles.DEFAULT_PRIMING)
        assertIs<LlmOutcome.Done<*>>(scoreOnce(e)); assertTrue(backend.primings.isEmpty())
        e.setModel(f.path, true, "two", "Another text:\n\n")
        assertIs<LlmOutcome.Done<*>>(scoreOnce(e)); assertEquals(listOf("Another text:\n\n"), backend.primings.toList())
        // a priming that cannot be evaluated: the model is unavailable, with the reason, and is unloaded
        backend.primingError = "priming evaluation failed"
        e.setModel(f.path, true, "three", "Third:\n\n")
        assertIs<LlmOutcome.Failed>(scoreOnce(e))
        assertEquals(LlmEngine.State.Unavailable, e.state)
    }
}
