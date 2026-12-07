// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The model inside the user's own backup file: installed like an import when it is the model the settings name; otherwise dropped, with nothing left behind. */
class ModelZipStageTest {
    private lateinit var tmp: File
    private lateinit var live: File
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private val model = GgufTestFile.bytes(vocab = 10, seed = 7, tensorElements = 4007L)

    @BeforeTest fun setUp() { tmp = File.createTempFile("vb-zip", "").apply { delete(); mkdirs() }; live = File(tmp, "live"); tmp = File(tmp, "restore") }
    @AfterTest fun tearDown() { tmp.parentFile.deleteRecursively() }
    private fun left() = tmp.listFiles()?.size ?: 0

    @Test fun theModelThatTheSettingsNameIsStagedAndInstalled() {
        val staged = assertNotNull(ModelStore(tmp).stageExpecting({ ByteArrayInputStream(model) }, sha(model)))
        val m = assertNotNull(ModelStore(live).install(staged))
        assertEquals(sha(model), m.sha256)
        assertEquals(model.size.toLong(), m.sizeBytes)
    }

    @Test fun aDamagedModelIsDroppedAndLeavesNothing() {
        val bad = model.copyOf().also { it[it.size - 5] = (it[it.size - 5] + 1).toByte() }
        assertNull(ModelStore(tmp).stageExpecting({ ByteArrayInputStream(bad) }, sha(model)), "the SHA-256 of the settings does not match")
        assertEquals(0, left(), "the staged copy is gone")
    }

    @Test fun aCutOffModelOrOneThatIsNotAGgufFileIsDropped() {
        val cut = model.copyOf(model.size / 2)
        assertNull(ModelStore(tmp).stageExpecting({ ByteArrayInputStream(cut) }, sha(model)))
        assertNull(ModelStore(tmp).stageExpecting({ ByteArrayInputStream("hello world".toByteArray()) }, sha(model)))
        assertEquals(0, left())
    }

    @Test fun aDifferentModelThanTheSettingsNameIsDroppedAndSoIsOneWithoutAName() {
        val other = GgufTestFile.bytes(vocab = 10, seed = 8, tensorElements = 4008L)
        assertNull(ModelStore(tmp).stageExpecting({ ByteArrayInputStream(other) }, sha(model)))
        assertNull(ModelStore(tmp).stageExpecting({ ByteArrayInputStream(model) }, null), "the settings name no model")
        assertTrue(left() == 0)
    }
}
