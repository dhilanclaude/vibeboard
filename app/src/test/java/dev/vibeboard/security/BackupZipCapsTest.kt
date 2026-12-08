// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.security

import helium314.keyboard.settings.preferences.checkBackupEntryCount
import helium314.keyboard.settings.preferences.readSettingsEntry
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

/** The small settings files of a backup are read with a size cap, and a backup with a silly number of entries is refused. */
class BackupZipCapsTest {
    private fun zipOf(name: String, size: Int): ZipInputStream {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { z -> z.putNextEntry(ZipEntry(name)); z.write(ByteArray(size) { 'a'.code.toByte() }); z.closeEntry() }
        return ZipInputStream(ByteArrayInputStream(bos.toByteArray())).also { it.nextEntry }
    }

    @Test fun aSmallEntryIsReadWhole() {
        assertContentEquals(ByteArray(900) { 'a'.code.toByte() }, readSettingsEntry(zipOf("preferences.json", 900), 1000))
        assertContentEquals(ByteArray(1000) { 'a'.code.toByte() }, readSettingsEntry(zipOf("preferences.json", 1000), 1000))
    }

    @Test fun anOversizedEntryIsRefused() {
        assertFailsWith<Exception> { readSettingsEntry(zipOf("preferences.json", 5000), 1000) }
        assertFailsWith<Exception> { readSettingsEntry(zipOf("protected_preferences.json", 1001), 1000) }
    }

    @Test fun tooManyEntriesAreRefused() {
        checkBackupEntryCount(5, 5)
        assertFailsWith<Exception> { checkBackupEntryCount(6, 5) }
    }
}
