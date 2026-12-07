// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.typing.LearnedCapitals
import helium314.keyboard.settings.preferences.parseSettingsLines
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The user-made backup zip restored onto the phone that made it, and the settings file of a zip that is damaged. */
class BackupZipSamePhoneTest {
    private var clock = 1_000_000L

    @Test fun aZipRestoredOnTheSamePhoneAfterErasingBringsTheLearnedDataBack() {
        val root = createTempDirectory("vbzip").toFile()
        try {
            val caps = LearnedCapitals.CapsModel()
            val store = SecureStore(File(root, "files/vibeboard/caps.bin"), FakeCipher(), caps, { clock }, { true })
            val dir = File(root, "files/vb_backup")
            val transport = BackupTransport(dir, File(root, "nobackup/vb_backup_id"), { true }, { clock })
            repeat(4) { caps.observe("nasa", "NASA", createIfMissing = true) }
            store.load()
            assertEquals("NASA", caps.learnedForm("nasa"))
            val entries = assertNotNull(BackupZip.entriesOf(mapOf(BackupTransport.Part.CAPS to store.transportBytes()!!), transport))
            caps.clear(); store.save(force = true, minIntervalMs = 0)
            assertEquals(null, caps.learnedForm("nasa"))
            for ((name, bytes) in entries) assertTrue(BackupZip.restoreInto(dir, name, bytes.inputStream()), name)
            transport.importPending(BackupTransport.Part.CAPS, store)
            assertEquals("NASA", caps.learnedForm("nasa"), "the zip's copy carried this phone's own instance id and was taken for the phone's own automatic copy")
        } finally { root.deleteRecursively() }
    }

    @Test fun thePhonesOwnAutomaticCopyIsStillNotImportedAndOnlyCopiesAreChanged() {
        val root = createTempDirectory("vbzip2").toFile()
        try {
            val caps = LearnedCapitals.CapsModel()
            val store = SecureStore(File(root, "files/vibeboard/caps.bin"), FakeCipher(), caps, { clock }, { true })
            val dir = File(root, "files/vb_backup")
            val transport = BackupTransport(dir, File(root, "nobackup/vb_backup_id"), { true }, { clock })
            repeat(4) { caps.observe("nasa", "NASA", createIfMissing = true) }
            store.load()
            assertTrue(transport.write(BackupTransport.Part.CAPS, store.transportBytes()!!))
            assertFalse(transport.importPending(BackupTransport.Part.CAPS, store), "an automatic copy of this phone is left alone")
            val notACopy = "plain text".toByteArray()
            assertContentEquals(notACopy, BackupTransport.asForeignCopy(notACopy))
        } finally { root.deleteRecursively() }
    }

    @Test fun aDamagedSettingsFileIsRefusedBeforeAnythingIsCleared() {
        assertNull(parseSettingsLines(listOf("boolean settings", "{\"a\":tru")))
        assertNull(parseSettingsLines(listOf("boolean settings")))
        assertNull(parseSettingsLines(listOf("int settings", "{\"a\":99999999999}")))
        val ok = assertNotNull(parseSettingsLines(listOf("boolean settings", "{\"a\":true}", "int settings", "{\"vb_test_x\":1,\"b\":2}", "string settings", "{\"c\":\"x\"}")))
        assertEquals(mapOf<String, Any>("a" to true, "b" to 2, "c" to "x"), ok.values)
    }
}
