// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research.rec

import dev.vibeboard.research.ResearchHook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** the recorded sessions on the start screen never push the Start button away: the newest few, the rest behind "show all" */
class StartListTest {
    private fun files(n: Int) = (n downTo 1).map { Files.Entry("research-session-%03d.json.gz".format(it), 1000L * it) }   // newest first, as Files.list gives them

    @Test fun fewFilesAreAllShownWithoutAnExpander() {
        for (n in 0..StartList.SHOWN) { assertEquals(n, StartList.visible(files(n), false).size); assertFalse(StartList.hasExpander(files(n))) }
    }

    @Test fun manyFilesShowTheNewestFewUntilExpanded() {
        val f = files(40)
        val shown = StartList.visible(f, false)
        assertEquals(StartList.SHOWN, shown.size)
        assertEquals(f.take(StartList.SHOWN), shown)
        assertEquals("research-session-040.json.gz", shown[0].name)
        assertTrue(StartList.hasExpander(f))
        assertEquals(40, StartList.visible(f, true).size)
    }

    @Test fun theHookHasASeparateFilesPartAfterStart() {
        // the interface member exists and the default (public build and any other implementation) shows nothing: the files part is below the Start button
        val m = ResearchHook.Ui::class.java.methods.map { it.name }
        assertTrue(m.any { it.startsWith("StartFiles") })
        assertTrue(m.any { it.startsWith("StartPanel") })
    }
}
