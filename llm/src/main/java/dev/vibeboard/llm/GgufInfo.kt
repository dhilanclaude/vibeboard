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
    /** general.file_type (the quantisation), null if absent */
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

        /** bytes of [n] elements of ggml type [type], null for a type this table does not know */
        internal fun tensorBytes(type: Int, n: Long): Long? {
            // (type size in bytes, elements per block)
            val (size, block) = when (type) {
                0 -> 4 to 1; 1 -> 2 to 1; 2 -> 18 to 32; 3 -> 20 to 32; 6 -> 22 to 32; 7 -> 24 to 32; 8 -> 34 to 32; 9 -> 36 to 32
                10 -> 84 to 256; 11 -> 110 to 256; 12 -> 144 to 256; 13 -> 176 to 256; 14 -> 210 to 256; 15 -> 292 to 256
                24 -> 1 to 1; 25 -> 2 to 1; 26 -> 4 to 1; 27 -> 8 to 1; 28 -> 8 to 1; 30 -> 2 to 1
                else -> return null
            }
            if (n % block != 0L) return null
            return n / block * size
        }
    }
}

sealed class GgufRead {
    class Ok(val info: GgufInfo) : GgufRead()
    class Bad(val reason: String) : GgufRead()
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

    private class Bad(val why: String) : Exception()
    private fun bad(why: String): Nothing = throw Bad(why)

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
    private fun value(type: Int, wantString: Boolean, depth: Int = 0): Any? = when (type) {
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
                8 -> { var i = 0L; while (i < count) { val n = u64(); if (n < 0 || n > MAX_STRING || pos + n > fileSize) bad("The file header is damaged (a text of $n bytes)."); skip(n); i++ } }
                else -> bad("The file header is damaged (list type $et).")
            }
            count
        }
        else -> bad("The file header is damaged (value type $type).")
    }

    fun read(): GgufRead = try { readInfo() } catch (e: Bad) { GgufRead.Bad(e.why) }

    private fun readInfo(): GgufRead {
        fill(4)
        if (String(b8, 0, 4, Charsets.US_ASCII) != "GGUF") return GgufRead.Bad("This is not a GGUF model file.")
        val version = u32().toInt()
        if (version < 2 || version > 3) return GgufRead.Bad("This GGUF file has version $version; versions 2 and 3 can be used.")
        val tensors = u64(); val kvs = u64()
        if (tensors <= 0 || tensors > MAX_TENSORS) bad("The file header is damaged ($tensors tensors).")
        if (kvs < 0 || kvs > MAX_KV) bad("The file header is damaged ($kvs entries).")
        var arch = ""; var name: String? = null; var vocab = -1L; var fileType: Int? = null; var alignment = 32L
        val ctxLengths = HashMap<String, Long>()
        for (i in 0 until kvs) {
            val key = string(120)
            val type = u32().toInt()
            when {
                key == "general.architecture" && type == 8 -> arch = value(8, true) as String
                key == "general.name" && type == 8 -> name = (value(8, true) as String).replace(Regex("[\\r\\n\\t]+"), " ").trim().take(80).ifEmpty { null }
                key == "tokenizer.ggml.tokens" && type == 9 -> vocab = value(9, false) as Long
                key == "general.file_type" && (type == 4 || type == 5) -> fileType = (value(type, false) as Long).toInt()
                key == "general.alignment" && (type == 4 || type == 5) -> alignment = (value(type, false) as Long).coerceIn(1, 1 shl 20)
                key.endsWith(".context_length") && (type == 4 || type == 10) -> ctxLengths[key] = value(type, false) as Long
                else -> value(type, false)
            }
        }
        if (arch.isEmpty()) return GgufRead.Bad("This GGUF file does not say which kind of model it holds.")
        if (vocab < 1) return GgufRead.Bad("This GGUF file has no vocabulary (it is not a text model that can be used here).")
        var dataEnd = 0L
        var unknownType = false
        for (i in 0 until tensors) {
            string(0)
            val dims = u32().toInt()
            if (dims < 1 || dims > 8) bad("The file header is damaged (a tensor with $dims dimensions).")
            var n = 1L
            for (d in 0 until dims) { val x = u64(); if (x < 0 || x > (1L shl 40)) bad("The file header is damaged (a tensor dimension of $x)."); if (x != 0L && n > Long.MAX_VALUE / x) bad("The file header is damaged (a tensor too large)."); n *= x }
            val type = u32().toInt(); val offset = u64()
            if (offset < 0) bad("The file header is damaged (a tensor offset of $offset).")
            val bytes = GgufInfo.tensorBytes(type, n)
            if (bytes == null) unknownType = true else dataEnd = maxOf(dataEnd, offset + bytes)
        }
        val dataStart = (pos + alignment - 1) / alignment * alignment
        if (!unknownType && dataStart + dataEnd > fileSize)
            return GgufRead.Bad("The file is cut short: its tensors need ${(dataStart + dataEnd) / 1048576} MB but it holds ${fileSize / 1048576} MB.")
        val ctx = ctxLengths["$arch.context_length"]
        return GgufRead.Ok(GgufInfo(version, arch.take(40), name, vocab.toInt().coerceAtLeast(1), fileType, tensors, ctx))
    }

    private companion object {
        const val MAX_STRING = 1L shl 24
        const val MAX_ARRAY = 20_000_000L
        const val MAX_TENSORS = 200_000L
        const val MAX_KV = 100_000L
    }
}
