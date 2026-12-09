// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import helium314.keyboard.settings.preferences.isBackupFile
import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The backup file the person makes leaves the clipboard history out, as the cloud backup does. */
class BackupZipNoClipboardTest {
    @Test fun clipFilesAreNotBackedUp() {
        assertFalse(isBackupFile("clipboard/1234.png"))
        assertFalse(isBackupFile("clipboard/sub/clip.txt"))
        assertTrue(isBackupFile("blacklists/en.txt"))
        assertTrue(isBackupFile("UserHistoryDictionary.en.dict/UserHistoryDictionary.en.body"))
        assertTrue(isBackupFile("custom_background_image.png"))
    }

    @Test fun theBackupWriterDoesNotAddTheClipboardDatabase() {
        val src = listOf("app/src/main/java", "src/main/java").map { File(it, "helium314/keyboard/settings/preferences/BackupRestorePreference.kt") }.first { it.isFile }.readText()
        val writer = src.substringAfter("private fun backupLauncher").substringBefore("private fun restoreLauncher")
        assertFalse(writer.contains("Database.NAME"), "the backup writer must not put the clipboard database into the zip")
        assertFalse(writer.contains("getDatabasePath"), "the backup writer must not read the clipboard database")
    }
}
