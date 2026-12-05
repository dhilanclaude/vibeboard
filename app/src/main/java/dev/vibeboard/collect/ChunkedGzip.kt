// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

/**
 * Compressed pieces of the statistics file, kept from one save to the next (docs/engine-decoder.md, "Cheaper statistics saves"). The file is the gzip of one JSON
 * document, rewritten whole at every save, and compressing it was three quarters of a save's CPU. Most of it does not change between two saves: the tap sample
 * (a reservoir: a few rows are replaced) and the word events (the oldest leave and the newest come in). A long list of rows is written as pieces, each compressed
 * as a gzip member of its own; a stream of members is a gzip stream, and reads back as the same text (GZIPInputStream joins them), so the document, the export
 * and every reader are unchanged. A piece's bytes are found by the SHA-256 of its TEXT: the piece is always written out as text first and only its compression is
 * skipped when the same text was compressed before, so a row that changed after it was written (a late field of a word event) is a different text and is compressed
 * again; nothing is assumed about what can change. The pieces end where the rows' own hash says so (content-defined), so rows entering at one end and leaving at the
 * other move no boundary of the pieces in between.
 */
class PieceCache {
    private val map = HashMap<String, ByteArray>()
    private val seen = HashSet<String>()
    /** pieces taken over and compressed in the latest save, and the characters not compressed again (numbers for tests and the battery account) */
    @Volatile var hits = 0; private set
    @Volatile var misses = 0; private set
    @Volatile var charsReused = 0L; private set
    @Volatile var charsCompressed = 0L; private set
    private var h = 0; private var m = 0; private var cr = 0L; private var cc = 0L

    internal fun get(key: String, chars: Int): ByteArray? {
        val b = map[key]
        seen.add(key)
        if (b != null) { h++; cr += chars }
        return b
    }
    internal fun put(key: String, chars: Int, bytes: ByteArray) { map[key] = bytes; seen.add(key); m++; cc += chars }
    /** the save is complete: pieces that were not in it are dropped, the counts of the round are published */
    internal fun endRound() { map.keys.retainAll(seen); seen.clear(); hits = h; misses = m; charsReused = cr; charsCompressed = cc; h = 0; m = 0; cr = 0; cc = 0 }
    /** nothing is kept (a failed or abandoned save leaves no half round behind) */
    internal fun abandonRound() { seen.clear(); h = 0; m = 0; cr = 0; cc = 0 }
    fun clear() { map.clear(); seen.clear(); h = 0; m = 0; cr = 0; cc = 0 }
    /** the bytes kept (for tests) */
    fun size(): Int = map.values.sumOf { it.size }
}

/** A Writer that makes a gzip stream of several members: text written to it goes to the current member, [piece] puts a finished member between. The stream is [out]'s; [close] closes it. */
class MemberWriter(private val out: OutputStream? = null) : Writer() {
    /** the finished members, in order (also written to [out] at [close] when there is one) */
    val members = ArrayList<ByteArray>()
    private var cur: ByteArrayOutputStream? = null
    private var gz: GZIPOutputStream? = null
    private var wr: BufferedWriter? = null
    private fun w(): Writer = wr ?: run {
        val c = ByteArrayOutputStream(16 * 1024)
        cur = c
        val g = GZIPOutputStream(c, 16 * 1024)
        gz = g
        BufferedWriter(OutputStreamWriter(g, Charsets.UTF_8), 16 * 1024).also { wr = it }
    }
    override fun write(cbuf: CharArray, off: Int, len: Int) { w().write(cbuf, off, len) }
    override fun write(str: String, off: Int, len: Int) { w().write(str, off, len) }
    override fun write(c: Int) { w().write(c) }
    override fun flush() { wr?.flush() }
    /** ends the member being written, if any (its trailer is written; [out] stays open) */
    fun endMember() { wr?.flush(); gz?.finish(); cur?.let { members.add(it.toByteArray()) }; wr = null; gz = null; cur = null }
    /** a whole member that was made earlier */
    fun piece(member: ByteArray) { endMember(); members.add(member) }
    override fun close() {
        endMember()
        out?.let { o -> for (m in members) o.write(m); o.flush(); o.close() }
    }
}

/** What [CollectCodec] needs to write long lists in pieces: the member writer and the cache. */
class Pieces(val mw: MemberWriter, private val cache: PieceCache) {
    private val digest = MessageDigest.getInstance("SHA-256")
    /** the text of one piece: the member for it, from the cache when the same text was compressed before */
    fun emit(text: CharSequence) {
        val bytes = text.toString().toByteArray(Charsets.UTF_8)
        digest.reset()
        val key = String(digest.digest(bytes), Charsets.ISO_8859_1)
        var m = cache.get(key, text.length)
        if (m == null) {
            val o = ByteArrayOutputStream(bytes.size / 3 + 64)
            GZIPOutputStream(o).use { it.write(bytes) }
            m = o.toByteArray()
            cache.put(key, text.length, m)
        }
        mw.piece(m)
    }
}
