// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research

import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import helium314.keyboard.latin.BuildConfig
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The public build has the slot and nothing in it: boot installs nothing, and calls into the hook do nothing. */
@RunWith(RobolectricTestRunner::class)
class ResearchHookTest {
    @Test fun thePublicBuildHasNoRecorder() {
        assumeTrue("the research build installs its recorder", BuildConfig.BUILD_TYPE != "research")
        ResearchHook.recorder = null
        ResearchHook.boot(RuntimeEnvironment.getApplication())
        assertNull(ResearchHook.recorder); assertFalse(ResearchHook.available)
        ResearchHook.onStartInput(EditorInfo(), "x"); ResearchHook.onFinishInput()   // no effect, no exception
        assertNull(ResearchHook.recorder)
    }
}
