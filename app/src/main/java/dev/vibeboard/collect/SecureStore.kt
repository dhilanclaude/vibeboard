// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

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

/** Authenticated encryption of one blob. [aad] is authenticated but not stored. A fresh IV must be used for every encrypt. */
interface BlobCipher {
    fun encrypt(plain: ByteArray, aad: ByteArray): ByteArray // returns iv + ciphertext (tag included)
    fun decrypt(blob: ByteArray, aad: ByteArray): DecryptResult
}

/**
 * The collected data on disk: credential-encrypted app-private file, AES-256-GCM through a [BlobCipher] (Android Keystore
 * key that needs an unlocked device in production).
 *
 * File layout: "VBC" 0x01 (magic and version, also the AAD), 12-byte IV, ciphertext (GCM tag at the end) of gzip(JSON of [CollectCodec]).
 *
 * Rules: reading while locked or any decryption failure never deletes or overwrites the file; new data stays in
 * [data] (memory) and is merged when a later [load] succeeds. Only when the key is permanently gone the file is renamed
 * aside and a new one started. Saves go to a temporary file that atomically replaces the real one. Nothing is saved
 * before the file has been read successfully (or is known not to exist while storage is unlocked).
 *
 * All I/O is blocking: call from a background thread.
 */
class SecureStore(
    private val file: File,
    private val cipher: BlobCipher,
    val data: CollectData,
    private val day: () -> Long,
    private val now: () -> Long,
    /** false while credential-encrypted storage cannot be read (a missing file then proves nothing) */
    private val isUnlocked: () -> Boolean = { true },
) {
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
    @Volatile var fileBytes = 0L; private set
    private var savedChanges = -1L
    private var lastLoadTryMs = Long.MIN_VALUE
    private val tmp = File(file.path + ".tmp")

    /** Reads the file and merges its content below what has been counted since start. Safe to call repeatedly. */
    @Synchronized fun load(): State {
        if (state == State.READY) return state
        lastLoadTryMs = now()
        if (!isUnlocked()) { state = State.LOCKED; return state }
        try { tmp.delete() } catch (_: Exception) {}
        if (!file.exists()) { state = State.READY; savedChanges = -1; return state }
        val blob = try { file.readBytes() } catch (_: Exception) { state = State.UNREADABLE; return state }
        if (blob.size < 6 || !blob.copyOfRange(0, 4).contentEquals(HEADER)) { state = State.UNREADABLE; return state }
        when (val r = cipher.decrypt(blob.copyOfRange(4, blob.size), HEADER)) {
            is DecryptResult.Ok -> {
                val disk = try { CollectCodec.fromText(gunzip(r.plain).toString(Charsets.UTF_8), day) } catch (_: Exception) { null }
                if (disk == null) { state = State.UNREADABLE; return state }
                data.mergeOlder(disk)
                fileBytes = blob.size.toLong()
                savedChanges = -1
                state = State.READY
            }
            DecryptResult.Locked -> state = State.LOCKED
            DecryptResult.KeyLost -> {
                var n = 1
                var aside = File(file.path + ".lost-$n")
                while (aside.exists()) { n++; aside = File(file.path + ".lost-$n") }
                if (file.renameTo(aside)) { keyLostFile = aside; state = State.READY; savedChanges = -1 } else state = State.UNREADABLE
            }
            DecryptResult.Failed -> state = State.UNREADABLE
        }
        return state
    }

    /** Saves if something changed and at least [minIntervalMs] passed (or [force]). Returns true if a file was written. */
    @Synchronized fun save(force: Boolean = false, minIntervalMs: Long = 60_000): Boolean {
        if (state != State.READY) {
            // maybe the device has been unlocked since; try to read again, then fall through to saving
            if (state == State.UNREADABLE && !force && lastLoadTryMs != Long.MIN_VALUE && now() - lastLoadTryMs < RETRY_UNREADABLE_MS) return false
            if (load() != State.READY) return false
        }
        if (!isUnlocked()) return false
        val changes = data.changeCount()
        if (changes == savedChanges) return false
        if (!force && lastSaveMs != Long.MIN_VALUE && now() - lastSaveMs < minIntervalMs) return false
        return try {
            val plain = gzip(CollectCodec.toText(data).toByteArray(Charsets.UTF_8))
            val blob = HEADER + cipher.encrypt(plain, HEADER)
            file.parentFile?.mkdirs()
            FileOutputStream(tmp).use { it.write(blob); it.fd.sync() }
            if (!tmp.renameTo(file)) { tmp.delete(); return false } // rename replaces atomically on Android's file systems
            savedChanges = changes; lastSaveMs = now(); fileBytes = blob.size.toLong()
            true
        } catch (_: Throwable) {
            try { tmp.delete() } catch (_: Exception) {}
            false
        }
    }

    /** Deletes the file and everything in memory. */
    @Synchronized fun erase() {
        data.clear()
        try { file.delete(); tmp.delete() } catch (_: Exception) {}
        keyLostFile?.let { try { it.delete() } catch (_: Exception) {} }
        keyLostFile = null
        savedChanges = -1; fileBytes = 0
        if (state != State.LOCKED) state = State.READY
    }

    companion object {
        const val RETRY_UNREADABLE_MS = 600_000L
        val HEADER = byteArrayOf('V'.code.toByte(), 'B'.code.toByte(), 'C'.code.toByte(), 1)

        fun gzip(b: ByteArray): ByteArray {
            val o = ByteArrayOutputStream(b.size / 4 + 64)
            GZIPOutputStream(o).use { it.write(b) }
            return o.toByteArray()
        }

        fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }
    }
}
