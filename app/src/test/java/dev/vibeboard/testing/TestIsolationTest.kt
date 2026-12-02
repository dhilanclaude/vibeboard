// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.testing

import dev.vibeboard.collect.Keep
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.TimingLog
import dev.vibeboard.engine.KeyPriors
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The shared-state reset (TestState, run by Robolectric before every test) and its list. Each of the two Robolectric tests finds the state clean and leaves
 * it dirty on purpose, so whichever runs second proves that the reset happens between tests (the order of two methods of a class is fixed, so this does not
 * depend on luck). The guard tests keep the list complete.
 */
@RunWith(RobolectricTestRunner::class)
class TestIsolationTest {
    private fun assertClean() {
        assertEquals(false, Keep.isPrivate(), "the Keep gate starts open")
        assertEquals(2_000L, Keep.lateMs, "Keep.lateMs starts at its default")
        assertEquals(KeyPriors.DEFAULT_TOUCH_TAIL, KeyPriors.touchTail)
        assertEquals(KeyPriors.DEFAULT_PUNCT_TOUCH, KeyPriors.punctByTouch)
        assertEquals(KeyPriors.DEFAULT_FREE_REST_LIMITS, KeyPriors.freeRestLimits)
        assertNull(Timing.log, "no timing log of an earlier test")
        assertEquals(true, Timing.enabled)
        assertEquals(false, prefs().contains("vb_isolation_probe"), "the preferences of an earlier test are gone")
    }

    private fun prefs() = helium314.keyboard.latin.utils.DeviceProtectedUtils.getSharedPreferences(org.robolectric.RuntimeEnvironment.getApplication())

    private fun dirty() {
        Keep.setPrivate(true, true); Keep.lateMs = 0L
        KeyPriors.touchTail = !KeyPriors.DEFAULT_TOUCH_TAIL; KeyPriors.punctByTouch = !KeyPriors.DEFAULT_PUNCT_TOUCH; KeyPriors.freeRestLimits = !KeyPriors.DEFAULT_FREE_REST_LIMITS
        Timing.log = TimingLog { 1L }; Timing.enabled = false
        prefs().edit().putBoolean("vb_isolation_probe", true).commit()
    }

    @Test fun firstTestLeavesTheStateDirty() { assertClean(); dirty() }

    @Test fun secondTestLeavesTheStateDirtyToo() { assertClean(); dirty() }
}

/** Plain JUnit (no Robolectric): the list names only singletons that exist, and every singleton with a test reset of its own is on it. */
class TestIsolationGuardTest {
    @Test fun everyNameOfTheListIsASingletonThatExists() {
        val missing = TestState.SINGLETONS.filter { try { Class.forName(it, false, javaClass.classLoader); false } catch (_: Throwable) { true } }
        assertTrue(missing.isEmpty(), "in TestState.SINGLETONS but not in the app: $missing")
    }

    @Test fun everySingletonWithAResetForTestIsOnTheList() {
        val root = listOf(File("src/main/java/dev/vibeboard"), File("app/src/main/java/dev/vibeboard")).firstOrNull { it.isDirectory } ?: return
        val named = HashSet(TestState.SINGLETONS)
        val unlisted = ArrayList<String>()
        for (f in root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }) {
            val text = f.readText()
            if (!text.contains("fun resetForTest")) continue
            val pkg = Regex("^package ([\\w.]+)", RegexOption.MULTILINE).find(text)?.groupValues?.get(1) ?: continue
            val objects = Regex("^(?:internal )?object (\\w+)", RegexOption.MULTILINE).findAll(text).map { "$pkg.${it.groupValues[1]}" }.toList()
            if (objects.isNotEmpty() && objects.none { it in named }) unlisted += "${f.name}: ${objects.joinToString()}"
        }
        assertTrue(unlisted.isEmpty(), "add to TestState.SINGLETONS (a singleton with a resetForTest): $unlisted")
    }
}
