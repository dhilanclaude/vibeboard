// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import dev.vibeboard.collect.BackupTransport
import dev.vibeboard.collect.FakeCipher
import dev.vibeboard.collect.SecureStore
import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.personal.PersonalParams
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The store's file: encrypted round trip, nothing read or written while locked, forget-by-time on disk, the backup copy. Synthetic words only. */
class PersonalStoreFileTest {
    private val dir: File = Files.createTempDirectory("vbpersonal").toFile()
    private var locked = false
    private val params = PersonalParams(halfLifeWords = Double.POSITIVE_INFINITY)

    private fun store(m: PersonalModel, cipher: FakeCipher, name: String = "personal.bin") =
        SecureStore(File(dir, name), cipher, PersonalPayload(m), { 0L }, { !locked })

    private fun learn(m: PersonalModel, text: String, hour: Long) {
        val w = text.split(' ')
        for (i in w.indices) m.observe(w[i], w.getOrNull(i - 1), w.getOrNull(i - 2), hour)
    }

    @Test fun roundTripIsEncryptedAndExact() {
        val cipher = FakeCipher()
        val m = PersonalModel(params)
        val st = store(m, cipher)
        assertEquals(SecureStore.State.READY, st.load())
        learn(m, "quiet purple lanterns glow", 100); learn(m, "quiet purple lanterns fade", 101)
        assertTrue(st.save(force = true, minIntervalMs = 0))
        val bytes = File(dir, "personal.bin").readBytes()
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("lantern"), "never in plain text on disk")
        val m2 = PersonalModel(params)
        assertEquals(SecureStore.State.READY, store(m2, cipher).load())
        assertEquals(2.0, m2.countOf("lanterns", "purple", "quiet"), 1e-6)
        assertEquals(setOf(100L, 101L), m2.bucketHours())     // the file keeps the hourly buckets (forget by time works after a restart)
        m2.forgetSince(101)
        assertEquals(1.0, m2.countOf("lanterns", "purple", "quiet"), 1e-6)
        assertEquals(0.0, m2.countOf("fade"))
    }

    @Test fun nothingIsReadOrWrittenWhileLocked() {
        val cipher = FakeCipher()
        val m = PersonalModel(params)
        val st = store(m, cipher)
        st.load(); learn(m, "alpha beta gamma", 5); st.save(force = true, minIntervalMs = 0)
        val before = File(dir, "personal.bin").readBytes()
        locked = true
        learn(m, "delta epsilon", 6)
        assertFalse(st.save(force = true, minIntervalMs = 0))
        assertTrue(before.contentEquals(File(dir, "personal.bin").readBytes()))
        val m2 = PersonalModel(params)
        assertEquals(SecureStore.State.LOCKED, store(m2, cipher).load())
        assertTrue(m2.isEmpty())
        locked = false
        assertTrue(st.save(force = true, minIntervalMs = 0))
        val m3 = PersonalModel(params)
        store(m3, cipher).load()
        assertEquals(1.0, m3.countOf("epsilon", "delta"), 1e-6)
    }

    @Test fun backupCopyCarriesTheTablesOnlyAndMergesBelow() {
        val cipher = FakeCipher()
        val m = PersonalModel(params)
        val st = store(m, cipher)
        st.load(); learn(m, "seven silver swans", 10); learn(m, "seven silver swans", 11)
        st.save(force = true, minIntervalMs = 0)
        val copy = st.transportBytes()!!
        // another phone: its own store, the copy merged under what it has
        val other = PersonalModel(params)
        val st2 = store(other, FakeCipher(), "other.bin")
        st2.load(); learn(other, "seven silver keys", 50)
        assertEquals(SecureStore.ImportResult.IMPORTED, st2.importOlder(copy))
        assertEquals(3.0, other.countOf("silver", "seven"), 1e-6)
        assertEquals(2.0, other.countOf("swans", "silver", "seven"), 1e-6)
        assertEquals(setOf(50L), other.bucketHours(), "the copy has no hourly buckets: forgetting the last hour here never touches imported counts")
        // the copy is a part of the opt-in backup like the others
        val transport = BackupTransport(File(dir, "bk"), File(dir, "id"), { true })
        assertTrue(transport.write(BackupTransport.Part.PERSONAL, copy))
        transport.sync(BackupTransport.Part.PERSONAL, st)
        assertTrue(transport.exists(BackupTransport.Part.PERSONAL))
        val off = BackupTransport(File(dir, "bk"), File(dir, "id"), { false })
        off.afterLoad(BackupTransport.Part.PERSONAL, st)
        assertFalse(off.exists(BackupTransport.Part.PERSONAL), "switched off: the copy is deleted")
    }

    @Test fun eraseRemovesFileAndMemory() {
        val cipher = FakeCipher()
        val m = PersonalModel(params)
        val st = store(m, cipher)
        st.load(); learn(m, "one two three", 1); st.save(force = true, minIntervalMs = 0)
        st.erase()
        assertTrue(m.isEmpty())
        assertFalse(File(dir, "personal.bin").exists())
    }
}
