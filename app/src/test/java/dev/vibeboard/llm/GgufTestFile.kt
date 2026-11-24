// SPDX-License-Identifier: GPL-3.0-only
// (a copy of the one in the :llm tests, which the app tests cannot see)
package dev.vibeboard.llm

import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Writes small GGUF files for tests: a header with the key/value pairs a model has (architecture, name, a token list of [vocab] entries, file type) and
 * a tensor table with one F32 tensor of [tensorElements] elements, followed by its data. Two files with different [vocab] are two "models with different vocabularies".
 */
object GgufTestFile {
    private fun ByteArrayOutputStream.u32(v: Long) { for (i in 0 until 4) write(((v shr (8 * i)) and 0xff).toInt()) }
    private fun ByteArrayOutputStream.u64(v: Long) { for (i in 0 until 8) write(((v shr (8 * i)) and 0xff).toInt()) }
    private fun ByteArrayOutputStream.str(s: String) { val b = s.toByteArray(); u64(b.size.toLong()); write(b) }
    private fun ByteArrayOutputStream.kvString(key: String, v: String) { str(key); u32(8); str(v) }
    private fun ByteArrayOutputStream.kvU32(key: String, v: Long) { str(key); u32(4); u32(v) }

    fun bytes(
        vocab: Int = 100,
        arch: String? = "llama",
        name: String? = "Test model",
        version: Int = 3,
        tensorElements: Long = 64,
        withTokens: Boolean = true,
        dropDataBytes: Int = 0,
        seed: Int = 0,
    ): ByteArray {
        val o = ByteArrayOutputStream()
        o.write("GGUF".toByteArray()); o.u32(version.toLong()); o.u64(1)
        var kv = 0L
        val body = ByteArrayOutputStream()
        if (arch != null) { body.kvString("general.architecture", arch); kv++ }
        if (name != null) { body.kvString("general.name", name); kv++ }
        body.kvU32("general.file_type", 7); kv++
        if (arch != null) { body.kvU32("$arch.context_length", 2048); kv++ }
        if (withTokens) {
            body.str("tokenizer.ggml.tokens"); body.u32(9); body.u32(8); body.u64(vocab.toLong())
            for (i in 0 until vocab) body.str("t$i-$seed")
            kv++
        }
        o.u64(kv); o.write(body.toByteArray())
        // one tensor: name, 1 dimension, type F32 (0), offset 0
        o.str("w"); o.u32(1); o.u64(tensorElements); o.u32(0); o.u64(0)
        while (o.size() % 32 != 0) o.write(0)
        val data = ByteArray((tensorElements * 4).toInt() - dropDataBytes) { (it + seed).toByte() }
        o.write(data)
        return o.toByteArray()
    }

    fun write(file: File, vocab: Int = 100, seed: Int = 0, name: String? = "Test model", dropDataBytes: Int = 0, arch: String? = "llama", withTokens: Boolean = true, version: Int = 3): File {
        file.writeBytes(bytes(vocab = vocab, arch = arch, name = name, seed = seed, dropDataBytes = dropDataBytes, withTokens = withTokens, version = version))
        return file
    }
}
