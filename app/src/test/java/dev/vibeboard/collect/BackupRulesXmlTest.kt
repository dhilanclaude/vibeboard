// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The two static backup-rule files must agree with each other and with [BackupPolicy]: the clipboard history is never backed up or transferred. */
class BackupRulesXmlTest {
    private fun xml(name: String): File =
        listOf("src/main/res/xml/$name", "app/src/main/res/xml/$name").map { File(it) }.first { it.isFile }

    /** the excludes (domain to path) of every element named [section] ("cloud-backup", "device-transfer", "full-backup-content") of [name] */
    private fun excludes(name: String, section: String): Set<Pair<String, String>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml(name))
        val sections = doc.getElementsByTagName(section)
        assertEquals(1, sections.length, "$name has one <$section>")
        val out = HashSet<Pair<String, String>>()
        val children = sections.item(0).childNodes
        for (i in 0 until children.length) {
            val n = children.item(i)
            if (n.nodeName == "include") throw AssertionError("$name: no <include> expected")
            if (n.nodeName == "exclude") out.add(n.attributes.getNamedItem("domain").nodeValue to n.attributes.getNamedItem("path").nodeValue)
        }
        return out
    }

    private val cloud by lazy { excludes("vb_data_extraction_rules.xml", "cloud-backup") }
    private val transfer by lazy { excludes("vb_data_extraction_rules.xml", "device-transfer") }
    private val modelFolders = setOf("file", "device_file").flatMap { d -> listOf("llm/", "llm2/", "llm-swapped").map { d to it } }.toSet()
    private val old by lazy { excludes("vb_backup_rules.xml", "full-backup-content") }

    @Test fun theThreeSectionsAgree() {
        assertEquals(cloud - modelFolders, transfer, "cloud backup and device transfer differ only by the model folders")
        assertEquals(modelFolders, cloud - transfer)
        assertEquals(cloud, old, "Android 12+ rules and the older full backup rules")
    }

    @Test fun theClipboardIsExcludedInEverySection() {
        for ((label, set) in listOf("cloud" to cloud, "transfer" to transfer, "old" to old)) {
            for (f in listOf("heliboard.db", "heliboard.db-journal", "heliboard.db-wal", "heliboard.db-shm")) {
                assertTrue("database" to f in set, "$label: database $f")
                assertTrue("device_database" to f in set, "$label: device_database $f")
            }
            assertTrue("file" to "clipboard/" in set, "$label: clipboard files")
            assertTrue("device_file" to "clipboard/" in set, "$label: device clipboard files")
        }
    }

    @Test fun theEncryptedStoresAndTheModelStayExcluded() {
        for (set in listOf(cloud, transfer, old)) for (d in listOf("vibeboard/", "gesture_data/")) {
            assertTrue("file" to d in set, d)
            assertTrue("device_file" to d in set, d)
        }
    }

    @Test fun theModelStaysOutOfTheCloudAndOfTheOlderRulesButGoesInADeviceTransfer() {
        for (set in listOf(cloud, old)) for (d in listOf("llm/", "llm2/")) { assertTrue("file" to d in set, d); assertTrue("device_file" to d in set, d) }
        for (d in listOf("llm/", "llm2/", "llm-swapped")) { assertTrue("file" to d !in transfer, d); assertTrue("device_file" to d !in transfer, d) }
    }

    @Test fun theLearnedFilesAreNotExcludedByXml() {
        // they follow the switch, which only the backup agent can read; vb_backup/ must stay includable
        for (set in listOf(cloud, transfer, old)) assertTrue(set.none { it.second.startsWith("vb_backup") || it.second.contains("UserHistory") || it.second.startsWith("blacklists") })
    }
}
