// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class BoundaryEvalTest {
    @Test fun truecaseOfALineBreakJoinedContext() {
        assertEquals("See you later\nI think so. Then we go", truecaseText("see you later\ni think so. then we go"))
    }

    @Test fun aSpaceJoinedContextKeepsTheLowerCaseStart() {
        assertEquals("See you later it works", truecaseText("see you later it works"))
        assertEquals("See you later. It works", truecaseText("see you later. it works"))
    }

    @Test fun prepKeepsStartsWithinTheGapOnly() {
        val dir = kotlin.io.path.createTempDirectory("bnd").toFile()
        File(dir, "2012-03-01.txt").writeText(
            "[10:00] <ann> hello there\n[10:01] <bob> ann: hi\n[10:03] <ann> how are you?\n[10:04] <ann> fine\n[10:20] <ann> later\n[10:21] * ann waves\n[10:22] <helperbot> x\n")
        val out = File(dir, "out.tsv")
        boundaryPrep(listOf("irc=${dir.path}", "out=${out.path}"))
        val rows = out.readLines().map { it.split('\t') }
        assertEquals(2, rows.size)
        assertEquals(listOf("D", "", "hello there", "how are you?"), listOf(rows[0][0], rows[0][2], rows[0][3], rows[0][4]))
        assertEquals("fine", rows[1][4]); assertEquals("hello there", rows[1][2]); assertEquals("how are you?", rows[1][3])
        dir.deleteRecursively()
    }
}
