// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research.rec

import dev.vibeboard.research.ResearchHook
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** In the research build the hook installs the recorder, which records nothing until a session is armed. */
@RunWith(RobolectricTestRunner::class)
class BootTest {
    @Test fun theResearchBuildInstallsTheRecorderAndItStartsIdle() {
        ResearchHook.recorder = null
        ResearchHook.boot(RuntimeEnvironment.getApplication())
        assertNotNull(ResearchHook.recorder); assertTrue(ResearchHook.available)
        assertFalse(ResearchHook.recording); assertFalse(Boot.recorder()!!.armed)
        assertTrue(ResearchHook.recorder.toString().contains(Boot.SENTINEL))
    }
}
