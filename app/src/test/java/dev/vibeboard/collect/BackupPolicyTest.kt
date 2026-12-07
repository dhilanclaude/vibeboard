// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What an Android backup carries in each position of the switch "Include learned data in Android backup". */
class BackupPolicyTest {
    private val everyWhere = listOf(
        "shared_prefs/dev.vibeboard.keyboard_preferences.xml", "layouts/custom.1.json", "custom_background_image.png",
    )
    private val learnedOnly = listOf(
        "vb_backup/personal.vbt", "vb_backup/stats.vbt", "vb_backup/caps.vbt", "vb_backup/corrections.vbt", "vb_backup/learner.vbt",
        "UserHistoryDictionary.en_US.dict/UserHistoryDictionary.en_US.body", "dicts/en_US/user.dict", "blacklists/en.txt",
        "contacts.en_US.dict/contacts.en_US.body", "userunigram.en_US.dict/x.header", "apps.en_US.dict/x.body",
    )
    private val neverCarried = listOf("vibeboard/personal.bin", "vibeboard/collect.bin", "gesture_data/archive.zip",
        "clipboard/1.png", "clipboard/2.txt", "heliboard.db", "heliboard.db-journal", "heliboard.db-wal", "heliboard.db-shm",
    )
    private val clipboard = listOf("clipboard/1.png", "heliboard.db", "heliboard.db-journal", "heliboard.db-wal", "heliboard.db-shm")

    @Test fun onCarriesEverythingButTheEncryptedStoresAndTheModel() {
        for (p in everyWhere + learnedOnly) assertTrue(BackupPolicy.included(p, true), "on: $p")
        for (p in neverCarried) assertFalse(BackupPolicy.included(p, true), "on: $p")
    }

    @Test fun theModelIsCarriedOnlyByADeviceTransfer() {
        val models = listOf("llm/model.gguf", "llm/model.info", "llm2/model.gguf", "llm-swapped")
        for (on in listOf(true, false)) for (p in models) { assertFalse(BackupPolicy.included(p, on), "cloud, switch $on: $p"); assertTrue(BackupPolicy.included(p, on, deviceTransfer = true), "transfer, switch $on: $p") }
        for (p in listOf("vibeboard/personal.bin", "clipboard/1.png", "heliboard.db", "gesture_data/archive.zip")) assertFalse(BackupPolicy.included(p, true, deviceTransfer = true), "never: $p")
    }

    @Test fun offCarriesTheSettingsOnly() {
        for (p in everyWhere) assertTrue(BackupPolicy.included(p, false), "off: $p")
        for (p in learnedOnly + neverCarried) assertFalse(BackupPolicy.included(p, false), "off: $p")
    }

    @Test fun theClipboardIsNeverCarried() {
        for (on in listOf(true, false)) for (p in clipboard) assertFalse(BackupPolicy.included(p, on), "switch $on: $p")
    }

    @Test fun theSwitchIsReadAtBackupTime() {
        assertTrue(BackupPolicy.switchOn { true })
        assertFalse(BackupPolicy.switchOn { false })
        assertEquals(LearnedBackup.DEFAULT, BackupPolicy.switchOn { throw IllegalStateException("storage not readable") })
    }

    @Test fun theFilesAreChosenUnderEachRoot() {
        val tmp = File.createTempFile("vb-backup", "").apply { delete(); mkdirs() }
        try {
            val files = File(tmp, "files"); val prefs = File(tmp, "shared_prefs"); val dbs = File(tmp, "databases")
            for (p in listOf("vb_backup/personal.vbt", "vibeboard/personal.bin", "llm/m.gguf", "layouts/custom.1.json", "clipboard/1.txt", "UserHistoryDictionary.en.dict/UserHistoryDictionary.en.body"))
                File(files, p).apply { parentFile.mkdirs(); writeText("x") }
            File(prefs, "p.xml").apply { parentFile.mkdirs(); writeText("x") }
            File(dbs, "heliboard.db").apply { parentFile.mkdirs(); writeText("x") }
            fun names(on: Boolean, roots: List<File>) = BackupPolicy.select(roots, on).map { it.name }.sorted()
            val roots = listOf(files, prefs, dbs, files)   // a root given twice is read once
            assertEquals(listOf("UserHistoryDictionary.en.body", "custom.1.json", "p.xml", "personal.vbt").sorted(), names(true, roots))
            assertEquals(listOf("custom.1.json", "p.xml"), names(false, roots))
            assertEquals(emptyList(), names(true, listOf(File(tmp, "nothing"))))
        } finally { tmp.deleteRecursively() }
    }
}
