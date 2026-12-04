// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.Context
import android.content.SharedPreferences
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.SettingsContainer
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import dev.vibeboard.typing.VbTypingSettings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "Your changes": the listing (which settings, which are left out), the comparison with the CURRENT default (including a default that follows a defaults generation) and the revert
 * ("never set": the setting follows the default again, and the "a value you set yourself is kept" rule of the generations still holds).
 */
@RunWith(RobolectricTestRunner::class)
class YourChangesTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val prefs: SharedPreferences get() = context.prefs()
    private val container by lazy { SettingsContainer(context) }

    @BeforeTest fun clean() { prefs.edit().clear().commit() }
    @AfterTest fun cleanAfter() { prefs.edit().clear().commit(); try { dev.vibeboard.collect.VbCollect.refreshConfig(context) } catch (_: Throwable) { } }

    private fun cand(key: String) = YourChanges.Candidate(key, key, "route")

    private fun put(e: SharedPreferences.Editor, key: String, v: Any): Boolean {
        when (v) {
            is Boolean -> e.putBoolean(key, v); is Int -> e.putInt(key, v); is Long -> e.putLong(key, v)
            is Float -> e.putFloat(key, v); is String -> e.putString(key, v)
            else -> return false
        }
        return true
    }

    private fun different(v: Any): Any? = when (v) {
        is Boolean -> !v; is Int -> v + 1; is Long -> v + 1; is Float -> v + 1f; else -> null // (a text is not made up: a list setting that gets a value it does not have is not a state of the app)
    }

    // ---- the comparison ----

    @Test
    fun aDefaultThatFollowsAGenerationIsComparedWithWhatItIsNow() {
        val wait = VbTypingSettings.PREF_LLM_WAIT_MS
        assertEquals(VbTypingSettings.DEFAULT_LLM_WAIT_MS, (YourChanges.defaults[wait] as Number).toInt(), "the default of the wait is the newest generation's value")
        val c = listOf(cand(wait))
        // generation 13 moved the default from 60 to 80: an install that was frozen at 60 differs now, one at 80 does not, whatever the number's type
        assertEquals(listOf(wait), YourChanges.compute(mapOf(wait to VbTypingSettings.OLD2_LLM_WAIT_MS), c).map { it.key })
        assertEquals(listOf(wait), YourChanges.compute(mapOf(wait to VbTypingSettings.OLD_LLM_WAIT_MS), c).map { it.key })
        assertTrue(YourChanges.compute(mapOf(wait to VbTypingSettings.DEFAULT_LLM_WAIT_MS), c).isEmpty())
        assertTrue(YourChanges.compute(mapOf(wait to VbTypingSettings.DEFAULT_LLM_WAIT_MS.toFloat()), c).isEmpty(), "a slider stores a float")
        assertTrue(YourChanges.compute(mapOf(wait to VbTypingSettings.DEFAULT_LLM_WAIT_MS.toString()), c).isEmpty(), "a number kept as text")
        assertTrue(YourChanges.compute(emptyMap(), c).isEmpty(), "nothing stored: the setting follows the default")
    }

    @Test
    fun everyKeyOfTheNewestGenerationRowsIsComparedWithItsNewValue() {
        for ((key, new) in DefaultGenerations.newTable()) {
            assertEquals(new, YourChanges.defaults[key], "$key: the comparison uses the generation's value")
            assertTrue(YourChanges.compute(mapOf(key to new), listOf(cand(key))).isEmpty(), "$key at its new default is not a change")
            val other = different(new) ?: continue
            val rows = YourChanges.compute(mapOf(key to other), listOf(cand(key)))
            assertEquals(1, rows.size, "$key at a value of its own is a change")
            assertEquals(other, rows[0].yours); assertEquals(new, rows[0].default)
        }
    }

    @Test
    fun booleansNumbersAndTextAreComparedAsTheirKind() {
        assertTrue(YourChanges.same(true, "true")); assertFalse(YourChanges.same(true, false)); assertTrue(YourChanges.same(80, 80.0f)); assertTrue(YourChanges.same("200", 200))
        assertFalse(YourChanges.same("off", "200")); assertTrue(YourChanges.same("balanced", "balanced")); assertFalse(YourChanges.same(60, 80))
    }

    // ---- what is listed ----

    @Test
    fun theListIsTheRegistryWithAKnownDefaultAndNothingInternal() {
        val cands = YourChanges.candidates(container)
        assertTrue(cands.size > 40,"the allowlist is the registry's rows with a default: ${cands.size}")
        val keys = cands.map { it.key }
        assertEquals(keys.size, keys.toSet().size, "a key twice")
        for (c in cands) {
            assertEquals(container.routeOf(c.key), c.route, "${c.key}: the route is the one the jump uses")
            assertTrue(c.route !in YourChanges.EXCLUDED_ROUTES, "${c.key} is on a debug screen")
            assertTrue(c.key in container.keys, "${c.key} is not a row of the registry")
            assertTrue(YourChanges.screenTitle(context, c.route) != null, "${c.key}: the screen ${c.route} has no name")
            assertTrue(YourChanges.defaults[c.key] != null, "${c.key} has no default")
        }
        // internal keys: the migration marker, the test hook, counters and last-shown pages are no rows of any screen
        for (internal in listOf(DefaultGenerations.MARKER, "vb_test_hook", "vb_debug_editor_trace", "vb_debug_trace_private"))
            assertFalse(internal in keys, "$internal must not be listed")
        assertTrue(keys.none { it.contains("counter") || it.contains("last_shown") || it.contains("generation") }, "an internal-looking key is listed")
    }

    @Test
    fun registryRowsWithoutAFixedDefaultAreNamed() {
        assertEquals(YourChanges.NOT_COMPARED, YourChanges.skipped(container), "a registry row with a null default must be named in YourChanges.NOT_COMPARED (or given a default)")
    }

    @Test
    fun everyGenerationSettingOnAListedScreenIsCompared() {
        val listed = YourChanges.candidates(container).map { it.key }.toSet()
        for (key in DefaultGenerations.newTable().keys) {
            val route = container.routeOf(key) ?: continue // a key without a row of its own (the Free-mode switch of the key labels, a hidden alias)
            if (route in YourChanges.EXCLUDED_ROUTES) continue
            assertTrue(key in listed, "$key has a changed default and is on $route but is not compared")
        }
    }

    @Test
    fun theChoicesWithWordsAreListedSettings() {
        val listed = YourChanges.candidates(container).map { it.key }.toSet()
        for (k in YourChanges.LABELED_KEYS) assertTrue(k in listed, "$k has a table of choices but is not a listed setting")
    }

    @Test
    fun everyListedSettingAtItsDefaultIsNoChangeAndAtAnotherValueIsOne() {
        val cands = YourChanges.candidates(container)
        val e = prefs.edit(); var n = 0
        for (c in cands) { val d = YourChanges.defaults.getValue(c.key); if (put(e, c.key, d)) n++ }
        e.commit()
        assertTrue(n > 40)
        val takenBack = cands.map { it.key }.filter { k -> !YourChanges.same(prefs.all[k], YourChanges.defaults[k]) }.toSet() // (see below: the app takes a few values back itself)
        assertEquals(emptySet(), YourChanges.list(container, prefs).map { it.key }.toSet() - takenBack, "settings at their defaults are listed")
        val e2 = prefs.edit(); val changed = HashSet<String>()
        for (c in cands) { val d = YourChanges.defaults.getValue(c.key); val o = different(d) ?: continue; if (put(e2, c.key, o)) changed.add(c.key) }
        e2.commit()
        // (the app itself takes a value back for a few keys when a listener is registered, e.g. contacts access without the permission: only what is really stored differently counts)
        changed.retainAll { k -> !YourChanges.same(prefs.all[k], YourChanges.defaults[k]) }
        val listed = YourChanges.list(container, prefs).map { it.key }.toSet()
        assertEquals(emptySet(), changed - listed, "changed but not listed (stored now: ${(changed - listed).associateWith { prefs.all[it] }})")
        assertEquals(emptySet(), listed - changed, "listed but not changed")
    }

    @Test
    fun changeThreeSettingsAndExactlyThreeRowsAppear() {
        val e = prefs.edit()
        e.putBoolean(helium314.keyboard.latin.settings.Settings.PREF_AUTO_CAP, !(YourChanges.defaults.getValue(helium314.keyboard.latin.settings.Settings.PREF_AUTO_CAP) as Boolean))
        e.putInt(VbTypingSettings.PREF_LLM_WAIT_MS, 120)
        e.putString(dev.vibeboard.engine.KeyPriors.MODE_PREF, "free")
        e.commit()
        val rows = YourChanges.list(container, prefs)
        assertEquals(3, rows.size, rows.joinToString { it.key })
        val wait = rows.first { it.key == VbTypingSettings.PREF_LLM_WAIT_MS }
        assertEquals("120 ms", YourChanges.words(context, wait.key, wait.yours)); assertEquals("80 ms", YourChanges.words(context, wait.key, wait.default))
        val mode = rows.first { it.key == dev.vibeboard.engine.KeyPriors.MODE_PREF }
        assertEquals(context.getString(helium314.keyboard.latin.R.string.vb_key_targets_free), YourChanges.words(context, mode.key, mode.yours))
        assertEquals(context.getString(helium314.keyboard.latin.R.string.vb_key_targets_balanced), YourChanges.words(context, mode.key, mode.default))
        // revert one: that one goes, the other two stay
        YourChanges.revert(context, prefs, listOf(wait))
        assertFalse(prefs.contains(VbTypingSettings.PREF_LLM_WAIT_MS), "a revert removes the stored value (never set)")
        assertEquals(2, YourChanges.list(container, prefs).size)
        // revert all
        YourChanges.revert(context, prefs, YourChanges.list(container, prefs))
        assertTrue(YourChanges.list(container, prefs).isEmpty())
        assertTrue(prefs.all.keys.none { it in setOf(helium314.keyboard.latin.settings.Settings.PREF_AUTO_CAP, dev.vibeboard.engine.KeyPriors.MODE_PREF) })
    }

    @Test
    fun aRevertClearsEveryKeyThatCarriesTheSetting() {
        // "Move key labels": the protected-mode switch is the row, the Free-mode switch is the same setting
        val p = dev.vibeboard.engine.KeyPriors.LABELS_PROTECTED_PREF; val f = dev.vibeboard.engine.KeyPriors.LABELS_FREE_PREF
        prefs.edit().putBoolean(f, !(YourChanges.defaults.getValue(f) as Boolean)).commit()
        val rows = YourChanges.list(container, prefs)
        assertEquals(listOf(p), rows.map { it.key }, "a change of the Free-mode switch is a change of the row")
        YourChanges.revert(context, prefs, rows)
        assertFalse(prefs.contains(f)); assertFalse(prefs.contains(p))
        // "Key targets": the old on/off switch that the mode replaced decides while it is stored, so it goes with the mode
        prefs.edit().putString(dev.vibeboard.engine.KeyPriors.MODE_PREF, "free").putBoolean(dev.vibeboard.engine.KeyPriors.PREF, true).commit()
        YourChanges.revert(context, prefs, YourChanges.list(container, prefs))
        assertFalse(prefs.contains(dev.vibeboard.engine.KeyPriors.MODE_PREF)); assertFalse(prefs.contains(dev.vibeboard.engine.KeyPriors.PREF))
    }

    // ---- the revert and the generations ----

    private fun gens(correction: Boolean) = listOf(
        DefaultGenerations.Generation(1, "2026-01-01", listOf(DefaultGenerations.Change("k_test", 10, 20, correction = correction))),
    )

    @Test
    fun aRevertedSettingIsKeptByALaterNonCorrectionAndMovedByACorrection() {
        // the person never set it: a later generation that is no correction freezes the OLD default (the value they have had), a correction lets it follow
        assertEquals(mapOf("k_test" to 10), DefaultGenerations.freezeWrites(emptyMap(), 0, gens(false)), "no stored value: the old default is kept")
        assertTrue(DefaultGenerations.freezeWrites(emptyMap(), 0, gens(true)).isEmpty(), "no stored value: a correction applies")
        // a stored value (set by hand, whatever it equals) is never touched by either: this is what a revert does NOT do
        assertTrue(DefaultGenerations.freezeWrites(mapOf("k_test" to 10), 0, gens(false)).isEmpty())
        assertTrue(DefaultGenerations.freezeWrites(mapOf("k_test" to 10), 0, gens(true)).isEmpty())
    }

    @Test
    fun aSettingThatAnUpdateFrozenAtAnOldDefaultIsListedAndARevertLetsItFollow() {
        // generation 13: "Wait for the model" 60 -> 80, a correction. An install made at 60 (frozen there by generation 8) is listed; after the revert nothing is stored and the live default is 80
        val wait = VbTypingSettings.PREF_LLM_WAIT_MS
        prefs.edit().putInt(wait, VbTypingSettings.OLD2_LLM_WAIT_MS).commit()
        val rows = YourChanges.list(container, prefs)
        assertEquals(listOf(wait), rows.map { it.key })
        YourChanges.revert(context, prefs, rows)
        assertFalse(prefs.contains(wait))
        assertEquals(VbTypingSettings.DEFAULT_LLM_WAIT_MS, prefs.getInt(wait, VbTypingSettings.DEFAULT_LLM_WAIT_MS))
        assertTrue(DefaultGenerations.freezeWrites(prefs.all, DefaultGenerations.CURRENT).isEmpty(), "nothing is written for a start of the same generation")
    }

    // ---- words ----

    @Test
    fun valuesInWords() {
        assertEquals("On", YourChanges.words(context, "x", true)); assertEquals("Off", YourChanges.words(context, "x", false))
        assertEquals("Off", YourChanges.words(context, VbTypingSettings.PREF_SWIPE_START_MS, "off"))
        assertEquals("200 ms", YourChanges.words(context, VbTypingSettings.PREF_SWIPE_START_MS, "200"))
        assertEquals("75%", YourChanges.words(context, VbTypingSettings.PREF_SWIPE_START_DISTANCE, 75))
        assertEquals("4.5 dp", YourChanges.words(context, VbTypingSettings.PREF_SPACE_SWIPE_STEP, 45))
        assertEquals("Cherry brown", YourChanges.words(context, "vb_haptic_profile", "cherry_brown"))
        assertEquals("1.25", YourChanges.words(context, "some_scale", 1.25f))
    }
}
