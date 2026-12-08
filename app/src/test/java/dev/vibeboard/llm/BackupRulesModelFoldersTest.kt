// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * the model lives in files/llm, but the comparison slot (and the live model after "swap roles") is files/llm2. The backup rules exclude only llm/,
 * so a model of hundreds of MB in llm2/ goes into the Android backup (or fails it for size) and onto a new phone.
 */
class BackupRulesModelFoldersTest {
    private fun rules(name: String): String {
        val f = listOf(File("src/main/res/xml/$name"), File("app/src/main/res/xml/$name")).first { it.isFile }
        return f.readText()
    }

    @Test fun bothModelFoldersAreExcludedFromTheAutoBackupRules() {
        val t = rules("vb_backup_rules.xml")
        assertTrue(t.contains("path=\"llm/\"") && t.contains("path=\"llm2/\""), "llm2/ (the comparison slot, or the live model after a swap) is not excluded")
    }

    @Test fun bothModelFoldersAreExcludedFromTheDataExtractionRules() {
        val t = rules("vb_data_extraction_rules.xml")
        val cloud = t.substringBefore("<device-transfer>")
        assertTrue(cloud.contains("path=\"llm2/\""), "llm2/ is not excluded from cloud backup")
        assertTrue(!t.substringAfter("<device-transfer>").contains("path=\"llm/\""), "the model goes along in a device transfer")
    }
}
