// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import helium314.keyboard.settings.preferences.RESTORE_KEEP
import helium314.keyboard.settings.preferences.carryBackFolder
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A settings-file restore replaces the files folder: every imported model slot comes back from it, not only the first (the comparison slot and the swap marker were lost). */
class RestoreKeepModelsTest {
    @Test fun everyModelSlotAndTheSwapMarkerComeBackAfterARestore() {
        val root = createTempDirectory("restore-keep").toFile()
        val old = File(root, "files2").apply { mkdirs() }
        val now = File(root, "files").apply { mkdirs() }
        File(old, "llm").mkdirs(); File(old, "llm/model.gguf").writeText("a")
        File(old, "llm2").mkdirs(); File(old, "llm2/model.gguf").writeText("b")
        File(old, "llm-swapped").writeText("1")   // a marker file, not a folder
        File(old, "vibeboard").mkdirs(); File(old, "vibeboard/x.bin").writeText("c")
        for (keep in RESTORE_KEEP) carryBackFolder(old, now, keep)
        assertEquals("b", File(now, "llm2/model.gguf").readText())
        assertEquals("a", File(now, "llm/model.gguf").readText())
        assertTrue(File(now, "llm-swapped").isFile)
        assertEquals("c", File(now, "vibeboard/x.bin").readText())
        root.deleteRecursively()
    }
}
