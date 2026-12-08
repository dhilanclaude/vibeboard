// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** A file that was copied into private storage and hashed, but not installed yet. */
class StagedModel internal constructor(
    internal val file: File,
    val sizeBytes: Long,
    val sha256: String,
    /** the catalog entry with this hash, null for a model the app does not know */
    val known: PinnedModel?,
    val sourceName: String?,
    /** what the header of the file says (it was read and checked while staging) */
    val gguf: GgufInfo? = null,
    /** the table's entry for this file (a model the app has a profile for), null for any other */
    val knownFile: KnownModelFile? = null,
)

sealed class ImportResult {
    /** hash and size match a known model: ready to [ModelStore.install] */
    class Verified(val staged: StagedModel) : ImportResult()
    /** a valid GGUF file the app does not know: install only after the user confirms */
    class Unknown(val staged: StagedModel) : ImportResult()
    /** hash is known but the size is not, or the file is cut short: nothing is kept */
    class Corrupt(val reason: String) : ImportResult()
    class NotAModel(val reason: String) : ImportResult()
    /** the private storage does not have room for the file; nothing is kept */
    class NoSpace(val reason: String) : ImportResult()
    class Failed(val reason: String) : ImportResult()
}

data class InstalledModel(val file: File, val sizeBytes: Long, val sha256: String, val known: PinnedModel?, val gguf: GgufInfo? = null) {
    /**
     * What is derived from this model (the next-word index, the key-target letter tables, cached scores, the mixture weights) belongs to it and to nobody
     * else: it is rebuilt or dropped when this changes.
     */
    val identity: String get() = identityOf(sha256, sizeBytes)
    val profile: ModelProfile get() = ModelProfiles.forFile(sha256, sizeBytes)
    /** the file is one the app has verified to work: in the catalog or in the profile table */
    val verified: Boolean get() = known != null || isVerifiedModel(sha256, sizeBytes)   // known is set only for a catalog entry with this hash AND size (installedIn); nothing a backup or the settings say counts
    /** the name to show: the table's, else the file's own (its header), else null */
    val displayName: String? get() = if (profile.known) profile.title else gguf?.name

    companion object {
        /**
         * THE ONE CHECK of whether a file (its SHA-256 and size) is a model the project published and verified: in the catalog (hash and size) or in the profile table
         * ([ModelProfiles.knownFile]: tt38m, distilgpt2, the other known files). The Language model screen, the entry on the main settings screen, the setup step and anything that
         * identifies a model by its hash use this and nothing else.
         */
        @JvmStatic fun isVerifiedModel(sha256: String, sizeBytes: Long): Boolean =
            ModelCatalog.bySha(sha256)?.let { it.sizeBytes == sizeBytes } == true || ModelProfiles.knownFile(sha256, sizeBytes) != null

        /** size and the first 16 hex digits of the SHA-256: enough to tell any two files apart */
        fun identityOf(sha256: String, sizeBytes: Long) = sha256.take(16).lowercase() + "-" + sizeBytes
    }
}

/**
 * The imported model lives in app-private storage ([dir]); there is one slot. Importing copies through a temporary
 * file in the same directory while hashing it, and only a complete, checked file is moved into place (atomically),
 * so a partial file is never left behind and never used. Nothing in here touches the network.
 */
class ModelStore(
    private val dir: File,
    private val catalog: List<PinnedModel> = ModelCatalog.all,
    /** bytes the private storage can still hold (tests replace it) */
    private val freeSpace: (File) -> Long = { usableSpaceOf(it) },
) {
    private val modelFile get() = File(dir, MODEL_NAME)
    private val infoFile get() = File(dir, INFO_NAME)

    init {
        dir.mkdirs()
        cleanup()
    }

    /** Removes temporary files of imports that were interrupted (never one that this process is writing or still holds staged). */
    fun cleanup() { cleanStale(dir) }

    fun installed(): InstalledModel? = installedIn(dir, catalog)

    /**
     * Copies [open]'s stream into a temporary file, computing SHA-256 on the way.
     * @param expectedBytes size reported by the file picker, if any (checked against what was read)
     */
    fun stage(
        open: () -> InputStream,
        sourceName: String?,
        expectedBytes: Long? = null,
        progress: (Long) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): ImportResult {
        // room first: the old model stays until the new one is complete, so the whole new file must fit next to it
        val need = (if (expectedBytes != null && expectedBytes > 0) expectedBytes else 0L) + SPACE_RESERVE
        val free = try { freeSpace(dir) } catch (_: Throwable) { Long.MAX_VALUE }
        if (spaceShort(free, need)) return ImportResult.NoSpace(noSpaceText(need, free))
        dir.mkdirs()   // the directory is made here when nothing made it before (a missing one failed the copy with ENOENT)
        val tmp = File(dir, TEMP_PREFIX + System.nanoTime())
        markLive(tmp)
        var keep = false   // a staged file stays live until it is installed or discarded
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            val magic = ByteArray(4)
            var magicLen = 0
            open().use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        if (isCancelled()) { tmp.delete(); return ImportResult.Failed("cancelled") }
                        val n = input.read(buf)
                        if (n < 0) break
                        if (magicLen < 4) {
                            val take = minOf(4 - magicLen, n)
                            System.arraycopy(buf, 0, magic, magicLen, take)
                            magicLen += take
                        }
                        if (magicLen == 4 && total == 0L && String(magic, Charsets.US_ASCII) != "GGUF") {   // the wrong kind of file: stop at once, do not copy a gigabyte
                            tmp.delete()
                            return ImportResult.NotAModel("This is not a GGUF model file.")
                        }
                        digest.update(buf, 0, n)
                        out.write(buf, 0, n)
                        total += n
                        progress(total)
                    }
                    out.fd.sync()
                }
            }
            if (magicLen < 4 || String(magic, Charsets.US_ASCII) != "GGUF") {
                tmp.delete()
                return ImportResult.NotAModel("This is not a GGUF model file.")
            }
            if (expectedBytes != null && expectedBytes > 0 && expectedBytes != total) {
                tmp.delete()
                return ImportResult.Corrupt("The copy is incomplete ($total of $expectedBytes bytes).")
            }
            // the header: a file that is cut short, has no vocabulary or an impossible tensor table is refused here, with the reason
            val head = GgufInfo.read(tmp)
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            val known = catalog.firstOrNull { it.sha256.equals(sha, true) }
            val knownFile = ModelProfiles.knownFile(sha, total)
            val staged = StagedModel(tmp, total, sha, known, sourceName, (head as? GgufRead.Ok)?.info, knownFile)
            if (known != null && known.sizeBytes != total) {   // cannot happen for a real SHA-256 match; be strict anyway
                tmp.delete()
                return ImportResult.Corrupt("Size does not match the expected ${known.sizeBytes} bytes.")
            }
            if (known == null && knownFile == null) {
                // a truncated download of a known file has an unknown hash: tell it apart by size
                catalog.firstOrNull { it.sizeBytes != total && sourceName != null && it.fileName.equals(sourceName, true) }?.let {
                    tmp.delete()
                    return ImportResult.Corrupt("${it.fileName} should be ${it.sizeBytes} bytes, this file has $total. Download it again.")
                }
                ModelProfiles.files.firstOrNull { it.sizeBytes != total && sourceName != null && it.hasName(sourceName) }?.let {
                    tmp.delete()
                    return ImportResult.Corrupt("${it.fileName} should be ${it.sizeBytes} bytes, this file has $total. Copy it again.")
                }
                if (head is GgufRead.Bad) {   // after the size check above: a cut-off copy of a known file is "corrupt", with a better message
                    tmp.delete()
                    return ImportResult.NotAModel(head.reason)
                }
                keep = true
                return ImportResult.Unknown(staged)
            }
            keep = true
            return ImportResult.Verified(staged)
        } catch (e: IOException) {
            tmp.delete()
            if (e.message?.contains("ENOSPC") == true || e.message?.contains("No space left", true) == true)
                return ImportResult.NoSpace(noSpaceText(need, try { freeSpace(dir) } catch (_: Throwable) { 0L }))
            return ImportResult.Failed(e.message?.take(120) ?: "read or write error")
        } catch (e: SecurityException) {
            tmp.delete()
            return ImportResult.Failed("no permission to read the file")
        } finally {
            if (!keep) release(tmp)
        }
    }

    /**
     * The model carried in the user's own backup file: the same stage as an import (GGUF magic, header guards, SHA-256), accepted only when its SHA-256 is [expectedSha], the one the
     * restored settings remember. A damaged, cut-off or different file leaves nothing behind and gives null.
     */
    fun stageExpecting(open: () -> InputStream, expectedSha: String?): StagedModel? {
        val staged = when (val r = try { stage(open, null, null) } catch (_: Throwable) { return null }) { is ImportResult.Verified -> r.staged; is ImportResult.Unknown -> r.staged; else -> return null }
        if (expectedSha == null || !staged.sha256.equals(expectedSha, true)) { discard(staged); return null }
        return staged
    }

    /** Moves a staged model into place, replacing the installed one. */
    fun install(staged: StagedModel): InstalledModel? {
        if (!staged.file.isFile || staged.file.length() != staged.sizeBytes) return null
        val tmpInfo = File(dir, TEMP_PREFIX + "info")
        markLive(tmpInfo)
        var oldInfo: ByteArray? = null
        var infoReplaced = false
        return try {
            // the new info goes to a temporary file first (a full disk fails here, with the old model and info untouched), the model is renamed in LAST.
            // Between the two renames the info names a size the old model does not have, so installedIn() says "not installed", never a wrong model.
            tmpInfo.writeText(staged.sha256 + "\n" + staged.sizeBytes + "\n" + (staged.gguf?.let { infoLines(it) } ?: ""))
            oldInfo = try { if (infoFile.isFile) infoFile.readBytes() else null } catch (_: IOException) { null }
            // rename(2) replaces an existing file atomically (java.nio.file is not available below API 26)
            if (!tmpInfo.renameTo(infoFile)) throw IOException("rename failed")
            infoReplaced = true
            if (!staged.file.renameTo(modelFile)) throw IOException("rename failed")
            File(modelFile.path + LlmEngine.LOAD_MARKER).delete()   // a new file: the marker of the old one says nothing about it
            installed()
        } catch (e: IOException) {
            // the old model was never touched: put its info back, drop the staged file
            if (infoReplaced) try { val o = oldInfo; if (o != null) infoFile.writeBytes(o) else infoFile.delete() } catch (_: IOException) {}
            try { tmpInfo.delete() } catch (_: Exception) {}
            staged.file.delete()
            null
        } finally {
            release(tmpInfo)
            release(staged.file)
        }
    }

    fun discard(staged: StagedModel) { staged.file.delete(); release(staged.file) }

    fun delete() {
        infoFile.delete()
        modelFile.delete()
        File(modelFile.path + LlmEngine.LOAD_MARKER).delete()
        cleanup()
    }

    companion object {
        private const val MODEL_NAME = "model.gguf"
        private const val INFO_NAME = "model.info"
        private const val TEMP_PREFIX = ".import-"

        /** room kept free beyond the file itself while it is copied */
        const val SPACE_RESERVE = 64L shl 20

        private fun mbText(bytes: Long) = "${bytes / 1048576} MB"
        /**
         * Free space as the system reports it for [f]: File.getUsableSpace returns 0 for a directory that does not exist yet (the private model directory on a fresh install), which
         * blocked every import on some system images; the nearest existing parent is asked instead. 0 or less: unknown.
         */
        fun usableSpaceOf(f: File): Long { var d: File? = f.absoluteFile; while (d != null && !d.exists()) d = d.parentFile; return d?.usableSpace ?: -1L }

        /** a reading of 0 or less is "unknown", never a shortage: a real shortage shows as ENOSPC while copying, and says so then */
        fun spaceShort(free: Long, need: Long): Boolean = free > 0 && free < need

        fun noSpaceText(need: Long, free: Long) =
            "Not enough free space for this model: it needs ${mbText(need)} (the file and some room to spare) and the phone has ${mbText(maxOf(free, 0L))} free. Free some space and try again."

        /** the header facts as lines after the hash and the size: architecture, vocabulary, file type, context length, name (last: free text) */
        private fun infoLines(g: GgufInfo) = "${g.architecture}\n${g.vocabSize}\n${g.fileType ?: ""}\n${g.contextLength ?: ""}\n${g.name ?: ""}\n"

        /** the header facts from the info file, or (an info file from before they were kept) from the model file itself; null if neither can be read */
        private fun ggufFrom(lines: List<String>, model: File): GgufInfo? {
            val arch = lines.getOrNull(2)?.takeIf { it.isNotEmpty() }
            val vocab = lines.getOrNull(3)?.toIntOrNull()
            if (arch != null && vocab != null)
                return GgufInfo(0, arch, lines.getOrNull(6)?.takeIf { it.isNotEmpty() }, vocab, lines.getOrNull(4)?.toIntOrNull(), 0L, lines.getOrNull(5)?.toLongOrNull())
            return (GgufInfo.read(model) as? GgufRead.Ok)?.info
        }

        private val live = HashSet<String>()
        private fun markLive(f: File) = synchronized(live) { live.add(f.absolutePath) }
        private fun release(f: File) = synchronized(live) { live.remove(f.absolutePath) }

        /**
         * Deletes the hidden partial files of imports that were interrupted (the app was killed mid-copy), which can be
         * as large as the model. Files this process is still writing, or holds staged for confirmation, are skipped, so it
         * is safe to call at any time. Returns the number of files removed. A directory listing when there is nothing to do.
         */
        fun cleanStale(dir: File): Int {
            val names = dir.list() ?: return 0
            var n = 0
            for (name in names) {
                if (!name.startsWith(TEMP_PREFIX)) continue
                val f = File(dir, name)
                if (synchronized(live) { f.absolutePath in live }) continue
                if (f.delete()) n++
            }
            return n
        }

        /**
         * [cleanStale] on a short-lived background thread, started only if there is something to delete (so a keyboard
         * without leftovers pays one directory listing and no thread). Returns whether a thread was started.
         */
        fun cleanStaleInBackground(dir: File): Boolean {
            val any = dir.list()?.any { it.startsWith(TEMP_PREFIX) } ?: false
            if (!any) return false
            Thread({ try { cleanStale(dir) } catch (_: Throwable) {} }, "vb-llm-clean").apply { isDaemon = true; start() }
            return true
        }

        /** The model installed in [dir], read without creating a store (no directory is created, nothing is cleaned). */
        fun installedIn(dir: File, catalog: List<PinnedModel> = ModelCatalog.all): InstalledModel? {
            val f = File(dir, MODEL_NAME)
            if (!f.isFile) return null
            val lines = try { File(dir, INFO_NAME).readLines() } catch (_: IOException) { return null }
            val sha = lines.firstOrNull()?.takeIf { it.length == 64 } ?: return null
            val size = lines.getOrNull(1)?.toLongOrNull() ?: return null
            if (f.length() != size) return null   // changed behind our back: treat as not installed
            return InstalledModel(f, size, sha, catalog.firstOrNull { it.sha256.equals(sha, true) && it.sizeBytes == size }, ggufFrom(lines, f))   // hash and size, like isVerifiedModel
        }

        /** Size and modification time of the model file and its info file (four stat calls): changes when a model is imported or deleted, by whichever process did it. */
        fun fingerprint(dir: File): String {
            val m = File(dir, MODEL_NAME); val i = File(dir, INFO_NAME)
            return "${m.length()}/${m.lastModified()}/${i.length()}/${i.lastModified()}"
        }

        /** Two stat calls, no object creation: for code that must stay free of cost while there is no model. */
        fun looksInstalled(dir: File): Boolean = File(dir, MODEL_NAME).isFile && File(dir, INFO_NAME).isFile
    }
}
