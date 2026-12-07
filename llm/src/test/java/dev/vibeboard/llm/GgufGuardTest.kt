// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Header values that make the model engine abort the whole process at load (assertions, not errors): a tensor with a dimension of 0 or an element count
 * that overflows the way ggml computes it, two vocabulary entries with the same text, impossible layer or expert counts. The files are synthetic.
 */
class GgufGuardTest {
    private val files = ArrayList<File>()
    private fun tmp(bytes: ByteArray): File = File.createTempFile("ggufg", ".gguf").also { it.writeBytes(bytes); files += it }
    @AfterTest fun clean() { files.forEach { it.delete(); File(it.path + LlmEngine.LOAD_MARKER).delete() } }

    private fun ByteArrayOutputStream.u32(v: Long) { for (i in 0 until 4) write(((v shr (8 * i)) and 0xff).toInt()) }
    private fun ByteArrayOutputStream.u64(v: Long) { for (i in 0 until 8) write(((v shr (8 * i)) and 0xff).toInt()) }
    private fun ByteArrayOutputStream.str(b: ByteArray) { u64(b.size.toLong()); write(b) }
    private fun ByteArrayOutputStream.str(s: String) = str(s.toByteArray())

    private fun tok(vararg s: String) = s.map { it.toByteArray() }

    /** a model file: the given tokens, one F32 tensor per entry of [tensors] (its dimensions; the data is written when the element count is small) */
    private fun gguf(
        tokens: List<ByteArray> = tok("a", "b", "c"),
        tensors: List<List<Long>> = listOf(listOf(4L)),
        u32s: Map<String, Long> = emptyMap(),
        arch: String = "llama",
        tokenizerModel: String? = null,
    ): ByteArray {
        val body = ByteArrayOutputStream()
        var kv = 0L
        body.str("general.architecture"); body.u32(8); body.str(arch); kv++
        if (tokenizerModel != null) { body.str("tokenizer.ggml.model"); body.u32(8); body.str(tokenizerModel); kv++ }
        body.str("tokenizer.ggml.tokens"); body.u32(9); body.u32(8); body.u64(tokens.size.toLong()); tokens.forEach { body.str(it) }; kv++
        for ((k, v) in u32s) { body.str(k); body.u32(4); body.u32(v); kv++ }
        val o = ByteArrayOutputStream()
        o.write("GGUF".toByteArray()); o.u32(3); o.u64(tensors.size.toLong()); o.u64(kv); o.write(body.toByteArray())
        var offset = 0L
        val sizes = ArrayList<Long>()
        for ((i, dims) in tensors.withIndex()) {
            o.str("w$i"); o.u32(dims.size.toLong()); dims.forEach { o.u64(it) }; o.u32(0); o.u64(offset)
            val n = dims.fold(1L) { a, d -> if (a > 1_000_000L || d > 1_000_000L) Long.MAX_VALUE / 8 else a * d }
            val bytes = if (n > 1_000_000L) 0L else (n * 4 + 31) / 32 * 32
            sizes.add(n * 4)
            offset += bytes
        }
        while (o.size() % 32 != 0) o.write(0)
        for (s in sizes) if (s <= 4_000_000L) { o.write(ByteArray(s.toInt())); while (o.size() % 32 != 0) o.write(0) }
        return o.toByteArray()
    }

    private fun ok(b: ByteArray) = assertIs<GgufRead.Ok>(GgufInfo.read(tmp(b)))
    private fun bad(b: ByteArray, what: String): String { val r = GgufInfo.read(tmp(b)); assertIs<GgufRead.Bad>(r, what); return r.reason }

    @Test fun aTensorWithADimensionOfZeroIsRefused() {
        // ggml skips the zero when it multiplies the dimensions, so 4278190080 x 4244635648 overflows and the engine aborts
        bad(gguf(tensors = listOf(listOf(4278190080L, 0L, 0L, 4244635648L))), "zeros in the middle")
        bad(gguf(tensors = listOf(listOf(0L))), "an empty tensor")
        bad(gguf(tensors = listOf(listOf(8L, 0L))), "an empty matrix")
        bad(gguf(tensors = listOf(listOf(4L), listOf(4L, 3L, 0L))), "the second tensor")
    }

    @Test fun anElementCountThatOverflowsTheWayGgmlComputesItIsRefused() {
        // (2^31-1) * (2^31+1) * 2 = 2^63 - 2: the format's own check lets it pass, ggml's assertion needs INT64_MAX / 2 > count and aborts
        bad(gguf(tensors = listOf(listOf(2147483647L, 2147483649L, 2L))), "exactly at the limit")
        bad(gguf(tensors = listOf(listOf(1L shl 40, 1L shl 40))), "far over")
        bad(gguf(tensors = listOf(listOf(1L shl 40, 1L shl 30, 1L shl 30, 1L shl 40))), "four large dimensions")
        bad(gguf(tensors = listOf(listOf(1L, 1L shl 40, 1L shl 40, 1L shl 20))), "a leading 1")
    }

    @Test fun moreThanFourDimensionsAreRefused() {
        bad(gguf(tensors = listOf(listOf(2L, 2L, 2L, 2L, 2L))), "five dimensions")
    }

    @Test fun ordinaryTensorsStillPass() {
        ok(gguf(tensors = listOf(listOf(4L))))
        ok(gguf(tensors = listOf(listOf(4L, 8L), listOf(3L, 2L, 2L, 2L), listOf(5L, 1L, 1L, 1L))))
    }

    @Test fun twoVocabularyEntriesWithTheSameTextAreRefused() {
        assertTrue("twice" in bad(gguf(tokens = tok("a", "b", "a")), "a repeated token"))
        bad(gguf(tokens = tok("x", "a", "b", "c", "d", "e", "x")), "first and last")
        ok(gguf(tokens = tok("a", "b", "c", "A", "ab", "a b")))
    }

    @Test fun theTextsAreComparedTheWayTheEngineReadsThem() {
        // the engine reads a text up to its first zero byte, and turns an empty one into [EMPTY_<index>]
        bad(gguf(tokens = listOf("ab\u0000c".toByteArray(), "ab\u0000d".toByteArray())), "texts that differ after a zero byte")
        bad(gguf(tokens = listOf("ab".toByteArray(), "ab\u0000x".toByteArray())), "a text and the same with a zero byte after it")
        bad(gguf(tokens = tok("", "[EMPTY_0]")), "an empty text named like the stand-in of the first")
        ok(gguf(tokens = tok("", "", "[EMPTY_7]")), )
        bad(gguf(tokens = listOf(byteArrayOf(0xC3.toByte()), byteArrayOf(0xC3.toByte()))), "the same bytes that are not UTF-8")
        ok(gguf(tokens = listOf(byteArrayOf(0xC3.toByte()), byteArrayOf(0xC3.toByte(), 0xA9.toByte()), byteArrayOf(0xC3.toByte(), 0x28))))
        ok(gguf(tokens = tok("a", "a"), tokenizerModel = "none"))   // no vocabulary type: the engine does not build the table
    }

    @Test fun aLargeVocabularyIsCheckedQuickly() {
        val n = 260_000
        val toks = ArrayList<ByteArray>(n + 1)
        for (i in 0 until n) toks.add("tok${i * 7919L}".toByteArray())
        val f = tmp(gguf(tokens = toks))
        val t0 = System.nanoTime()
        assertIs<GgufRead.Ok>(GgufInfo.read(f))
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertTrue(ms < 3000, "$ms ms for 260000 tokens")   // on a phone the target is about 200 ms; this bound only catches something quadratic
        toks.add(toks[n - 3])
        assertIs<GgufRead.Bad>(GgufInfo.read(tmp(gguf(tokens = toks))), "a repeat 3 from the end of 260,000")
    }

    @Test fun impossibleLayerAndExpertCountsAreRefused() {
        fun h(vararg kv: Pair<String, Long>) = gguf(u32s = mapOf(*kv))
        ok(h("llama.block_count" to 12L))
        bad(h("llama.block_count" to 0L), "no layers")
        bad(h("llama.block_count" to 513L), "too many layers")
        bad(h("llama.block_count" to 4L, "llama.nextn_predict_layers" to 5L), "more next-n layers than layers")
        ok(h("llama.block_count" to 12L, "llama.expert_count" to 8L, "llama.expert_used_count" to 2L))
        bad(h("llama.block_count" to 12L, "llama.expert_count" to 4L, "llama.expert_used_count" to 8L), "more experts used than there are")
        bad(h("llama.block_count" to 12L, "llama.expert_count" to 4L), "experts without a number used")
        bad(h("llama.block_count" to 12L, "llama.expert_count" to 2048L, "llama.expert_used_count" to 2L), "too many experts")
        bad(h("llama.block_count" to 12L, "llama.expert_used_count" to 2L), "experts used without experts")
        bad(h("llama.block_count" to 12L, "llama.expert_count" to 8L, "llama.expert_used_count" to 2L, "llama.expert_group_count" to 3L, "llama.expert_group_used_count" to 1L), "groups that do not divide the experts")
        ok(h("llama.block_count" to 12L, "llama.expert_count" to 8L, "llama.expert_used_count" to 2L, "llama.expert_group_count" to 4L, "llama.expert_group_used_count" to 2L))
        bad(h("llama.block_count" to 12L, "llama.expert_count" to 8L, "llama.expert_used_count" to 2L, "llama.expert_group_count" to 4L), "groups without groups used")
    }

    private fun LlmEngine.scoreAndWait(): LlmOutcome<ScoreResult> {
        val latch = CountDownLatch(1)
        val ref = AtomicReference<LlmOutcome<ScoreResult>>()
        score(ScoreRequest("hello", listOf("a"), 1)) { ref.set(it); latch.countDown() }
        assertTrue(latch.await(5, TimeUnit.SECONDS), "no outcome")
        return ref.get()
    }

    @Test fun aModelInstalledEarlierWithSuchAHeaderIsNotHandedToTheNativeLoader() {
        // an older build kept such a file after "use anyway"; the load must refuse it before the backend sees it
        for ((what, bytes) in listOf("zero dimension" to gguf(tensors = listOf(listOf(4278190080L, 0L, 0L, 4244635648L))), "repeated token" to gguf(tokens = tok("a", "b", "a")))) {
            val f = tmp(bytes)
            val b = FakeBackend()
            val e = LlmEngine(b, "", LlmEngine.Settings())
            try {
                e.setModel(f.path, pinned = false)
                assertIs<LlmOutcome.Failed>(e.scoreAndWait(), what)
                assertEquals(0, b.loadCount.get(), "$what: the backend must not be asked to load it")
            } finally { e.shutdown() }
        }
        val f = tmp(gguf())
        val b = FakeBackend()
        val e = LlmEngine(b, "", LlmEngine.Settings())
        try { e.setModel(f.path, pinned = false); e.scoreAndWait(); assertEquals(1, b.loadCount.get(), "a sound file loads") } finally { e.shutdown() }
    }

    @Test fun onlyTheFilesThatAbortTheEngineCountAsACrashRisk() {
        assertTrue(GgufInfo.crashRisk(tmp(gguf(tokens = tok("a", "a")))) != null)
        assertTrue(GgufInfo.crashRisk(tmp(gguf(tensors = listOf(listOf(4L, 0L))))) != null)
        assertEquals(null, GgufInfo.crashRisk(tmp(gguf())), "a sound file")
        assertEquals(null, GgufInfo.crashRisk(tmp("not a model".toByteArray())), "not a GGUF: the loader reports that itself")
        assertEquals(null, GgufInfo.crashRisk(tmp(gguf().copyOf(80))), "cut short: the loader reports that itself")
        assertEquals(null, GgufInfo.crashRisk(File("/nonexistent/vb-model.gguf")))
        assertTrue((GgufInfo.read(tmp(gguf(tokens = tok("a", "a")))) as GgufRead.Bad).crashes)
    }
}
