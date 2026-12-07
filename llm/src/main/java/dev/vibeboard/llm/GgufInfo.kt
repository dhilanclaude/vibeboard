// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/** What the header of a GGUF file says about the model (no tensor data is read). */
data class GgufInfo(
    val version: Int,
    val architecture: String,
    /** general.name, cut to 80 characters and one line; null if the file has none */
    val name: String?,
    /** number of entries of tokenizer.ggml.tokens */
    val vocabSize: Int,
    /** general.file_type (the quantization), null if absent */
    val fileType: Int?,
    val tensorCount: Long,
    val contextLength: Long?,
) {
    companion object {
        /**
         * Reads and checks the header of [file]: magic, version 2 or 3, the key/value block and the tensor table. A file that
         * is cut short, has an impossible table, no architecture or no tokenizer vocabulary is [GgufRead.Bad] with a reason
         * for the user (no file content in it); where the tensor types are known, the end of the last tensor must lie inside
         * the file.
         */
        fun read(file: File): GgufRead = try {
            FileInputStream(file).use { GgufReader(BufferedInputStream(it, 1 shl 16), file.length()).read() }
        } catch (_: EOFException) {
            GgufRead.Bad("The file ends in the middle of its header: it is cut short.")
        } catch (e: IOException) {
            GgufRead.Bad("The file cannot be read (" + (e.message?.take(60) ?: "read error") + ").")
        }

        /**
         * The reason the file at [file] must not be handed to the native loader, or null. Only the files that would abort the process
         * count (see [GgufRead.Bad.crashes]); a file that is not a GGUF, is cut short or cannot be read is left to the loader, which
         * reports those as errors. Used at load for a model that was installed by an older build, which never ran these checks.
         */
        fun crashRisk(file: File): String? = (try { read(file) } catch (_: Throwable) { null } as? GgufRead.Bad)?.takeIf { it.crashes }?.reason

        /** bytes of [n] elements of ggml type [type], null for a type this table does not know; Long.MAX_VALUE if the size does not fit */
        internal fun tensorBytes(type: Int, n: Long): Long? {
            // (type size in bytes, elements per block)
            val (size, block) = when (type) {
                0 -> 4 to 1; 1 -> 2 to 1; 2 -> 18 to 32; 3 -> 20 to 32; 6 -> 22 to 32; 7 -> 24 to 32; 8 -> 34 to 32; 9 -> 36 to 32
                10 -> 84 to 256; 11 -> 110 to 256; 12 -> 144 to 256; 13 -> 176 to 256; 14 -> 210 to 256; 15 -> 292 to 256
                24 -> 1 to 1; 25 -> 2 to 1; 26 -> 4 to 1; 27 -> 8 to 1; 28 -> 8 to 1; 30 -> 2 to 1
                else -> return null
            }
            if (n % block != 0L) return null
            val blocks = n / block
            return if (blocks > Long.MAX_VALUE / size) Long.MAX_VALUE else blocks * size
        }
    }
}

sealed class GgufRead {
    class Ok(val info: GgufInfo) : GgufRead()
    /**
     * [crashes]: the file is well formed as far as the format goes but would make the model engine abort the whole process at load
     * (an assertion, not an error it can report); such a file must never reach the native load, whichever way it got installed.
     */
    class Bad(val reason: String, val crashes: Boolean = false) : GgufRead()
}

private class GgufReader(private val input: InputStream, private val fileSize: Long) {
    private var pos = 0L
    private val b8 = ByteArray(8)

    private fun fill(n: Int) {
        var got = 0
        while (got < n) {
            val r = input.read(b8, got, n - got)
            if (r < 0) throw EOFException()
            got += r
        }
        pos += n
    }

    private fun u8(): Int { fill(1); return b8[0].toInt() and 0xff }
    private fun u32(): Long { fill(4); return (b8[0].toLong() and 0xff) or ((b8[1].toLong() and 0xff) shl 8) or ((b8[2].toLong() and 0xff) shl 16) or ((b8[3].toLong() and 0xff) shl 24) }
    private fun u64(): Long { fill(8); var v = 0L; for (i in 7 downTo 0) v = (v shl 8) or (b8[i].toLong() and 0xff); return v }

    private fun skip(n: Long) {
        var left = n
        while (left > 0) {
            val s = input.skip(left)
            if (s > 0) { left -= s; continue }
            if (input.read() < 0) throw EOFException()
            left--
        }
        pos += n
    }

    private class Bad(val why: String, val crash: Boolean) : Exception()
    private fun bad(why: String, crash: Boolean = false): Nothing = throw Bad(why, crash)
    private val chunk = ByteArray(8192)
    /** two tokens of tokenizer.ggml.tokens with the same text (as the engine reads them) were seen */
    private var duplicateToken = false

    private fun readInto(buf: ByteArray, k: Int) {
        var got = 0
        while (got < k) { val r = input.read(buf, got, k - got); if (r < 0) throw EOFException(); got += r }
        pos += k
    }

    private fun mix(x0: Long): Long {
        var x = x0
        x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
        x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
        return x xor (x ushr 31)
    }

    /**
     * The token list: reads the [count] strings and notes whether two of them are the same text, the way the engine reads them: a text ends at its
     * first zero byte, and an empty text becomes "[EMPTY_<index>]". The engine aborts the process on such a list. The texts are compared by a
     * 64-bit hash in a table of 8 bytes per slot, 2 to 4 slots per token (4 MB for 260,000 tokens); a chance equality of two different texts is about 1 in 10^9.
     */
    private fun scanTokens(count: Long) {
        if (count > MAX_TOKENS) bad("The file header is damaged (a vocabulary of $count entries).")
        if (count * 8 > fileSize - pos) bad("The file header is damaged (a list of $count entries).")
        var cap = 16
        while (cap < count * 2) cap = cap shl 1
        val table = LongArray(cap)
        val mask = cap - 1
        var i = 0L
        while (i < count) {
            val n = u64()
            if (n < 0 || n > MAX_STRING || pos + n > fileSize) bad("The file header is damaged (a text of $n bytes).")
            var h = FNV_BASIS
            var len = 0
            var ended = false
            var left = n
            while (left > 0) {
                val k = minOf(left, chunk.size.toLong()).toInt()
                readInto(chunk, k)
                left -= k
                if (!ended) for (j in 0 until k) {
                    val b = chunk[j].toInt() and 0xff
                    if (b == 0) { ended = true; break }
                    h = (h xor b.toLong()) * FNV_PRIME; len++
                }
            }
            if (len == 0) for (c in "[EMPTY_$i]") h = (h xor c.code.toLong()) * FNV_PRIME
            h = mix(h); if (h == 0L) h = 1L
            var slot = (h xor (h ushr 32)).toInt() and mask
            while (true) {
                val t = table[slot]
                if (t == 0L) { table[slot] = h; break }
                if (t == h) { duplicateToken = true; break }
                slot = (slot + 1) and mask
            }
            i++
        }
    }

    /** a string: u64 length, bytes; at most [keep] bytes are returned (the rest is skipped) */
    private fun string(keep: Int): String {
        val n = u64()
        if (n < 0 || n > MAX_STRING || pos + n > fileSize) bad("The file header is damaged (a text of $n bytes).")
        val k = minOf(n, keep.toLong()).toInt()
        val bytes = ByteArray(k)
        var got = 0
        while (got < k) { val r = input.read(bytes, got, k - got); if (r < 0) throw EOFException(); got += r }
        pos += k
        if (n > k) skip(n - k)
        return String(bytes, Charsets.UTF_8)
    }

    /** a value of [type]; numbers are returned as Long (floats and bools as 0), strings as null (skipped) unless [wantString] */
    private fun value(type: Int, wantString: Boolean, depth: Int = 0, tokens: Boolean = false): Any? = when (type) {
        0, 1, 7 -> u8().toLong()
        2, 3 -> { fill(2); 0L }
        4, 5 -> u32()
        6 -> { fill(4); 0L }
        10, 11 -> u64()
        12 -> { fill(8); 0L }
        8 -> if (wantString) string(200) else { string(0); null }
        9 -> {
            if (depth > 0) bad("The file header is damaged (nested lists).")
            val et = u32().toInt(); val count = u64()
            if (count < 0 || count > MAX_ARRAY) bad("The file header is damaged (a list of $count entries).")
            when (et) {
                0, 1, 7 -> skip(count)
                2, 3 -> skip(count * 2)
                4, 5, 6 -> skip(count * 4)
                10, 11, 12 -> skip(count * 8)
                8 -> if (tokens) scanTokens(count) else { var i = 0L; while (i < count) { val n = u64(); if (n < 0 || n > MAX_STRING || pos + n > fileSize) bad("The file header is damaged (a text of $n bytes)."); skip(n); i++ } }
                else -> bad("The file header is damaged (list type $et).")
            }
            count
        }
        else -> bad("The file header is damaged (value type $type).")
    }

    fun read(): GgufRead = try { readInfo() } catch (e: Bad) { GgufRead.Bad(e.why, e.crash) }

    private fun readInfo(): GgufRead {
        fill(4)
        if (String(b8, 0, 4, Charsets.US_ASCII) != "GGUF") return GgufRead.Bad("This is not a GGUF model file.")
        val version = u32().toInt()
        if (version < 2 || version > 3) return GgufRead.Bad("This GGUF file has version $version; versions 2 and 3 can be used.")
        val tensors = u64(); val kvs = u64()
        if (tensors <= 0 || tensors > MAX_TENSORS) bad("The file header is damaged ($tensors tensors).")
        if (kvs < 0 || kvs > MAX_KV) bad("The file header is damaged ($kvs entries).")
        var arch = ""; var name: String? = null; var vocab = -1L; var fileType: Int? = null; var alignment = 32L
        var tokenizerModel = ""
        val ctxLengths = HashMap<String, Long>()
        val hparams = HashMap<String, Long>()       // the u32 values the engine checks with assertions (see [hparamProblem]), by full key
        val hparamsOther = HashSet<String>()        // the same keys with another type (an array, a signed number): not judged here
        for (i in 0 until kvs) {
            val key = string(120)
            val type = u32().toInt()
            when {
                key == "general.architecture" && type == 8 -> arch = value(8, true) as String
                key == "general.name" && type == 8 -> name = (value(8, true) as String).replace(Regex("[\\r\\n\\t]+"), " ").trim().take(80).ifEmpty { null }
                key == "tokenizer.ggml.model" && type == 8 -> tokenizerModel = value(8, true) as String
                key == "tokenizer.ggml.tokens" && type == 9 -> vocab = value(9, false, tokens = true) as Long
                key == "general.file_type" && (type == 4 || type == 5) -> fileType = (value(type, false) as Long).toInt()
                key == "general.alignment" && (type == 4 || type == 5) -> alignment = (value(type, false) as Long).coerceIn(1, 1 shl 20)
                key.endsWith(".context_length") && (type == 4 || type == 10) -> ctxLengths[key] = value(type, false) as Long
                HPARAM_SUFFIXES.any { key.endsWith(it) } -> if (type == 4) hparams[key] = value(4, false) as Long else { hparamsOther.add(key); value(type, false) }
                else -> value(type, false)
            }
        }
        if (arch.isEmpty()) return GgufRead.Bad("This GGUF file does not say which kind of model it holds.")
        if (vocab < 1) return GgufRead.Bad("This GGUF file has no vocabulary (it is not a text model that can be used here).")
        if (duplicateToken && tokenizerModel != "no_vocab" && tokenizerModel != "none")
            return GgufRead.Bad("This model file lists the same word twice in its vocabulary; the model engine cannot load such a file.", true)
        hparamProblem(arch, hparams, hparamsOther)?.let { return GgufRead.Bad(it, true) }
        var dataEnd = 0L
        var unknownType = false
        for (i in 0 until tensors) {
            string(0)
            val dims = u32().toInt()
            // the engine's tensor limit is 4 dimensions (ggml's GGML_MAX_DIMS)
            if (dims < 1 || dims > 4) bad("The file header is damaged (a tensor with $dims dimensions).")
            // the element count as ggml's ggml_new_tensor_impl computes it, which is stricter than the format's own check: it starts with the first
            // dimension, skips the dimensions 0 and 1, and aborts the process unless INT64_MAX / ne[i] > count (an equal result aborts too).
            // The format's check lets pass a 0 in the middle (4278190080 x 0 x 0 x 4244635648) and the exact limit; a tensor with no elements is never valid in a text model.
            var n = 1L
            for (d in 0 until dims) {
                val x = u64()
                if (x < 0 || x > (1L shl 40)) bad("The file header is damaged (a tensor dimension of $x).")
                if (x == 0L) bad("The file header is damaged (a tensor with a dimension of 0).", true)
                if (d == 0) n = x
                else if (x > 1) {
                    if (Long.MAX_VALUE / x <= n) bad("The file header is damaged (a tensor too large).", true)
                    n *= x
                }
            }
            val type = u32().toInt(); val offset = u64()
            if (offset < 0) bad("The file header is damaged (a tensor offset of $offset).")
            val bytes = GgufInfo.tensorBytes(type, n)
            if (bytes == null) unknownType = true else dataEnd = maxOf(dataEnd, if (bytes > Long.MAX_VALUE - offset) Long.MAX_VALUE else offset + bytes)
        }
        val dataStart = (pos + alignment - 1) / alignment * alignment
        if (!unknownType && dataEnd > fileSize - dataStart)
            return GgufRead.Bad("The file is cut short: its tensors need ${if (dataEnd == Long.MAX_VALUE) "more than the format allows" else "${(dataStart + dataEnd) / 1048576} MB"} but it holds ${fileSize / 1048576} MB.")
        val ctx = ctxLengths["$arch.context_length"]
        return GgufRead.Ok(GgufInfo(version, arch.take(40), name, vocab.toInt().coerceAtLeast(1), fileType, tensors, ctx))
    }

    private companion object {
        const val MAX_STRING = 1L shl 24
        const val MAX_ARRAY = 20_000_000L
        const val MAX_TENSORS = 200_000L
        const val MAX_KV = 100_000L
        const val MAX_TOKENS = 1L shl 20
        const val FNV_BASIS = -0x340d631b7bddcddbL
        const val FNV_PRIME = 0x100000001b3L
        const val MAX_LAYERS = 512L      // LLAMA_MAX_LAYERS
        const val MAX_EXPERTS = 1024L    // LLAMA_MAX_EXPERTS
        val HPARAM_SUFFIXES = listOf(".block_count", ".nextn_predict_layers", ".expert_count", ".expert_used_count", ".expert_group_count", ".expert_group_used_count")

        /**
         * The model engine checks these values of the header with assertions (llama_model::load_hparams), so that a wrong one aborts the process
         * instead of failing the load: block count 1..512, next-n layers at most the block count, experts at most 1024, experts used at most the
         * experts and at least 1 when there are experts, expert groups below the experts and dividing them, groups used in 1 until groups.
         * Only a plain number is judged (an array of per-layer values is not). The Hunyuan models reset their expert values and are not judged; neither is clip.
         */
        fun hparamProblem(arch: String, v: Map<String, Long>, other: Set<String>): String? {
            if (arch == "clip") return null
            fun get(s: String): Long? = v["$arch.$s"]
            fun odd(s: String) = "$arch.$s" in other
            fun bad(what: String) = "This model file has an impossible value in its header ($what); the model engine cannot load such a file."
            val layers = get("block_count")
            if (layers != null && (layers < 1 || layers > MAX_LAYERS)) return bad("$layers layers")
            val nextn = get("nextn_predict_layers")
            if (layers != null && nextn != null && nextn > layers) return bad("$nextn extra layers of $layers")
            if (arch.startsWith("hunyuan") || odd("expert_count") || odd("expert_used_count") || odd("expert_group_count") || odd("expert_group_used_count")) return null
            val experts = get("expert_count") ?: 0L
            val used = get("expert_used_count") ?: 0L
            val groups = get("expert_group_count") ?: 0L
            val groupsUsed = get("expert_group_used_count") ?: 0L
            if (experts > MAX_EXPERTS) return bad("$experts experts")
            if (used > experts) return bad("$used experts used of $experts")
            if (experts > 0) {
                if (used == 0L) return bad("experts without a number used")
                if (groups >= experts) return bad("$groups expert groups of $experts experts")
                if (groups > 1 && (experts % groups != 0L || groupsUsed <= 0 || groupsUsed >= groups)) return bad("expert groups")
            } else if (groups != 0L) return bad("expert groups without experts")
            return null
        }
    }
}
