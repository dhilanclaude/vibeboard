// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** What a [BlobCipher] can say when asked to decrypt. */
sealed class DecryptResult {
    class Ok(val plain: ByteArray) : DecryptResult()
    /** the key cannot be used right now (device locked): try again later, nothing is wrong with the data */
    object Locked : DecryptResult()
    /** the key is permanently gone or invalidated: the file can never be read again */
    object KeyLost : DecryptResult()
    /** anything else (wrong tag, damaged data, provider error): unknown, never touch the file */
    object Failed : DecryptResult()
}

/**
 * Which key encrypted a file. LOCKED needs an unlocked device and can only exist while the phone has a secure lock screen;
 * OPEN has no such requirement and is the fallback for phones without a lock screen (there is no locked state to protect against).
 */
enum class KeyKind { LOCKED, OPEN }

/** Authenticated encryption of one blob. [aad] is authenticated but not stored. A fresh IV must be used for every encrypt. */
interface BlobCipher {
    /** the phone has a secure lock screen (PIN, pattern, password), so the LOCKED key can be used */
    fun isDeviceSecure(): Boolean
    /** returns iv + ciphertext (tag included); throws if the key cannot be created or used */
    fun encrypt(plain: ByteArray, aad: ByteArray, kind: KeyKind): ByteArray
    fun decrypt(blob: ByteArray, aad: ByteArray, kind: KeyKind): DecryptResult
    /** forgets the key of [kind] (the data it protected has been re-encrypted or can never be read) */
    fun deleteKey(kind: KeyKind)
}

/** What a [SecureStore] keeps: something that can be counted, cleared, written as bytes and merged with older bytes. */
interface StorePayload {
    /** grows with every change; the store saves when it differs from the value at the last save */
    fun changeCount(): Long
    fun clear()
    /** the content as bytes (already compressed if that is wanted) */
    fun encode(): ByteArray
    /** adds what was stored earlier than everything in memory; false if [bytes] cannot be parsed */
    fun mergeOlder(bytes: ByteArray): Boolean
    /**
     * The learned part of the content for the backup copy and the backup file, in a format [mergeOlder] reads; null if this payload
     * has nothing worth carrying to another phone.
     */
    fun encodeForTransport(): ByteArray? = null
}

/** The collected data as a [StorePayload]: gzip of the JSON of [CollectCodec] (several members, see [CollectCodec.toGzipCached]). */
class CollectPayload(val data: CollectData, private val day: () -> Long) : SegmentedPayload {
    override fun changeCount() = data.changeCount()
    override fun clear() = data.clear()
    /** what was compressed at the last save and did not change since is not compressed again (see [PieceCache]); the file is a gzip stream of members, read like any gzip */
    val pieces = PieceCache()
    override fun encode(): ByteArray = CollectCodec.toGzipCached(data, pieces)
    override fun encodeMembers(): List<ByteArray> = CollectCodec.toGzipMembers(data, pieces)
    override fun mergeOlder(bytes: ByteArray): Boolean {
        val disk = try { CollectCodec.fromGzip(bytes, day) } catch (_: Exception) { return false }
        data.mergeOlder(disk)
        return true
    }
    /** the touch statistics (cells, confusion, race, near-edge, histograms, counters, key tables, hit offsets) without the tap samples and without the logs */
    override fun encodeForTransport(): ByteArray =
        CollectCodec.toGzip(CollectData(data.stats.snapshot(withSample = false), TimingLog(day), TuningLog(day)))
}

/**
 * An encrypted file on disk: credential-protected app-private file, AES-256-GCM through a [BlobCipher] (Android Keystore).
 * Holds the collected data (see [CollectPayload]) or any other [StorePayload] (the learned capitals), each in its own file with its own keys.
 *
 * File layout: "VBC" 0x02 kind (magic, version, key kind: 0 LOCKED, 1 OPEN; all of it is the AAD), 12-byte IV, ciphertext
 * (GCM tag at the end) of gzip(JSON of [CollectCodec]). Version 1 files ("VBC" 0x01, no kind byte) were always LOCKED.
 *
 * Key choice: LOCKED while the phone has a secure lock screen, OPEN otherwise. The header says which key a file needs, so loading
 * always uses the right one. When the choice changes, the next save re-encrypts with the key that is now right and deletes the
 * other key. If a lock screen was removed and the LOCKED key is gone, the file is set aside (never deleted) and a new one is
 * started with the OPEN key.
 *
 * Rules: reading while locked or any decryption failure never deletes or overwrites the file; new data stays in [data] (memory)
 * and is merged when a later [load] succeeds. Only when the key is permanently gone the file is renamed aside and a new one
 * started. Saves go to a temporary file that atomically replaces the real one. Nothing is saved before the file has been read
 * successfully (or is known not to exist while storage is unlocked). A failed save is never silent: [lastError] says why, [onSaveFailed]
 * is called, and the save is tried again at the next opportunity with the key that is then right.
 *
 * All I/O is blocking: call from a background thread.
 */
class SecureStore(
    private val file: File,
    private val cipher: BlobCipher,
    private val payload: StorePayload,
    private val now: () -> Long,
    /** false while credential-protected storage cannot be read or the screen is locked (a missing file then proves nothing) */
    private val isUnlocked: () -> Boolean = { true },
    private val wallNow: () -> Long = { System.currentTimeMillis() },
) {
    /** the store of the collected data */
    constructor(file: File, cipher: BlobCipher, data: CollectData, day: () -> Long, now: () -> Long,
                isUnlocked: () -> Boolean = { true }, wallNow: () -> Long = { System.currentTimeMillis() })
        : this(file, cipher, CollectPayload(data, day), now, isUnlocked, wallNow)

    /** the collected data of a store made with [CollectData] */
    val data: CollectData get() = (payload as CollectPayload).data

    enum class State {
        /** not read yet */ NOT_LOADED,
        /** read (or absent): saving is allowed */ READY,
        /** device locked: counting in memory, retry later */ LOCKED,
        /** could not be decrypted or parsed: file left untouched, counting in memory */ UNREADABLE,
    }

    @Volatile var state = State.NOT_LOADED; private set
    /** the key was lost and the old file was renamed aside; shown in settings */
    @Volatile var keyLostFile: File? = null; private set
    @Volatile var lastSaveMs = Long.MIN_VALUE; private set
    /** wall clock time of the last successful save, 0 if none in this process */
    @Volatile var lastSavedWallMs = 0L; private set
    @Volatile var fileBytes = 0L; private set
    /** key of the file on disk (null: no file, or not read) */
    @Volatile var keyKind: KeyKind? = null; private set
    /** why the last save failed; null if the last attempt worked or none failed */
    @Volatile var lastError: String? = null; private set
    @Volatile var saveFailures = 0L; private set
    /** called (on the saving thread) for every failed save with a short reason */
    @Volatile var onSaveFailed: ((String) -> Unit)? = null
    private var savedChanges = -1L
    private var lastLoadTryMs = Long.MIN_VALUE
    private val tmp = File(file.path + ".tmp")

    // ---- segments (only for a SegmentedPayload; see [Segments])
    private val segmented get() = payload is SegmentedPayload
    private val manifestFile = File(file.path + ".m")
    private val manifestTmp = File(file.path + ".m.tmp")
    private val eraseMark = File(file.path + ".m.erase")
    private val segPrefix = file.name + ".s-"
    /** the data key of the segments on disk (null: none yet), the names of the segments the manifest on disk lists, its generation, and the complete copy's SHA-256 (hex; "-": none) and time */
    private var segKey: ByteArray? = null
    private var segNames: Set<String> = emptySet()
    private var segGen = 0L
    private var segFullSha = "-"
    private var segFullAt = 0L
    private var legacyMerged = false
    /** bytes written by the saves of this store object (the files, not the memory): for tests and the battery account */
    @Volatile var bytesWritten = 0L; private set
    @Volatile var fullCopies = 0; private set

    private sealed class SegRead {
        class Ok(val manifest: Segments.Manifest, val key: ByteArray, val plain: ByteArray) : SegRead()
        object Locked : SegRead()
        object Unusable : SegRead()
        /** could not be read now for a reason that may pass (a decrypt that fails for no known reason, an I/O error): nothing is concluded from it */
        object Transient : SegRead()
    }

    private fun segFile(name: String) = File(file.parentFile, segPrefix + name)

    /** Reads the manifest and every segment it names; Unusable on anything that does not check out (nothing is changed on disk). */
    private fun readSegments(): SegRead {
        try {
            val blob = manifestFile.readBytes()
            if (blob.size < 7 || !blob.copyOfRange(0, 4).contentEquals(byteArrayOf('V'.code.toByte(), 'B'.code.toByte(), 'M'.code.toByte(), 1)) || blob[4].toInt() !in 0..1) return SegRead.Unusable
            val kind = KeyKind.values()[blob[4].toInt()]
            val header = blob.copyOfRange(0, 5)
            val wl = ((blob[5].toInt() and 255) shl 8) or (blob[6].toInt() and 255)
            if (7 + wl > blob.size) return SegRead.Unusable
            // a decrypt that fails for no known reason is retried a few times, and if it keeps failing the set is NOT given up: it is read again later (Transient), the
            // complete copy is not used in its place (it can be 30 minutes older) and nothing is deleted; only a key that is gone for good makes the set unusable
            var key: ByteArray? = null
            for (attempt in 0 until 3) {
                when (val r = cipher.decrypt(blob.copyOfRange(7, 7 + wl), header, kind)) {
                    is DecryptResult.Ok -> { key = r.plain; break }
                    // a LOCKED key on a phone without a lock screen is gone for good: the copy's load decides (it sets the file aside as lost)
                    DecryptResult.Locked -> return if (kind == KeyKind.LOCKED && !cipher.isDeviceSecure()) SegRead.Unusable else SegRead.Locked
                    DecryptResult.KeyLost -> return SegRead.Unusable
                    DecryptResult.Failed -> if (kind == KeyKind.LOCKED && !cipher.isDeviceSecure()) return SegRead.Unusable else if (attempt < 2) try { Thread.sleep(40) } catch (_: InterruptedException) {}
                }
            }
            if (key == null) return SegRead.Transient
            val text = Segments.open(blob.copyOfRange(7 + wl, blob.size), key, header) ?: return SegRead.Unusable
            val m = Segments.parseManifest(text, kind) ?: return SegRead.Unusable
            if (m.keyId != Segments.keyId(key)) return SegRead.Unusable
            val all = ByteArrayOutputStream(m.entries.sumOf { it.length } + 64)
            for (e in m.entries) {
                val member = Segments.open(segFile(e.name).readBytes(), key, Segments.segmentAad(e.name)) ?: return SegRead.Unusable
                if (member.size != e.length || Segments.nameOf(m.keyId, member) != e.name) return SegRead.Unusable
                all.write(member)
            }
            return SegRead.Ok(m, key, all.toByteArray())
        } catch (_: java.io.FileNotFoundException) { return SegRead.Unusable }   // a segment the manifest names is not there
        catch (_: IOException) { return SegRead.Transient }                        // the storage could not be read now
        catch (_: Throwable) { return SegRead.Unusable }
    }

    /** the complete copy on disk is the one the manifest was made with (or there is none): nothing has written it since; null: it could not be read now */
    private fun copyMatches(m: Segments.Manifest): Boolean? {
        if (m.fullSha == "-" || !file.exists()) return true
        return try { Segments.hex(Segments.sha256(file.readBytes())) == m.fullSha } catch (_: IOException) { null } catch (_: Throwable) { false }
    }

    /** the segments become the content (merged below what was counted since start) */
    private fun adopt(s: SegRead.Ok): Boolean {
        val merged = try { payload.mergeOlder(s.plain) } catch (_: Exception) { false }
        if (!merged) return false
        val m = s.manifest
        segKey = s.key; segNames = m.entries.map { it.name }.toSet(); segGen = m.gen; segFullSha = m.fullSha; segFullAt = m.fullAt
        keyKind = m.kind; fileBytes = m.entries.sumOf { it.length }.toLong(); savedChanges = -1
        state = State.READY
        return true
    }

    /** an erase that was interrupted after its mark was made: everything of the store goes */
    private fun finishErase() {
        try { file.delete(); tmp.delete(); manifestFile.delete(); manifestTmp.delete() } catch (_: Exception) {}
        deleteSegments(emptySet())
        try { eraseMark.delete() } catch (_: Exception) {}
    }

    /** deletes the segment files (and their temporary files) whose name is not in [keep] */
    private fun deleteSegments(keep: Set<String>) {
        val dir = file.parentFile ?: return
        for (f in dir.listFiles() ?: return) if (f.name.startsWith(segPrefix) && f.name.substring(segPrefix.length) !in keep) try { f.delete() } catch (_: Exception) {}
    }

    /** writes [bytes] to [target] through its temporary file and fsync, then renames (atomic); [phases]: tell the test hook the phases of the write */
    private fun writeAtomic(target: File, temp: File, bytes: ByteArray, phases: Boolean) {
        val phase = onSavePhase
        FileOutputStream(temp).use { o ->
            if (phases) phase?.invoke(file.name, "tmp_open")
            val h = bytes.size / 2
            o.write(bytes, 0, h); if (phases) phase?.invoke(file.name, "tmp_half")
            o.write(bytes, h, bytes.size - h); o.fd.sync()
        }
        if (phases) phase?.invoke(file.name, "tmp_full")
        if (!temp.renameTo(target)) { temp.delete(); throw IOException("could not replace the file") } // rename replaces atomically on Android's file systems
        bytesWritten += bytes.size
    }

    /** Reads the file and merges its content below what has been counted since start. Safe to call repeatedly. */
    @Synchronized fun load(): State {
        if (state == State.READY) return state
        lastLoadTryMs = now()
        if (!isUnlocked()) { state = State.LOCKED; return state }
        try { tmp.delete() } catch (_: Exception) {}
        if (!segmented) return loadFile()
        try { manifestTmp.delete() } catch (_: Exception) {}
        if (eraseMark.exists()) finishErase()
        legacyMerged = false
        var unusable = false
        if (manifestFile.exists()) {
            when (val s = readSegments()) {
                is SegRead.Locked -> { state = State.LOCKED; return state }
                is SegRead.Transient -> { state = State.UNREADABLE; return state }   // retried at the next save or field start; what is counted meanwhile is merged below by the load that works
                is SegRead.Ok -> {
                    val matches = copyMatches(s.manifest)
                    if (matches == null) { state = State.UNREADABLE; return state }
                    if (matches) { if (adopt(s)) return state }
                    else {
                        // the complete copy was written by something else since (a build without segments after a downgrade): it is the newer state if it reads
                        loadFile()
                        if (legacyMerged || state != State.READY) return state
                        if (adopt(s)) return state                       // the copy was cut off or unreadable (it is set aside): the segments are all there is
                    }
                }
                SegRead.Unusable -> unusable = true   // the complete copy is read below: nothing is lost but what came after it
            }
        }
        val st = loadFile()
        // counted (store_bad) only when the copy was read instead and the next save replaces the set: while nothing can be read, every attempt (a field start asks again) would count the same files again
        if (unusable && st == State.READY) try { onBadFile?.invoke() } catch (_: Throwable) {}
        return st
    }

    /** the complete file (the only file of a store without segments, the copy of one with): the part of [load] that has always been there */
    private fun loadFile(): State {
        if (!file.exists()) { state = State.READY; savedChanges = -1; keyKind = null; return state }
        val blob = try { file.readBytes() } catch (_: Exception) { state = State.UNREADABLE; return state }
        val kind: KeyKind
        val headerLength: Int
        when {
            blob.size >= 5 && blob.copyOfRange(0, 4).contentEquals(HEADER_V2) && blob[4].toInt() in 0..1 -> { kind = KeyKind.values()[blob[4].toInt()]; headerLength = 5 }
            blob.size >= 4 && blob.copyOfRange(0, 4).contentEquals(HEADER_V1) -> { kind = KeyKind.LOCKED; headerLength = 4 }
            else -> return quarantine()   // decrypts nothing we know: set it aside so that saving can go on
        }
        var result = cipher.decrypt(blob.copyOfRange(headerLength, blob.size), blob.copyOfRange(0, headerLength), kind)
        // a file of the LOCKED key on a phone that no longer has a lock screen: that key is gone for good
        if (kind == KeyKind.LOCKED && !cipher.isDeviceSecure() && (result is DecryptResult.Failed || result is DecryptResult.Locked)) result = DecryptResult.KeyLost
        when (result) {
            is DecryptResult.Ok -> {
                val merged = try { payload.mergeOlder(result.plain) } catch (_: Exception) { false }
                if (!merged) return quarantine()
                fileBytes = blob.size.toLong()
                keyKind = kind
                savedChanges = -1
                state = State.READY
                legacyMerged = true
                if (segmented) { segFullSha = Segments.hex(Segments.sha256(blob)); segFullAt = file.lastModified(); segKey = null; segNames = emptySet() }   // this file is the copy until the first save makes segments
            }
            DecryptResult.Locked -> state = State.LOCKED
            DecryptResult.KeyLost -> {
                var n = 1
                var aside = File(file.path + ".lost-$n")
                while (aside.exists()) { n++; aside = File(file.path + ".lost-$n") }
                if (file.renameTo(aside)) {
                    keyLostFile = aside; state = State.READY; savedChanges = -1; keyKind = null
                    try { cipher.deleteKey(kind) } catch (_: Exception) {}
                } else state = State.UNREADABLE
            }
            DecryptResult.Failed -> state = State.UNREADABLE
        }
        return state
    }

    /**
     * The file has a bad header or decrypted but cannot be parsed or merged: it can never be read, and keeping it would stop all saving. It is renamed to
     * NAME.bad-TIME (the last [KEEP_BAD] such files are kept), a fresh store starts and the health counter store_bad is told. If the rename fails the file stays and the state is UNREADABLE.
     */
    private fun quarantine(): State {
        val dir = file.parentFile ?: return State.UNREADABLE.also { state = it }
        var stamp = wallNow()
        var aside = File(dir, file.name + BAD + stamp)
        while (aside.exists()) { stamp++; aside = File(dir, file.name + BAD + stamp) }
        if (!file.renameTo(aside)) { state = State.UNREADABLE; return state }
        pruneBad(dir, file.name)
        savedChanges = -1; keyKind = null; fileBytes = 0
        state = State.READY
        try { onBadFile?.invoke() } catch (_: Throwable) {}
        return state
    }

    /** The key a save would use now. */
    private fun wantedKind() = if (cipher.isDeviceSecure()) KeyKind.LOCKED else KeyKind.OPEN

    /** whether there is something to write (changed since the last write) */
    @Synchronized fun dirty(): Boolean = state == State.READY && payload.changeCount() != savedChanges

    /** Saves if something changed (or the file needs another key) and at least [minIntervalMs] passed (or [force]). Returns true if a file was written. */
    @Synchronized fun save(force: Boolean = false, minIntervalMs: Long = 60_000): Boolean {
        val wrote = saveInner(force, minIntervalMs)
        onSaveCall?.let { try { it(file.name, force, minIntervalMs, wrote) } catch (_: Throwable) {} }
        return wrote
    }

    private fun saveInner(force: Boolean, minIntervalMs: Long): Boolean {
        if (state != State.READY) {
            // maybe the device has been unlocked since; try to read again, then fall through to saving
            if (state == State.UNREADABLE && !force && lastLoadTryMs != Long.MIN_VALUE && now() - lastLoadTryMs < RETRY_UNREADABLE_MS) return false
            if (load() != State.READY) return false
        }
        if (!isUnlocked()) return false
        val wanted = try { wantedKind() } catch (_: Throwable) { KeyKind.OPEN }
        val previous = keyKind
        val rekey = previous != null && previous != wanted
        val changes = payload.changeCount()
        if (changes == savedChanges && !rekey && lastError == null) return false
        if (!force && lastSaveMs != Long.MIN_VALUE && now() - lastSaveMs < minIntervalMs) return false
        return try {
            if (segmented) { saveSegments(wanted, previous, changes); return true }
            val plain = payload.encode()
            val header = header(wanted)
            val blob = header + cipher.encrypt(plain, header, wanted)
            file.parentFile?.mkdirs()
            val phase = onSavePhase
            FileOutputStream(tmp).use { o ->
                phase?.invoke(file.name, "tmp_open")
                val h = blob.size / 2
                o.write(blob, 0, h); phase?.invoke(file.name, "tmp_half")
                o.write(blob, h, blob.size - h); o.fd.sync()
            }
            phase?.invoke(file.name, "tmp_full")
            if (!tmp.renameTo(file)) { tmp.delete(); throw IOException("could not replace the file") } // rename replaces atomically on Android's file systems
            savedChanges = changes; lastSaveMs = now(); lastSavedWallMs = wallNow(); fileBytes = blob.size.toLong()
            keyKind = wanted; lastError = null
            // what the other key protected is now in the new file
            if (previous != null && previous != wanted) try { cipher.deleteKey(previous) } catch (_: Exception) {}
            true
        } catch (e: Throwable) {
            try { tmp.delete() } catch (_: Exception) {}
            fail(e)
            false
        }
    }

    /**
     * A save of a store with segments. Order (a kill at any point leaves the old set or the new one, never a mix): 1. the segments that are not on disk yet, each under its own new name
     * (tmp, fsync, rename; nothing refers to them yet); 2. the complete copy in the old format, when it is due (never written, [FULL_COPY_MS] old, or the key kind changed: the old
     * key is deleted below and the copy must not need it); 3. the manifest, replaced atomically: from that rename on the new set is the store; 4. the segments the new manifest does not
     * name are deleted (a kill before this leaves unused files, removed by the next save).
     */
    private fun saveSegments(wanted: KeyKind, previous: KeyKind?, changes: Long) {
        val written = ArrayList<File>()
        try { saveSegmentsInner(wanted, previous, changes, written) } catch (e: Throwable) {
            // a failed save leaves no new segment behind (the ones of the manifest on disk stay)
            for (f in written) if (f.name.removePrefix(segPrefix) !in segNames) try { f.delete() } catch (_: Exception) {}
            try { manifestTmp.delete() } catch (_: Exception) {}
            file.parentFile?.listFiles()?.filter { it.name.startsWith(segPrefix) && it.name.endsWith(".tmp") }?.forEach { try { it.delete() } catch (_: Exception) {} }
            throw e
        }
    }

    private fun saveSegmentsInner(wanted: KeyKind, previous: KeyKind?, changes: Long, written: MutableList<File>) {
        val members = (payload as SegmentedPayload).encodeMembers()
        val key = segKey ?: Segments.newKey()
        val keyId = Segments.keyId(key)
        val mh = Segments.manifestHeader(wanted)
        val wrapped = cipher.encrypt(key, mh, wanted)   // first: a key that cannot be used fails the save before a byte is written
        val dir = file.parentFile
        dir?.mkdirs()
        val phase = onSavePhase
        val entries = ArrayList<Segments.Entry>(members.size)
        val seen = HashSet<String>()
        for (m in members) {
            val name = Segments.nameOf(keyId, m)
            entries.add(Segments.Entry(name, m.size))
            if (!seen.add(name)) continue
            val f = segFile(name)
            if (f.exists() && name in segNames) continue
            val sealed = Segments.seal(m, key, Segments.segmentAad(name))
            val t = File(f.path + ".tmp")
            FileOutputStream(t).use { o -> o.write(sealed); o.fd.sync() }
            if (!t.renameTo(f)) { t.delete(); throw IOException("could not write a segment") }
            bytesWritten += sealed.size
            written.add(f)
            phase?.invoke(file.name, "seg_written")
        }
        val wall = wallNow()
        var fullSha = segFullSha; var fullAt = segFullAt
        val rekey = previous != null && previous != wanted
        if (rekey || fullSha == "-" || !file.exists() || wall - fullAt >= FULL_COPY_MS || wall < fullAt) {
            val all = ByteArrayOutputStream(members.sumOf { it.size } + 16)
            for (m in members) all.write(m)
            val header = header(wanted)
            val blob = header + cipher.encrypt(all.toByteArray(), header, wanted)
            writeAtomic(file, tmp, blob, false)
            fullSha = Segments.hex(Segments.sha256(blob)); fullAt = wall
            fullCopies++
            phase?.invoke(file.name, "full_written")
        }
        val gen = segGen + 1
        val mf = Segments.Manifest(gen, wanted, fullAt, fullSha, keyId, entries)
        val body = Segments.seal(Segments.manifestText(mf), key, mh)
        val blob = mh + byteArrayOf((wrapped.size shr 8).toByte(), wrapped.size.toByte()) + wrapped + body
        writeAtomic(manifestFile, manifestTmp, blob, true)
        phase?.invoke(file.name, "manifest_written")
        segKey = key; segNames = seen; segGen = gen; segFullSha = fullSha; segFullAt = fullAt
        savedChanges = changes; lastSaveMs = now(); lastSavedWallMs = wall; fileBytes = entries.sumOf { it.length }.toLong() + blob.size
        keyKind = wanted; lastError = null
        deleteSegments(seen)
        // what the other key protected is now in the new manifest and the new copy
        if (previous != null && previous != wanted) try { cipher.deleteKey(previous) } catch (_: Exception) {}
    }

    private fun fail(e: Throwable) {
        val reason = reasonOf(e)
        lastError = reason
        saveFailures++
        try { onSaveFailed?.invoke(reason) } catch (_: Throwable) {}
    }

    enum class ImportResult {
        /** merged and saved */ IMPORTED,
        /** merged in memory, the save failed (it is retried like any save) */ IMPORTED_UNSAVED,
        /** the store has not been read yet (locked or unreadable): nothing changed */ NOT_READY,
        /** [bytes] cannot be parsed: nothing changed */ INVALID,
    }

    /** Adds [bytes] (what [transportBytes] of another store wrote) below everything in memory and saves; never replaces newer data. */
    @Synchronized fun importOlder(bytes: ByteArray): ImportResult {
        if (state != State.READY) return ImportResult.NOT_READY
        if (!payload.mergeOlder(bytes)) return ImportResult.INVALID
        return if (save(force = true, minIntervalMs = 0)) ImportResult.IMPORTED else ImportResult.IMPORTED_UNSAVED
    }

    /** The learned part of the content for the backup copy or file (see [StorePayload.encodeForTransport]); only meaningful when [state] is READY. */
    fun transportBytes(): ByteArray? = payload.encodeForTransport()

    /** Deletes the file and everything in memory. */
    @Synchronized fun erase() {
        payload.clear()
        if (segmented) {
            // the mark first (atomic): a kill after it is finished by the next load, a kill before it erased nothing yet
            try { if (manifestFile.exists()) manifestFile.renameTo(eraseMark) else eraseMark.createNewFile() } catch (_: Exception) {}
            finishErase()
            segKey = null; segNames = emptySet(); segFullSha = "-"; segFullAt = 0L
        }
        try { file.delete(); tmp.delete() } catch (_: Exception) {}
        keyLostFile?.let { try { it.delete() } catch (_: Exception) {} }
        keyLostFile = null
        // the files set aside earlier (unreadable ones, ones whose key is lost) are statistics too: "erase" leaves nothing of the store on the phone
        file.parentFile?.listFiles()?.forEach { f -> if (f.name.startsWith(file.name + BAD) || f.name.startsWith(file.name + ".lost-")) try { f.delete() } catch (_: Exception) {} }
        savedChanges = -1; fileBytes = 0; keyKind = null
        if (state != State.LOCKED) state = State.READY
    }

    companion object {
        const val RETRY_UNREADABLE_MS = 600_000L
        /** how old the complete copy in the old format may get before a save writes it again (a build without segments, after a downgrade, loses at most this much) */
        const val FULL_COPY_MS = 30 * 60_000L
        private const val BAD = ".bad-"
        /** how many NAME.bad-TIME files a store keeps */
        const val KEEP_BAD = 2
        /** called when a file was set aside as unreadable (the health counter store_bad); set once by VbCollect */
        @Volatile @JvmField var onBadFile: (() -> Unit)? = null

        /** deletes all but the newest [KEEP_BAD] files NAME.bad-TIME in [dir] (newest: the largest TIME) */
        fun pruneBad(dir: File, name: String) {
            val prefix = name + BAD
            val bad = dir.listFiles()?.filter { it.name.startsWith(prefix) && it.name.substring(prefix.length).toLongOrNull() != null }
                ?.sortedBy { it.name.substring(prefix.length).toLong() } ?: return
            for (f in bad.dropLast(KEEP_BAD)) try { f.delete() } catch (_: Exception) {}
        }
        /** the test hook's observer of every save call: (file name, force, minimum interval, a file was written); null: off */
        @Volatile @JvmField var onSaveCall: ((String, Boolean, Long, Boolean) -> Unit)? = null
        /** the test hook's observer of the phases of a save (file name, "tmp_open" / "tmp_half" / "tmp_full" before the rename); it may stall to widen the window; null: off */
        @Volatile @JvmField var onSavePhase: ((String, String) -> Unit)? = null
        val HEADER_V1 = byteArrayOf('V'.code.toByte(), 'B'.code.toByte(), 'C'.code.toByte(), 1)
        val HEADER_V2 = byteArrayOf('V'.code.toByte(), 'B'.code.toByte(), 'C'.code.toByte(), 2)
        fun header(kind: KeyKind): ByteArray = HEADER_V2 + kind.ordinal.toByte()

        /** A short, text-free reason for the status line and the warning. */
        fun reasonOf(e: Throwable): String = when (e) {
            is GeneralSecurityException -> "encryption key unavailable"
            is IOException -> "file could not be written"
            is OutOfMemoryError -> "out of memory"
            else -> if (e.message?.contains("key", ignoreCase = true) == true) "encryption key unavailable" else "error ${e.javaClass.simpleName}"
        }

        fun gzip(b: ByteArray): ByteArray {
            val o = ByteArrayOutputStream(b.size / 4 + 64)
            GZIPOutputStream(o).use { it.write(b) }
            return o.toByteArray()
        }

        fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }
    }
}
