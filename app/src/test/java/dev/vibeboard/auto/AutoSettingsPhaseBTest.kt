// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import android.content.Context
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Let the keyboard choose", phase B: the learned decision weights (one-way switch-on) and the spelling channel (from shadow counts), with the same framework rules. */
@RunWith(RobolectricTestRunner::class)
class AutoSettingsPhaseBTest {
    private lateinit var prefs: android.content.SharedPreferences

    @Before fun fresh() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("vb_auto_test_b", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        AutoSettings.resetForTest()
        AutoSettings.refresh(prefs)
    }

    // ---- phase B

    private fun look(words: Long) = AutoSettings.evaluateTypingForTest(prefs, words)

    @Test fun learnedWeightsSwitchOnOnlyAfterTwoClearLooks() {
        AutoSettings.learnedCountsOverride = { 80L to 40L }
        try {
            look(1000); assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_LEARN), "one look is not enough")
            look(1100); assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_LEARN), "the second look is too soon after the first")
            look(1700); assertEquals(1, AutoSettings.valueFor(prefs, AutoSettings.K_LEARN))
            assertFalse(prefs.contains(AutoSettings.K_LEARN), "the automatic value is not stored as the person's")
            assertEquals(AutoRules.Reason.EVIDENCE, AutoSettings.changes().last()[3].toInt())
            AutoSettings.learnedCountsOverride = { 10L to 200L }   // later evidence does not turn it off here (the learner's own monitor does)
            look(5000); look(6000); assertEquals(1, AutoSettings.valueFor(prefs, AutoSettings.K_LEARN))
        } finally { AutoSettings.learnedCountsOverride = null }
    }

    @Test fun learnedWeightsStayOffWithoutAClearWin() {
        AutoSettings.learnedCountsOverride = { 55L to 55L }
        try { look(1000); look(2000); look(3000); assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_LEARN).takeIf { it == 1 }) } finally { AutoSettings.learnedCountsOverride = null }
        assertEquals(0, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_LEARN }.value)
    }

    @Test fun learnedWeightsSetByHandAreNeverTouched() {
        prefs.edit().putBoolean(AutoSettings.K_LEARN, false).commit()
        AutoSettings.learnedCountsOverride = { 800L to 100L }
        try { look(1000); look(2000); look(3000) } finally { AutoSettings.learnedCountsOverride = null }
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_LEARN)); assertEquals(1, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_LEARN }.state)
    }

    private fun feedSpelling(cur: Int, alt: Int, same: Int = 20) { repeat(cur) { AutoSettings.onSpellWord(false, 1) }; repeat(alt) { AutoSettings.onSpellWord(false, 2) }; repeat(same) { AutoSettings.onSpellWord(false, 0) } }

    @Test fun theSpellingChannelIsOnlyCountedWhileTheChooserLooks() {
        dev.vibeboard.shadow.LiveDecoder.spellingChannel = false
        assertFalse(AutoSettings.spellWanted())
        look(100)                                  // the first look opens the window
        assertTrue(AutoSettings.spellWanted())
        feedSpelling(30, 90)
        assertEquals(30L, AutoSettings.spellTally()[0]); assertEquals(90L, AutoSettings.spellTally()[1])
        prefs.edit().putBoolean(AutoSettings.K_SPELL, true).commit()   // the person set it: nothing is compared any more
        look(200)
        assertFalse(AutoSettings.spellWanted())
    }

    @Test fun theSpellingChannelSwitchesOnAfterTwoClearLooksAndStopsComparing() {
        dev.vibeboard.shadow.LiveDecoder.spellingChannel = false
        look(100); feedSpelling(30, 90); look(200)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_SPELL), "one look")
        feedSpelling(10, 30); look(800)
        assertEquals(1, AutoSettings.valueFor(prefs, AutoSettings.K_SPELL))
        assertFalse(AutoSettings.spellWanted(), "decided: the comparison window is closed")
        assertFalse(prefs.contains(AutoSettings.K_SPELL))
    }

    @Test fun theSpellingChannelStaysOffWhenTheOtherSettingIsClearlyWorse() {
        dev.vibeboard.shadow.LiveDecoder.spellingChannel = false
        look(100); feedSpelling(100, 30); look(200); feedSpelling(20, 6); look(900)
        assertEquals(0, AutoSettings.valueFor(prefs, AutoSettings.K_SPELL), "decided to keep the standard")
        assertFalse(AutoSettings.spellWanted(), "decided: the window is closed")
    }

    @Test fun enoughLabelsWithoutAClearAnswerDoNotCloseTheWindow() {
        dev.vibeboard.shadow.LiveDecoder.spellingChannel = false
        look(100); feedSpelling(55, 50); look(200); look(900); look(2000)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_SPELL), "no decision on a coin flip")
        assertTrue(AutoSettings.spellWanted(), "the window stays open and keeps counting")
        feedSpelling(10, 80); look(3000); look(4000)
        assertEquals(1, AutoSettings.valueFor(prefs, AutoSettings.K_SPELL), "more words later give a clear answer")
    }

    @Test fun phaseBNumbersAreStoredAndAnOlderListStillLoads() {
        dev.vibeboard.shadow.LiveDecoder.spellingChannel = false
        look(100); feedSpelling(5, 7)
        val text = AutoSettings.encode()
        assertTrue(text.all { it.isDigit() || it == ',' || it == '-' }); assertTrue(text.length < 1024, "under 1 KB: ${text.length}")
        val parts = text.split(',')
        // a list written before phase B ends after the log: cut the phase B numbers
        val older = parts.dropLast(9 * 3 + 4 + 3 + 12 * 5).joinToString(",")
        AutoSettings.resetForTest(); AutoSettings.refresh(prefs)
        AutoSettings.decode(older)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_SPELL))
        AutoSettings.resetForTest(); AutoSettings.refresh(prefs)
        AutoSettings.decode(text)
        assertEquals(5L, AutoSettings.spellTally()[0]); assertEquals(7L, AutoSettings.spellTally()[1])
    }

    @Test fun theSwitchesOfPhaseBShowTheValueInEffect() {
        assertTrue(AutoSettings.shownFlag(prefs, AutoSettings.K_SPELL, false).not())
        val f = AutoSettings::class.java.getDeclaredField("states"); f.isAccessible = true
        @Suppress("UNCHECKED_CAST") val st = f.get(AutoSettings) as Array<AutoRules.ChooserState>
        st[AutoSettings.C_SPELL] = AutoRules.ChooserState(AutoRules.DECIDED, 1, 10, changes = 1)
        assertTrue(AutoSettings.shownFlag(prefs, AutoSettings.K_SPELL, false), "the thumb shows the automatic value")
        prefs.edit().putBoolean(AutoSettings.K_SPELL, false).commit()
        assertFalse(AutoSettings.shownFlag(prefs, AutoSettings.K_SPELL, false), "the person's value wins")
        // the rows of the screens pass it
        val src = java.io.File("src/main/java/dev/vibeboard/settings/MergedRows.kt").readText()
        assertTrue(src.contains("AutoSettings.shownFlag(ctx.prefs(), setting.key, default)") && src.contains("AutoBackRow(setting.key)"), "the dependent switches (spelling channel) show the value in effect")
        val data = java.io.File("src/main/java/dev/vibeboard/collect/ui/VibeboardDataScreen.kt").readText()
        assertTrue(data.contains("AutoSettings.shownFlag(ctx.prefs(), dev.vibeboard.collect.VbLearner.PREF"))
    }

    private fun feedFn(cur: Int, alt: Int) { repeat(cur) { AutoSettings.onFnPress(false, 1) }; repeat(alt) { AutoSettings.onFnPress(false, 2) } }

    @Test fun functionKeyTargetsAreOnlyCountedWhileTheChooserLooksAndNeverWhenSetByHand() {
        dev.vibeboard.engine.FnKeys.on = false
        assertFalse(AutoSettings.fnWanted()); assertFalse(dev.vibeboard.engine.FnKeys.shadowWanted)
        look(100)
        assertTrue(AutoSettings.fnWanted()); assertTrue(dev.vibeboard.engine.FnKeys.shadowWanted, "the touch statistics decide the presses the other way too")
        feedFn(2, 30)
        assertEquals(30L, AutoSettings.fnTally()[1])
        prefs.edit().putBoolean(AutoSettings.K_FN, false).commit()
        look(200)
        assertFalse(AutoSettings.fnWanted()); assertFalse(dev.vibeboard.engine.FnKeys.shadowWanted)
        feedFn(0, 50); assertEquals(30L, AutoSettings.fnTally()[1], "nothing counted any more")
    }

    @Test fun functionKeyTargetsSwitchOnAfterTwoClearLooksAndTheWindowCloses() {
        dev.vibeboard.engine.FnKeys.on = false
        look(100); feedFn(2, 38); look(200)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_FN), "one look")
        feedFn(1, 27); look(900)
        assertEquals(1, AutoSettings.valueFor(prefs, AutoSettings.K_FN))
        assertFalse(AutoSettings.fnWanted(), "decided: the comparison window is closed"); assertFalse(dev.vibeboard.engine.FnKeys.shadowWanted)
        assertFalse(prefs.contains(AutoSettings.K_FN))
        assertEquals(6L, AutoSettings.changes().last()[0])
    }

    @Test fun sparseLabelsNeverSwitchAnything() {
        dev.vibeboard.engine.FnKeys.on = false
        look(100); feedFn(0, 10); look(2000); look(4000); look(8000)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_FN)); assertTrue(AutoSettings.fnWanted(), "still looking")
    }

    @Test fun theFunctionKeyShadowCountsOutcomesUnderItsOwnPrefix() {
        // the shadow counters never train the setting: a different prefix from the counters the learned rates read
        assertEquals("fnshadow.", dev.vibeboard.engine.FnKeys.SHADOW_PREFIX); assertTrue(dev.vibeboard.engine.FnKeys.PREFIX != dev.vibeboard.engine.FnKeys.SHADOW_PREFIX)
        val src = java.io.File("src/main/java/dev/vibeboard/engine/FnKeys.kt").readText()
        assertTrue(src.contains("if (shadow) SHADOW_PREFIX else PREFIX"))
    }

    // ---- phase C: the duels

    private fun feedDuel(key: String, cur: Int, alt: Int) { repeat(cur) { AutoSettings.onDuel(key, false, 1) }; repeat(alt) { AutoSettings.onDuel(key, false, 2) } }

    @Test fun theCommaAndPeriodModelIsComparedOnlyWhileTheChooserLooksAndNeverWhenSetByHand() {
        dev.vibeboard.engine.KeyPriors.punctModel = false
        assertFalse(AutoSettings.duelWanted(AutoSettings.K_PUNCT))
        look(100)
        assertTrue(AutoSettings.duelWanted(AutoSettings.K_PUNCT))
        feedDuel(AutoSettings.K_PUNCT, 5, 40)
        assertEquals(45, AutoSettings.duelProgress(AutoSettings.K_PUNCT)[0])
        prefs.edit().putBoolean(AutoSettings.K_PUNCT, false).commit()
        look(200)
        assertFalse(AutoSettings.duelWanted(AutoSettings.K_PUNCT))
        assertEquals(1, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_PUNCT }.state, "set by hand: manual")
    }

    @Test fun theCommaAndPeriodModelSwitchesOnAfterTwoClearLooksAndCloses() {
        dev.vibeboard.engine.KeyPriors.punctModel = false
        look(100); feedDuel(AutoSettings.K_PUNCT, 4, 56); look(200)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_PUNCT), "one look")
        feedDuel(AutoSettings.K_PUNCT, 2, 20); look(900)
        assertEquals(1, AutoSettings.valueFor(prefs, AutoSettings.K_PUNCT))
        assertFalse(AutoSettings.duelWanted(AutoSettings.K_PUNCT), "decided: the window is closed")
        assertFalse(prefs.contains(AutoSettings.K_PUNCT))
        assertEquals(7L, AutoSettings.changes().last()[0])
    }

    @Test fun enoughCasesWithoutAClearAnswerKeepCounting() {
        dev.vibeboard.engine.KeyPriors.punctModel = false
        look(100); feedDuel(AutoSettings.K_PUNCT, 35, 33); look(200); look(900); look(3000)
        assertNull(AutoSettings.valueFor(prefs, AutoSettings.K_PUNCT)); assertTrue(AutoSettings.duelWanted(AutoSettings.K_PUNCT))
        feedDuel(AutoSettings.K_PUNCT, 60, 3); look(4000); look(5000)
        assertEquals(0, AutoSettings.valueFor(prefs, AutoSettings.K_PUNCT), "the other state is clearly worse: keep")
    }

    @Test fun aRepairThatIsOftenRestoredIsSwitchedOffAndOneThatIsNotIsKept() {
        // the stray-space join: 100 joins, 70 restored by the person: the repair is clearly harmful
        look(100)
        repeat(100) { AutoSettings.onDuelCase(AutoSettings.K_STRAY) }; repeat(70) { AutoSettings.onDuelRestored(AutoSettings.K_STRAY) }
        look(200); look(900)
        assertEquals(0, AutoSettings.valueFor(prefs, AutoSettings.K_STRAY), "switched off")
        // the missing-space repair: 100 repairs, 3 restored: keep
        repeat(100) { AutoSettings.onDuelCase(AutoSettings.K_REPAIR) }; repeat(3) { AutoSettings.onDuelRestored(AutoSettings.K_REPAIR) }
        look(1000)
        assertEquals(1, AutoSettings.valueFor(prefs, AutoSettings.K_REPAIR), "kept as a decision")
        assertFalse(AutoSettings.duelWanted(AutoSettings.K_REPAIR), "decided: the window is closed")
    }

    @Test fun aRepairCaseCountsOnlyWhileTheSettingIsOnAndTheChooserLooks() {
        look(100)
        AutoSettings.onDuelCase(AutoSettings.K_REPAIR); AutoSettings.onDuelCase(AutoSettings.K_REPAIR); AutoSettings.onDuelRestored(AutoSettings.K_REPAIR)
        assertEquals(2, AutoSettings.duelProgress(AutoSettings.K_REPAIR)[0], "one kept and one restored")
        prefs.edit().putBoolean(AutoSettings.K_REPAIR, false).commit(); look(200)
        AutoSettings.onDuelCase(AutoSettings.K_REPAIR)
        assertEquals(2, AutoSettings.duelProgress(AutoSettings.K_REPAIR)[0], "set by hand: nothing counted")
        assertEquals(1, AutoSettings.rows(prefs).first { it.key == AutoSettings.K_REPAIR }.state)
    }

    @Test fun theSplitIsComparedLikeTheSpellingChannelAndNeverWhenSetByHand() {
        dev.vibeboard.shadow.LiveDecoder.eagerSplit = true
        look(100); assertTrue(AutoSettings.duelWanted(AutoSettings.K_SPLIT))
        repeat(100) { AutoSettings.onDuel(AutoSettings.K_SPLIT, true, 1) }; repeat(5) { AutoSettings.onDuel(AutoSettings.K_SPLIT, true, 2) }
        look(200)
        assertEquals(1, AutoSettings.valueFor(prefs, AutoSettings.K_SPLIT), "the other state is clearly worse: keep")
        assertFalse(AutoSettings.duelWanted(AutoSettings.K_SPLIT))
    }

    @Test fun theNumberRowIsComparedAndChosenLikeTheCommaAndPeriodModel() {
        dev.vibeboard.engine.KeyPriors.numberRowByTouch = true
        look(100); assertTrue(AutoSettings.duelWanted(AutoSettings.K_NUMROW))
        repeat(100) { AutoSettings.onDuel(AutoSettings.K_NUMROW, true, 1) }; repeat(6) { AutoSettings.onDuel(AutoSettings.K_NUMROW, true, 2) }
        look(200)
        assertEquals(1, AutoSettings.valueFor(prefs, AutoSettings.K_NUMROW), "the other state is clearly worse: keep")
        assertFalse(AutoSettings.duelWanted(AutoSettings.K_NUMROW))
        val src = java.io.File("src/main/java/dev/vibeboard/collect/Collector.kt").readText()
        assertTrue(src.contains("NumRowShadow.onTap(tap, store, w)"), "the number row shadow sees every collected tap")
    }
}
