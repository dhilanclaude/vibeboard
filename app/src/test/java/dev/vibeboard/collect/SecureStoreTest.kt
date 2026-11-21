// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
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
import kotlin.test.assertTrue

/** AES-GCM like the production cipher, with a switch that simulates a locked device, a lost key or damaged data. */
class FakeCipher : BlobCipher {
    var mode = DecryptMode.NORMAL
    enum class DecryptMode { NORMAL, LOCKED, KEY_LOST }
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private val rnd = SecureRandom()
    var encrypts = 0

    override fun encrypt(plain: ByteArray, aad: ByteArray): ByteArray {
        encrypts++
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)); c.updateAAD(aad)
        return iv + c.doFinal(plain)
    }

    override fun decrypt(blob: ByteArray, aad: ByteArray): DecryptResult {
        when (mode) { DecryptMode.LOCKED -> return DecryptResult.Locked; DecryptMode.KEY_LOST -> return DecryptResult.KeyLost; else -> {} }
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, 12)); c.updateAAD(aad)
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
        assertContentEquals(SecureStore.HEADER, a.copyOfRange(0, 4))
        assertEquals(1, a[3].toInt())
        assertFalse(String(a, Charsets.ISO_8859_1).contains("vibeboard-collect"))
        d.stats.count(week, "chars_typed")
        assertTrue(s.save(force = true))
        val b = file.readBytes()
        assertNotEquals(a.copyOfRange(4, 16).toList(), b.copyOfRange(4, 16).toList()) // IV
        assertEquals(2, cipher.encrypts)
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

    @Test fun wrongHeaderAndTruncationAreUnreadableNotErased() {
        file.parentFile.mkdirs()
        file.writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7))
        assertEquals(SecureStore.State.UNREADABLE, store().load())
        assertContentEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7), file.readBytes())
        file.writeBytes(SecureStore.HEADER + ByteArray(5))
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
}
