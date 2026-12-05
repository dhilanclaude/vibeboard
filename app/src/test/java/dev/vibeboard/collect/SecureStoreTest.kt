// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * AES-GCM like the production cipher, with one key per [KeyKind] and switches that simulate a locked device, a lost key,
 * a phone without lock screen (the LOCKED key cannot be created then, as in the Keystore) or any failure to encrypt.
 */
class FakeCipher : BlobCipher {
    var mode = DecryptMode.NORMAL
    enum class DecryptMode { NORMAL, LOCKED, KEY_LOST, FAILED }
    /** the phone has a secure lock screen */
    var secure = true
    /** keys that exist in the fake keystore */
    val keys = mutableSetOf<KeyKind>()
    /** every encrypt with the LOCKED key fails (a lock screen reported but the key unusable) */
    var lockedUnusable = false
    var failEncrypt: Exception? = null
    private val rnd = SecureRandom()
    var encrypts = 0

    private fun key(kind: KeyKind) = SecretKeySpec(ByteArray(32) { (it + 7 * kind.ordinal).toByte() }, "AES")
    override fun isDeviceSecure() = secure
    override fun deleteKey(kind: KeyKind) { keys.remove(kind) }

    override fun encrypt(plain: ByteArray, aad: ByteArray, kind: KeyKind): ByteArray {
        failEncrypt?.let { throw it }
        if (kind == KeyKind.LOCKED && lockedUnusable) throw GeneralSecurityException("locked key unusable")
        if (kind !in keys) {
            if (kind == KeyKind.LOCKED && !secure) throw GeneralSecurityException("User ECDH key missing") // what the Keystore says
            keys.add(kind)
        }
        encrypts++
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key(kind), GCMParameterSpec(128, iv)); c.updateAAD(aad)
        return iv + c.doFinal(plain)
    }

    override fun decrypt(blob: ByteArray, aad: ByteArray, kind: KeyKind): DecryptResult {
        if (blob.size <= 12 + 16) return DecryptResult.Failed // like the real cipher: too short to be anything
        when (mode) {
            DecryptMode.LOCKED -> return DecryptResult.Locked
            DecryptMode.KEY_LOST -> return DecryptResult.KeyLost
            DecryptMode.FAILED -> return DecryptResult.Failed
            else -> {}
        }
        if (kind !in keys) return DecryptResult.KeyLost
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, key(kind), GCMParameterSpec(128, blob, 0, 12)); c.updateAAD(aad)
            DecryptResult.Ok(c.doFinal(blob, 12, blob.size - 12))
        } catch (e: Exception) { DecryptResult.Failed }
    }
}

class SecureStoreTest {
    private val week = 202647
    private val dir = createTempDirectory("vbstore").toFile()
    private val file = File(dir, "sub/collect.bin")
    private var clock = 1_000_000L
    private var unlocked = true
    private val cipher = FakeCipher()

    private fun newData() = CollectData(StatsStore(java.util.Random(1)), TimingLog { 20779L }, TuningLog { 20779L })
    private fun store(d: CollectData = newData()) = SecureStore(file, cipher, d, { 20779L }, { clock }, { unlocked })
    private fun fill(d: CollectData, taps: Int, seed: Long = 1) { val g = SyntheticTyper(seed); while (g.totalTaps < taps) g.typeWord(d.stats, week) }
    private fun letters(d: CollectData) = d.stats.cells.values.sumOf { it.n }

    @Test fun saveAndLoadRoundTrip() {
        val d = newData(); fill(d, 2000); d.timing.record("suggest", 3f, 1)
        val s = store(d)
        assertEquals(SecureStore.State.READY, s.load())          // no file yet
        assertTrue(s.save())
        val d2 = newData(); val s2 = store(d2)
        assertEquals(SecureStore.State.READY, s2.load())
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(d2))
    }

    @Test fun fileIsEncryptedVersionedAndUsesAFreshIvEveryTime() {
        val d = newData(); fill(d, 500)
        val s = store(d); s.load(); s.save()
        val a = file.readBytes()
        assertContentEquals(SecureStore.header(KeyKind.LOCKED), a.copyOfRange(0, 5))
        assertEquals(2, a[3].toInt()); assertEquals(0, a[4].toInt())
        assertFalse(String(a, Charsets.ISO_8859_1).contains("vibeboard-collect"))
        d.stats.count(week, "chars_typed")
        assertTrue(s.save(force = true))
        // the complete copy is not rewritten at every save: the manifest (its wrapped key's IV) and the segments are
        val m1 = File(file.path + ".m").readBytes()
        assertTrue(a.contentEquals(file.readBytes()))
        d.stats.count(week, "chars_typed")
        assertTrue(s.save(force = true))
        val m2 = File(file.path + ".m").readBytes()
        assertNotEquals(m1.copyOfRange(7, 19).toList(), m2.copyOfRange(7, 19).toList()) // IV
        for (f in file.parentFile.listFiles()!!) assertFalse(String(f.readBytes(), Charsets.ISO_8859_1).contains("vibeboard-collect"), f.name)
        assertEquals(4, cipher.encrypts)   // copy and manifest at the first save, the manifest at each later one
    }

    @Test fun savesAreThrottledAndSkippedWhenNothingChanged() {
        val d = newData(); fill(d, 300)
        val s = store(d); s.load()
        assertTrue(s.save())
        d.stats.count(week, "x")
        clock += 30_000; assertFalse(s.save())          // within a minute
        clock += 31_000; assertTrue(s.save())            // a minute passed
        clock += 120_000; assertFalse(s.save())          // nothing changed
        assertTrue(File(file.path + ".tmp").exists().not())
    }

    @Test fun tempFileFromACrashedWriteIsIgnoredAndCleaned() {
        val d = newData(); fill(d, 300)
        val s = store(d); s.load(); s.save()
        val good = file.readBytes()
        File(file.path + ".tmp").writeBytes(byteArrayOf(1, 2, 3))   // crash in the middle of a later save
        val d2 = newData(); val s2 = store(d2)
        assertEquals(SecureStore.State.READY, s2.load())
        assertEquals(letters(d), letters(d2))
        assertContentEquals(good, file.readBytes()); assertFalse(File(file.path + ".tmp").exists())
    }

    @Test fun lockedDeviceKeepsCountsInMemoryAndNeverTouchesTheFile() {
        val d0 = newData(); fill(d0, 1000)
        val s0 = store(d0); s0.load(); s0.save()
        val onDisk = file.readBytes(); val before = letters(d0)

        unlocked = false
        val d = newData(); val s = store(d)
        assertEquals(SecureStore.State.LOCKED, s.load())
        fill(d, 400, seed = 9)                            // typing while locked
        assertFalse(s.save(force = true))
        assertContentEquals(onDisk, file.readBytes())

        unlocked = true
        assertEquals(SecureStore.State.READY, s.load())    // merged: disk + what was counted meanwhile
        assertTrue(letters(d) > before)
        assertTrue(s.save(force = true))
        val d3 = newData(); store(d3).load()
        assertEquals(letters(d), letters(d3))
    }

    @Test fun cipherLockedAnswerAlsoKeepsTheFile() {
        val d0 = newData(); fill(d0, 500)
        val s0 = store(d0); s0.load(); s0.save()
        val onDisk = file.readBytes()
        cipher.mode = FakeCipher.DecryptMode.LOCKED
        val d = newData(); val s = store(d)
        assertEquals(SecureStore.State.LOCKED, s.load())
        d.stats.count(week, "x")
        assertFalse(s.save(force = true)); assertContentEquals(onDisk, file.readBytes())
        cipher.mode = FakeCipher.DecryptMode.NORMAL
        assertTrue(s.save(force = true))
        assertEquals(SecureStore.State.READY, s.state)
        assertEquals(letters(d0), letters(d))
        assertEquals(1L, d.stats.counter(week, "x"))
    }

    @Test fun damagedFileIsNeverOverwritten() {
        val d0 = newData(); fill(d0, 500)
        val s0 = store(d0); s0.load(); s0.save()
        val bytes = file.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
        file.writeBytes(bytes)
        val d = newData(); val s = store(d)
        assertEquals(SecureStore.State.UNREADABLE, s.load())
        d.stats.count(week, "x")
        clock += 10_000_000
        assertFalse(s.save()); assertFalse(s.save(force = true))
        assertContentEquals(bytes, file.readBytes())
        assertEquals(1L, d.stats.counter(week, "x"))      // still counting in memory
    }

    @Test fun wrongHeaderIsSetAsideAndTruncationIsUnreadableNotErased() {
        file.parentFile.mkdirs()
        file.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7))
        assertEquals(SecureStore.State.READY, store().load())   // set aside as .bad-TIME so that saving goes on (SecureStoreBadFileTest)
        assertFalse(file.exists())
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7), file.parentFile.listFiles()!!.single { it.name.contains(".bad-") }.readBytes())
        file.writeBytes(SecureStore.header(KeyKind.LOCKED) + ByteArray(5))
        assertEquals(SecureStore.State.UNREADABLE, store().load())
    }

    @Test fun lostKeyRenamesTheFileAsideAndStartsANewOne() {
        val d0 = newData(); fill(d0, 500)
        val s0 = store(d0); s0.load(); s0.save()
        val onDisk = file.readBytes()
        cipher.mode = FakeCipher.DecryptMode.KEY_LOST
        val d = newData(); val s = store(d)
        assertEquals(SecureStore.State.READY, s.load())
        val aside = assertNotNull(s.keyLostFile)
        assertContentEquals(onDisk, aside.readBytes()); assertFalse(file.exists())
        d.stats.count(week, "x")
        cipher.mode = FakeCipher.DecryptMode.NORMAL
        assertTrue(s.save(force = true))
        val d2 = newData(); store(d2).load()
        assertEquals(1L, d2.stats.counter(week, "x")); assertEquals(0.0, letters(d2))
        assertContentEquals(onDisk, aside.readBytes())
    }

    @Test fun nothingIsSavedBeforeTheFileWasRead() {
        val s = store(); s.data.stats.count(week, "x")
        unlocked = false
        assertFalse(s.save(force = true)); assertFalse(file.exists())
    }

    @Test fun eraseRemovesFileAndMemoryAndAllowsNewData() {
        val d = newData(); fill(d, 300)
        val s = store(d); s.load(); s.save()
        s.erase()
        assertFalse(file.exists()); assertTrue(d.isEmpty()); assertEquals(SecureStore.State.READY, s.state)
        d.stats.count(week, "y"); assertTrue(s.save(force = true))
    }

    @Test fun olderRingEventsComeFirstAfterMerge() {
        val d0 = newData()
        d0.tuning.finish(d0.tuning.begin(0, 1, emptyList()), TuningOutcome(-1, 0, false))
        val s0 = store(d0); s0.load(); s0.save()
        val d = newData(); d.tuning.finish(d.tuning.begin(0, 2, emptyList()), TuningOutcome(-1, 0, false))
        store(d).load()
        assertEquals(listOf(1, 2), d.tuning.ring.toList().map { it.typedLength })
    }

    // ---- a write soon after the last one is left to the batched save (the keyboard hiding or a field ending asks with a minimum interval)

    @Test fun aSaveTooSoonAfterTheLastOneWaitsAndTheStoreSaysItIsDirty() {
        val d = newData(); fill(d, 300)
        val s = store(d); s.load()
        assertTrue(s.dirty(), "the filled data is not on disk yet")
        assertTrue(s.save(minIntervalMs = 60_000))
        assertFalse(s.dirty())
        d.stats.count(202648, "x.y")
        assertTrue(s.dirty())
        clock += 30_000
        assertFalse(s.save(minIntervalMs = 60_000), "30 s after the last write: not again yet")
        assertTrue(s.dirty(), "and still to be written")
        clock += 31_000
        assertTrue(s.save(minIntervalMs = 60_000))
        assertFalse(s.dirty())
        assertFalse(s.save(minIntervalMs = 0), "nothing changed: no write at all")
    }

    // ---- which key: the lock screen decides

    private fun keyByte(f: File = file) = f.readBytes()[4].toInt()

    @Test fun noScreenLockSavesWithTheFallbackKeyAndLoadsAgain() {
        cipher.secure = false
        val d = newData(); fill(d, 800)
        val s = store(d); s.load()
        assertTrue(s.save())                                     // the LOCKED key cannot even be created here
        assertEquals(KeyKind.OPEN, s.keyKind); assertEquals(1, keyByte()); assertEquals(setOf(KeyKind.OPEN), cipher.keys)
        assertNull(s.lastError); assertTrue(s.lastSavedWallMs > 0); assertEquals(0L, s.saveFailures)
        val d2 = newData(); val s2 = store(d2)
        assertEquals(SecureStore.State.READY, s2.load()); assertEquals(KeyKind.OPEN, s2.keyKind)
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(d2))
    }

    @Test fun lockAddedReEncryptsWithTheLockedKeyAndDeletesTheOpenKey() {
        cipher.secure = false
        val d = newData(); fill(d, 600)
        val s = store(d); s.load(); assertTrue(s.save()); assertEquals(1, keyByte())
        cipher.secure = true
        d.stats.count(week, "x"); clock += 61_000
        assertTrue(s.save())
        assertEquals(KeyKind.LOCKED, s.keyKind); assertEquals(0, keyByte()); assertEquals(setOf(KeyKind.LOCKED), cipher.keys)
        val d2 = newData(); assertEquals(SecureStore.State.READY, store(d2).load())
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(d2))
    }

    @Test fun lockAddedReEncryptsEvenWhenNothingElseChanged() {
        cipher.secure = false
        val d = newData(); fill(d, 300)
        val s = store(d); s.load(); s.save()
        cipher.secure = true; clock += 61_000
        assertTrue(s.save()); assertEquals(0, keyByte()); assertEquals(setOf(KeyKind.LOCKED), cipher.keys)
        clock += 61_000
        assertFalse(s.save()) // nothing left to do
    }

    @Test fun lockRemovedKeepsTheOldFileAsideAndSavesNewDataWithTheOtherKey() {
        val d0 = newData(); fill(d0, 500)
        val s0 = store(d0); s0.load(); s0.save()
        val onDisk = file.readBytes()
        cipher.secure = false; cipher.keys.remove(KeyKind.LOCKED) // the system drops the key when the lock screen is removed
        val d = newData(); val s = store(d)
        assertEquals(SecureStore.State.READY, s.load())
        val aside = assertNotNull(s.keyLostFile); assertContentEquals(onDisk, aside.readBytes()); assertFalse(file.exists())
        d.stats.count(week, "x")
        assertTrue(s.save(force = true))
        assertEquals(KeyKind.OPEN, s.keyKind); assertEquals(1, keyByte())
        val d2 = newData(); store(d2).load()
        assertEquals(1L, d2.stats.counter(week, "x")); assertEquals(0.0, letters(d2))
        assertContentEquals(onDisk, aside.readBytes())
    }

    @Test fun lockedKeyThatFailsWithoutLockScreenCountsAsLostButWithOneItIsLeftAlone() {
        val d0 = newData(); fill(d0, 400)
        val s0 = store(d0); s0.load(); s0.save()
        val onDisk = file.readBytes()
        cipher.mode = FakeCipher.DecryptMode.FAILED
        // lock screen still there: unknown failure, the file is untouched
        assertEquals(SecureStore.State.UNREADABLE, store().load()); assertContentEquals(onDisk, file.readBytes())
        // no lock screen any more: the locked key cannot come back
        cipher.secure = false
        val s = store(); assertEquals(SecureStore.State.READY, s.load())
        assertContentEquals(onDisk, assertNotNull(s.keyLostFile).readBytes())
    }

    @Test fun version1FilesStillLoadAsLockedAndAreRewrittenInTheNewFormat() {
        val d0 = newData(); fill(d0, 400)
        cipher.keys.add(KeyKind.LOCKED)
        file.parentFile.mkdirs()
        file.writeBytes(SecureStore.HEADER_V1 + cipher.encrypt(CollectCodec.toGzip(d0), SecureStore.HEADER_V1, KeyKind.LOCKED))
        file.setLastModified(1000L)   // an old copy: the first save writes the complete file again, in the new format
        val d = newData(); val s = store(d)
        assertEquals(SecureStore.State.READY, s.load()); assertEquals(KeyKind.LOCKED, s.keyKind)
        assertEquals(CollectCodec.toText(d0), CollectCodec.toText(d))
        d.stats.count(week, "x"); assertTrue(s.save(force = true))
        assertContentEquals(SecureStore.header(KeyKind.LOCKED), file.readBytes().copyOfRange(0, 5))
    }

    // ---- failures are visible

    @Test fun aFailedSaveIsVisibleCountedAndRetried() {
        val d = newData(); fill(d, 300)
        val s = store(d); s.load()
        val reasons = ArrayList<String>(); s.onSaveFailed = { reasons.add(it) }
        cipher.failEncrypt = GeneralSecurityException("boom")
        assertFalse(s.save())
        assertEquals("encryption key unavailable", s.lastError); assertEquals(1L, s.saveFailures); assertEquals(listOf("encryption key unavailable"), reasons)
        assertFalse(file.exists()); assertFalse(File(file.path + ".tmp").exists()); assertEquals(0L, s.lastSavedWallMs)
        cipher.failEncrypt = null
        assertTrue(s.save())                                       // nothing changed, but the failure makes the retry due
        assertNull(s.lastError); assertTrue(s.lastSavedWallMs > 0); assertTrue(file.exists())
    }

    @Test fun aFailedLockedKeyIsRetriedWithTheFallbackWhenTheLockScreenIsGone() {
        cipher.lockedUnusable = true
        val d = newData(); fill(d, 300)
        val s = store(d); s.load()
        assertFalse(s.save()); assertNotNull(s.lastError); assertFalse(file.exists())
        cipher.secure = false                                      // the lock screen was removed meanwhile
        assertTrue(s.save())
        assertEquals(KeyKind.OPEN, s.keyKind); assertNull(s.lastError)
        assertEquals(1L, s.saveFailures)
    }

    @Test fun anIoFailureIsReportedWithAReason() {
        val d = newData(); fill(d, 100)
        val s = store(d); s.load()
        File(file.parentFile, "collect.bin.tmp").mkdirs()          // a directory where the temporary file should go
        assertFalse(s.save()); assertEquals("file could not be written", s.lastError)
    }

    @Test fun healthFollowsTheStoreForTheWarnings() {
        val s = store(newData()); s.load()
        assertEquals(SaveHealth.UNKNOWN, SaveWarningPolicy.healthOf(s))
        cipher.secure = false; s.data.stats.count(week, "x"); s.save()
        assertEquals(SaveHealth.SAVED_UNPROTECTED, SaveWarningPolicy.healthOf(s))
        cipher.secure = true; s.data.stats.count(week, "x"); clock += 61_000; s.save()
        assertEquals(SaveHealth.SAVED_PROTECTED, SaveWarningPolicy.healthOf(s))
        cipher.failEncrypt = GeneralSecurityException("x"); s.data.stats.count(week, "x"); clock += 61_000; s.save()
        assertEquals(SaveHealth.NOT_SAVED, SaveWarningPolicy.healthOf(s)); assertEquals("encryption key unavailable", SaveWarningPolicy.reasonOf(s))
    }

    // ---- the store is generic since the learned capitals use it too: files of the collected data are read and written unchanged

    /** a file as the store wrote it before it became generic: header, then the cipher over gzip(JSON), built here byte by byte */
    @Test fun fileWrittenByTheEarlierLayoutIsReadAndRewrittenIdentically() {
        val d = newData(); fill(d, 1500); d.timing.record("suggest", 3f, 1)
        val header = SecureStore.header(KeyKind.LOCKED)
        file.parentFile.mkdirs()
        file.writeBytes(header + cipher.encrypt(CollectCodec.toGzip(d), header, KeyKind.LOCKED))
        val d2 = newData(); val s = store(d2)
        assertEquals(SecureStore.State.READY, s.load())
        assertEquals(CollectCodec.toText(d), CollectCodec.toText(d2))
        d2.stats.count(week, "chars_typed")
        assertTrue(s.save(force = true))
        val d3 = newData(); store(d3).load()
        assertEquals(CollectCodec.toText(d2), CollectCodec.toText(d3))
        assertContentEquals(header, file.readBytes().copyOfRange(0, 5))
    }

    @Test fun anotherPayloadHasItsOwnFileAndIsNotTheCollectedData() {
        class Text(var s: String = "", var n: Long = 0) : StorePayload {
            override fun changeCount() = n
            override fun clear() { s = ""; n++ }
            override fun encode() = s.toByteArray()
            override fun mergeOlder(bytes: ByteArray): Boolean { s = String(bytes) + s; return true }
        }
        val other = File(dir, "sub/other.bin")
        val p = Text("abc", 1)
        val s = SecureStore(other, cipher, p, { clock })
        assertEquals(SecureStore.State.READY, s.load())
        assertTrue(s.save())
        val q = Text(); SecureStore(other, cipher, q, { clock }).load()
        assertEquals("abc", q.s)
        assertFalse(file.exists())
        s.erase()
        assertFalse(other.exists()); assertEquals("", p.s)
    }
}
