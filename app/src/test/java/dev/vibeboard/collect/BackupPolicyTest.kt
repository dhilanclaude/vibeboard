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
        "shared_prefs/dev.vibeboard.keyboard_preferences.xml", "layouts/custom.1.json", "blacklists/en.txt", "custom_background_image.png",
    )
    private val learnedOnly = listOf(
        "vb_backup/personal.vbt", "vb_backup/stats.vbt", "vb_backup/caps.vbt", "vb_backup/corrections.vbt", "vb_backup/learner.vbt",
        "UserHistoryDictionary.en_US.dict/UserHistoryDictionary.en_US.body", "dicts/en_US/user.dict", "clipboard/1.png", "heliboard.db", "heliboard.db-journal",
    )
    private val neverCarried = listOf("vibeboard/personal.bin", "vibeboard/collect.bin", "llm/model.gguf", "llm/model.gguf.loading", "gesture_data/archive.zip")

    @Test fun onCarriesEverythingButTheEncryptedStoresAndTheModel() {
        for (p in everyWhere + learnedOnly) assertTrue(BackupPolicy.included(p, true), "on: $p")
        for (p in neverCarried) assertFalse(BackupPolicy.included(p, true), "on: $p")
    }

    @Test fun offCarriesTheSettingsOnly() {
        for (p in everyWhere) assertTrue(BackupPolicy.included(p, false), "off: $p")
        for (p in learnedOnly + neverCarried) assertFalse(BackupPolicy.included(p, false), "off: $p")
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
            assertEquals(listOf("UserHistoryDictionary.en.body", "1.txt", "custom.1.json", "heliboard.db", "p.xml", "personal.vbt").sorted(), names(true, roots))
            assertEquals(listOf("custom.1.json", "p.xml"), names(false, roots))
            assertEquals(emptyList(), names(true, listOf(File(tmp, "nothing"))))
        } finally { tmp.deleteRecursively() }
    }
}
