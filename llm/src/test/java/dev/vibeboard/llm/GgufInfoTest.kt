// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GgufInfoTest {
    private val files = ArrayList<File>()
    private fun tmp(bytes: ByteArray): File = File.createTempFile("ggufx", ".gguf").also { it.writeBytes(bytes); files += it }
    @AfterTest fun clean() { files.forEach { it.delete() } }

    private fun ok(f: File) = (GgufInfo.read(f) as GgufRead.Ok).info
    private fun bad(f: File) = (GgufInfo.read(f) as GgufRead.Bad).reason

    @Test fun readsTheFactsOfAModelHeader() {
        val i = ok(tmp(GgufTestFile.bytes(vocab = 321, name = "Some Model\nSecond line")))
        assertEquals("llama", i.architecture)
        assertEquals(321, i.vocabSize)
        assertEquals("Some Model Second line", i.name, "one line")
        assertEquals(7, i.fileType)
        assertEquals(2048L, i.contextLength)
        assertEquals(3, i.version)
        assertEquals(1L, i.tensorCount)
    }

    @Test fun twoModelsWithOtherVocabulariesDiffer() {
        assertEquals(100, ok(tmp(GgufTestFile.bytes(vocab = 100))).vocabSize)
        assertEquals(5000, ok(tmp(GgufTestFile.bytes(vocab = 5000))).vocabSize)
    }

    @Test fun aNameIsOptional() { assertNull(ok(tmp(GgufTestFile.bytes(name = null))).name) }

    @Test fun refusesFilesThatCannotBeUsedAndSaysWhy() {
        assertTrue("not a GGUF" in bad(tmp("hello world, this is text".toByteArray())))
        assertTrue("version 1" in bad(tmp(GgufTestFile.bytes(version = 1))))
        assertTrue("which kind of model" in bad(tmp(GgufTestFile.bytes(arch = null))))
        assertTrue("no vocabulary" in bad(tmp(GgufTestFile.bytes(withTokens = false))))
        val whole = GgufTestFile.bytes()
        assertTrue("cut short" in bad(tmp(whole.copyOf(60))), "header ends early")
        assertTrue("cut short" in bad(tmp(GgufTestFile.bytes(dropDataBytes = 40))), "the last tensor is not all there")
        assertIs<GgufRead.Bad>(GgufInfo.read(tmp(ByteArray(0))))
    }

    @Test fun anImpossibleTableIsRefusedWithoutReadingForever() {
        val b = GgufTestFile.bytes()
        // tensor count 2^40
        val damaged = b.copyOf(); damaged[8 + 5] = 1
        assertTrue("damaged" in bad(tmp(damaged)))
    }
}
