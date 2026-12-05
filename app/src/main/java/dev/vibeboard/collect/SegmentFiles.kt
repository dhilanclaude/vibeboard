// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The statistics store in segments (docs/engine-decoder.md, "Segmented statistics file"; used by [SecureStore] for a [SegmentedPayload]). Files next to the store's file NAME:
 *  - NAME: a complete copy in the old single-file format, rewritten now and then (and when the key kind changes). A build that does not know segments reads it as before.
 *  - NAME.m: the manifest: the generation, the key kind, the time and SHA-256 of the copy, and the ordered list of the segments. Replaced atomically; it names ONE consistent set.
 *  - NAME.s-KEYID-HASH: one segment each: a piece of the document (one gzip member) sealed with the data key. Written once under a name made of its own content, never changed.
 *  - NAME.m.erase: the mark of an erase in progress (the next load finishes it).
 * The data key (random, 256 bits) is wrapped by the Android Keystore key (the manifest holds it, encrypted by the [BlobCipher] like any store file) so that a save does ONE Keystore
 * operation instead of one per segment; the segments are sealed in the process with AES-GCM and a fresh random IV each, the segment's name as the authenticated data.
 */
internal object Segments {
    const val MANIFEST_MAGIC = "vbseg 1"
    private val rnd = SecureRandom()

    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
    fun hex(b: ByteArray): String { val sb = StringBuilder(b.size * 2); for (x in b) { sb.append("0123456789abcdef"[(x.toInt() shr 4) and 15]); sb.append("0123456789abcdef"[x.toInt() and 15]) }; return sb.toString() }

    fun newKey(): ByteArray = ByteArray(32).also { rnd.nextBytes(it) }
    fun keyId(key: ByteArray): String = hex(sha256(key)).substring(0, 8)
    /** the name of the segment holding [member] under the key [keyId] */
    fun nameOf(keyId: String, member: ByteArray): String = keyId + "-" + hex(sha256(member)).substring(0, 32)

    /** iv (12 bytes) + AES-256-GCM ciphertext with its tag */
    fun seal(plain: ByteArray, key: ByteArray, aad: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(aad)
        return iv + c.doFinal(plain)
    }

    /** the plain bytes, or null when the tag does not match (damaged, or another key or name) */
    fun open(blob: ByteArray, key: ByteArray, aad: ByteArray): ByteArray? {
        if (blob.size < 12 + 16) return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, blob.copyOfRange(0, 12)))
            c.updateAAD(aad)
            c.doFinal(blob, 12, blob.size - 12)
        } catch (_: Exception) { null }
    }

    fun segmentAad(name: String): ByteArray = ("VBS1" + name).toByteArray(Charsets.UTF_8)

    /** one segment: its name and the plain length (for a check and the size) */
    class Entry(val name: String, val length: Int)
    class Manifest(val gen: Long, val kind: KeyKind, val fullAt: Long, val fullSha: String, val keyId: String, val entries: List<Entry>)

    fun manifestText(m: Manifest): ByteArray {
        val sb = StringBuilder()
        sb.append(MANIFEST_MAGIC).append('\n').append("gen ").append(m.gen).append('\n').append("kind ").append(m.kind.ordinal).append('\n')
        sb.append("fullat ").append(m.fullAt).append('\n').append("fullsha ").append(m.fullSha).append('\n').append("keyid ").append(m.keyId).append('\n')
        for (e in m.entries) sb.append(e.name).append(' ').append(e.length).append('\n')
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    fun parseManifest(text: ByteArray, kind: KeyKind): Manifest? = try {
        val lines = String(text, Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }
        if (lines.isEmpty() || lines[0] != MANIFEST_MAGIC) null else {
            fun v(i: Int, key: String): String { val l = lines[i]; require(l.startsWith("$key ")); return l.substring(key.length + 1) }
            val gen = v(1, "gen").toLong(); val k = v(2, "kind").toInt()
            val fullAt = v(3, "fullat").toLong(); val fullSha = v(4, "fullsha"); val keyId = v(5, "keyid")
            val entries = lines.drop(6).map { val p = it.split(' '); require(p.size == 2); Entry(p[0], p[1].toInt()) }
            if (k != kind.ordinal) null else Manifest(gen, kind, fullAt, fullSha, keyId, entries)
        }
    } catch (_: Exception) { null }

    fun manifestHeader(kind: KeyKind): ByteArray = byteArrayOf('V'.code.toByte(), 'B'.code.toByte(), 'M'.code.toByte(), 1, kind.ordinal.toByte())
}

/** A [StorePayload] that can also give its content as the ordered gzip members of the document (their concatenation is [StorePayload.encode]), to be kept as segments. */
interface SegmentedPayload : StorePayload {
    fun encodeMembers(): List<ByteArray>
}
