// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import helium314.keyboard.latin.utils.prefs
import android.content.Context
import dev.vibeboard.llm.LlmAuto
import dev.vibeboard.settings.YourChanges
import dev.vibeboard.typing.VbTypingSettings
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The safety fallbacks of "Let the keyboard choose": (1) a model setting the keyboard chose whose in-time share falls under 90 % goes back to the standard at once; (2) after a crash or an ANR every
 * choice of the last 5,000 words goes back and choosing pauses; both are logged as numbers; a value the person stored is never touched. Also the codec of the stored list, and "Your changes".
 */
@RunWith(RobolectricTestRunner::class)
class AutoSafetyTest {
    private lateinit var ctx: Context
    private lateinit var prefs: android.content.SharedPreferences
    private val queued = ArrayList<Runnable>()

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        prefs = ctx.prefs()   // the settings file the keyboard reads (device-protected storage)
        prefs.edit().clear().commit()
        AutoSettings.resetForTest()
        AutoSettings.refresh(prefs)
        AutoSettings.probeClockMs = { 1_000_000L }
        AutoSettings.probeRunner = { queued.add(it) }
        AutoSettings.probeReader = { AutoSettings.Probe(1L, true, null) }
    }

    @After fun tearDown() {
        AutoSettings.probeClockMs = { System.nanoTime() / 1_000_000L }
        AutoSettings.probeRunner = { r -> dev.vibeboard.collect.VbCollect.background(r) }
        AutoSettings.resetForTest()
    }

    private fun drain() { val q = ArrayList(queued); queued.clear(); q.forEach { it.run() } }
    private fun fieldStart() { AutoSettings.fieldStarted(ctx); drain(); AutoSettings.fieldStarted(ctx) }

    private fun setState(c: Int, value: Int, since: Long) {
        val f = AutoSettings::class.java.getDeclaredField("states"); f.isAccessible = true
        @Suppress("UNCHECKED_CAST") val st = f.get(AutoSettings) as Array<AutoRules.ChooserState>
        st[c] = AutoRules.ChooserState(AutoRules.DECIDED, value, since, changes = 1)
    }
    private fun setLong(name: String, v: Long) { val f = AutoSettings::class.java.getDeclaredField(name); f.isAccessible = true; f.setLong(AutoSettings, v) }
    private fun setInt(name: String, v: Int) { val f = AutoSettings::class.java.getDeclaredField(name); f.isAccessible = true; f.setInt(AutoSettings, v) }
    private fun asked(n: Int, inTime: Int) { for (k in 0 until n) AutoSettings.onAsked(k < inTime, if (k < inTime) 20f else 300f, 10f) }
    private fun lastLog() = AutoSettings.changes().last()

    // ---- the rules

    @Test fun theModelIsJudgedLateOnlyOnEnoughDecisionsBelowNinetyPercentAndNotBetterThanBefore() {
        assertFalse(AutoRules.safetyBreach(199, 0, 1000), "too few asked decisions say nothing")
        assertTrue(AutoRules.safetyBreach(200, 179, 1000), "89.5 % in time")
        assertFalse(AutoRules.safetyBreach(200, 180, 1000), "90 % is not under 90 %")
        assertFalse(AutoRules.safetyBreach(200, 170, 800), "85 % when it was 80 % before the choice: the choice did not make it worse")
        assertTrue(AutoRules.safetyBreach(200, 150, 800), "75 % when it was 80 % before")
    }

    @Test fun onlyAChoiceMadeInTheLookbackWindowCountsAsRecent() {
        val s = AutoRules.ChooserState(AutoRules.DECIDED, 100, 1000L)
        assertTrue(AutoRules.recentChange(s, 80, 1000L + AutoRules.CRASH_LOOKBACK_WORDS - 1))
        assertFalse(AutoRules.recentChange(s, 80, 1000L + AutoRules.CRASH_LOOKBACK_WORDS))
        assertFalse(AutoRules.recentChange(AutoRules.ChooserState(AutoRules.DECIDED, 80, 1000L), 80, 1001L), "a decision to keep the standard is no choice")
        assertFalse(AutoRules.recentChange(AutoRules.ChooserState(), 80, 1L), "still learning")
    }

    // ---- fallback 1: the model answers too late

    @Test fun aChosenWaitGoesBackToTheStandardAtOnceWhenTheModelIsLate() {
        setState(AutoSettings.C_WAIT, 100, 100L); setLong("totalWords", 150L)
        assertEquals(100, VbTypingSettings.llmWaitMs(prefs))
        asked(200, 150)   // 75 % in time
        fieldStart()
        assertEquals(80, VbTypingSettings.llmWaitMs(prefs), "the standard acts again")
        val e = lastLog()
        assertEquals(listOf(0L, 100L, 80L, AutoRules.Reason.SAFETY.toLong()), e.take(4), "logged as numbers: wait, from 100, to 80, safety")
    }

    @Test fun aGoodShareLeavesTheChoiceAlone() {
        setState(AutoSettings.C_WAIT, 100, 100L)
        asked(200, 190)
        fieldStart()
        assertEquals(100, VbTypingSettings.llmWaitMs(prefs)); assertTrue(AutoSettings.changes().isEmpty())
    }

    @Test fun aPhoneThatWasLateBeforeTheChoiceIsNotRevertedInALoop() {
        setState(AutoSettings.C_WAIT, 100, 100L); setLong("safeBefore", 800L)
        asked(200, 170)   // 85 %: under 90 but not worse than the 80 % before
        fieldStart()
        assertEquals(100, VbTypingSettings.llmWaitMs(prefs))
    }

    @Test fun aWaitThePersonStoredIsNeverRevertedBySafety() {
        prefs.edit().putInt(AutoSettings.K_WAIT, 120).commit()
        setState(AutoSettings.C_WAIT, 100, 100L)
        asked(200, 100)
        fieldStart()
        assertEquals(120, prefs.getInt(AutoSettings.K_WAIT, -1), "the stored value is untouched")
        assertTrue(AutoSettings.changes().isEmpty(), "nothing was reverted: the person's value is the one in effect")
    }

    @Test fun aChosenArrangementGoesBackWhenTheModelIsLate() {
        setState(AutoSettings.C_ARM, 5, 100L)   // preset 2, sleeping
        AutoSettings.refresh(prefs)
        assertEquals(2, LlmAuto.preset)
        asked(200, 100)
        fieldStart()
        assertEquals(0, LlmAuto.preset, "the standard arrangement (preset 0)"); assertEquals(1, LlmAuto.wait)
        assertTrue(AutoSettings.changes().any { it[0] == 1L && it[1] == 5L && it[2] == 1L && it[3] == AutoRules.Reason.SAFETY.toLong() })
    }

    // ---- fallback 2: a crash or an ANR

    @Test fun aCrashPutsBackEveryRecentChoiceAndPausesChoosing() {
        setLong("totalWords", 1000L)
        setState(AutoSettings.C_WAIT, 100, 900L)        // recent
        setState(AutoSettings.C_SAMPLE, 8, 100L)        // recent (900 words ago)
        setState(AutoSettings.C_LEARN, 1, 1000L - AutoRules.CRASH_LOOKBACK_WORDS - 1)   // older: stays
        AutoSettings.onCrash(ctx)
        assertEquals(80, VbTypingSettings.llmWaitMs(prefs))
        assertEquals(AutoRules.SAMPLE_DEFAULT, AutoSettings.valueFor(prefs, AutoSettings.K_SAMPLE))
        assertEquals(1, AutoSettings.valueFor(prefs, AutoSettings.K_LEARN), "a choice older than the window stays")
        assertTrue(AutoSettings.pausedNow())
        val log = AutoSettings.changes()
        assertEquals(2, log.size)
        assertTrue(log.all { it[3] == AutoRules.Reason.CRASH.toLong() })
        assertTrue(log.any { it[0] == 0L && it[1] == 100L && it[2] == 80L })
        assertTrue(log.any { it[0] == 3L && it[1] == 8L && it[2] == AutoRules.SAMPLE_DEFAULT.toLong() })
    }

    @Test fun aCrashNeverTouchesAValueThePersonStored() {
        setLong("totalWords", 1000L)
        prefs.edit().putInt(AutoSettings.K_WAIT, 120).putBoolean(AutoSettings.K_SPELL, true).putString(AutoSettings.K_SAMPLE, "8").commit()
        setState(AutoSettings.C_WAIT, 100, 900L); setState(AutoSettings.C_SPELL, 1, 900L)
        AutoSettings.onCrash(ctx)
        assertEquals(120, prefs.getInt(AutoSettings.K_WAIT, -1)); assertTrue(prefs.getBoolean(AutoSettings.K_SPELL, false)); assertEquals("8", prefs.getString(AutoSettings.K_SAMPLE, null))
        assertEquals(120, VbTypingSettings.llmWaitMs(prefs), "the person's value still acts")
    }

    @Test fun aCrashWithNothingChosenOnlyPauses() {
        AutoSettings.onCrash(ctx)
        assertTrue(AutoSettings.pausedNow()); assertTrue(AutoSettings.changes().isEmpty())
    }

    @Test fun aCrashDropsATournamentInProgress() {
        val a = AutoSettings::class.java.getDeclaredField("tourActive"); a.isAccessible = true; a.setBoolean(AutoSettings, true)
        LlmAuto.preset = 2; LlmAuto.wait = 1
        AutoSettings.onCrash(ctx)
        assertFalse(AutoSettings.progress().third); assertEquals(-1, LlmAuto.preset)
    }

    @Test fun whilePausedNothingIsDecidedAndNoComparisonWindowIsOpen() {
        setLong("totalWords", 1000L); setLong("pausedUntil", 1_000_000L)
        // a pool that would decide a longer wait on its own
        for (k in 0 until 1600) AutoSettings.onAsked(true, if (k % 5 == 0) 90f else 10f, 10f)
        setLong("lastEvalWords", -1L)
        fieldStart()
        assertEquals(1600, AutoSettings.progress().first, "the pool was not looked at (a look halves it)")
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_WAIT)); assertFalse(AutoSettings.spellWanted()); assertFalse(AutoSettings.duelWanted(AutoSettings.K_SPLIT))
    }

    @Test fun thePauseAndTheSafetyWindowSurviveARestart() {
        setLong("totalWords", 500L)
        AutoSettings.onCrash(ctx)
        asked(50, 40)
        val text = AutoSettings.encode()
        assertTrue(text.all { it.isDigit() || it == ',' || it == '-' }, "numbers and commas only")
        AutoSettings.resetForTest(); AutoSettings.refresh(prefs)
        setLong("totalWords", 0L)
        AutoSettings.decode(text)
        assertTrue(AutoSettings.pausedNow())
    }

    @Test fun anOlderStoredListWithoutTheSafetyNumbersStillLoads() {
        setState(AutoSettings.C_WAIT, 100, 100L)
        val parts = AutoSettings.encode().split(',')
        AutoSettings.resetForTest(); AutoSettings.refresh(prefs)
        AutoSettings.decode(parts.dropLast(4).joinToString(","))
        assertEquals(100, AutoSettings.valueFor(prefs, AutoSettings.K_WAIT)); assertFalse(AutoSettings.pausedNow())
    }

    @Test fun theChooserStateCodecIsItsOwnInverse() {
        val s = AutoRules.ChooserState(AutoRules.DECIDED, 100, 4321L, 7, 99L, 1, AutoRules.RULE_VERSION, 3)
        val out = ArrayList<Long>(); s.write(out, 555L)
        assertEquals(9, out.size)
        var i = 0; var ev = 0L
        val back = AutoRules.ChooserState.read({ out[i++] }) { ev = it }
        assertEquals(s, back); assertEquals(555L, ev)
    }

    // ---- a stored value equal to the default: manual for automatic, reachable on the automatic screen (not a "change" in Your changes, see the report)

    @Test fun aStoredValueEqualToTheDefaultIsManualAndCanGoBackToAutomatic() {
        prefs.edit().putInt(AutoSettings.K_WAIT, VbTypingSettings.DEFAULT_LLM_WAIT_MS).commit()
        setState(AutoSettings.C_WAIT, 100, 100L)
        assertEquals(1, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_WAIT }.state, "manual")
        assertTrue(AutoSettings.K_WAIT in AutoSettings.manualKeys(prefs), "listed under 'Hand my changes back to automatic'")
        assertTrue(AutoSettings.backToAutomatic(ctx, prefs, AutoSettings.K_WAIT))
        assertEquals(100, VbTypingSettings.llmWaitMs(prefs), "automatic again, and the decided value acts")
    }
}
