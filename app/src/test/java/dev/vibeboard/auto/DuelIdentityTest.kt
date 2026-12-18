// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.auto

import helium314.keyboard.latin.utils.prefs
import android.content.Context
import dev.vibeboard.engine.FnKeys
import dev.vibeboard.engine.KeyPriors
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.SpaceRepair
import dev.vibeboard.shadow.StrayJoin
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.security.MessageDigest
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The seven typing choosers (spelling channel, function-key targets, comma and period, split, the two space repairs, number row) decide from labeled cases. They share one mechanism since the
 * refactor that made them one [AutoSettings.Duel] each; this test pins that nothing they decide changed.
 *
 * The same random evidence streams (fixed seeds) were fed to the code BEFORE the refactor (three near-copies of the evaluate, propose, tally and persist code) and the SHA-256 of everything observable
 * after every look was recorded in [GOLDEN]: the stored list (states, tallies, evidence numbers, the log of every change), the comparison windows (which hooks count), the screen rows. The test feeds the
 * same streams to the current code and compares: a different decision, a different tally, a different window or a different stored number anywhere in 8 x 3,000 looks changes the digest.
 * The streams cover manual values appearing and going, the switch turned off and on, crashes (every choice goes back), the long retest, tallies restarting when a setting changes under them and hooks
 * that report the other state.
 */
@RunWith(RobolectricTestRunner::class)
class DuelIdentityTest {
    private lateinit var prefs: android.content.SharedPreferences

    @Before fun fresh() {
        val ctx = RuntimeEnvironment.getApplication()
        prefs = ctx.prefs()   // the settings file the keyboard reads (device-protected storage)
        prefs.edit().clear().commit()
        AutoSettings.resetForTest()
        AutoSettings.refresh(prefs)
        setStatics(null)
    }

    private val keys = listOf(AutoSettings.K_SPELL, AutoSettings.K_FN, AutoSettings.K_PUNCT, AutoSettings.K_SPLIT, AutoSettings.K_REPAIR, AutoSettings.K_STRAY, AutoSettings.K_NUMROW)
    private val defaults = mapOf(
        AutoSettings.K_SPELL to LiveDecoder.DEFAULT_SPELLING_CHANNEL, AutoSettings.K_FN to FnKeys.DEFAULT, AutoSettings.K_PUNCT to KeyPriors.DEFAULT_PUNCT_MODEL,
        AutoSettings.K_SPLIT to LiveDecoder.DEFAULT_EAGER_SPLIT, AutoSettings.K_REPAIR to SpaceRepair.DEFAULT, AutoSettings.K_STRAY to StrayJoin.DEFAULT, AutoSettings.K_NUMROW to KeyPriors.DEFAULT_NUMBER_ROW_TOUCH,
    )

    /** what the settings' readers do at a field start: the value in effect (the person's, else the automatic one, else the default) goes into the live setting; null puts every default back */
    private fun setStatics(effective: ((String) -> Boolean)?) {
        fun v(k: String) = effective?.invoke(k) ?: defaults.getValue(k)
        LiveDecoder.spellingChannel = v(AutoSettings.K_SPELL); FnKeys.on = v(AutoSettings.K_FN); KeyPriors.punctModel = v(AutoSettings.K_PUNCT)
        LiveDecoder.eagerSplit = v(AutoSettings.K_SPLIT); SpaceRepair.enabled = v(AutoSettings.K_REPAIR); StrayJoin.enabled = v(AutoSettings.K_STRAY); KeyPriors.numberRowByTouch = v(AutoSettings.K_NUMROW)
    }

    private fun live(k: String): Boolean = when (k) {
        AutoSettings.K_SPELL -> LiveDecoder.spellingChannel; AutoSettings.K_FN -> FnKeys.on; AutoSettings.K_PUNCT -> KeyPriors.punctModel
        AutoSettings.K_SPLIT -> LiveDecoder.eagerSplit; AutoSettings.K_REPAIR -> SpaceRepair.enabled; AutoSettings.K_STRAY -> StrayJoin.enabled; else -> KeyPriors.numberRowByTouch
    }

    private fun wanted(): String = "${AutoSettings.spellWanted()}${AutoSettings.fnWanted()}${FnKeys.shadowWanted}" + listOf(AutoSettings.K_PUNCT, AutoSettings.K_SPLIT, AutoSettings.K_REPAIR, AutoSettings.K_STRAY, AutoSettings.K_NUMROW).joinToString("") { "${AutoSettings.duelWanted(it)}" }

    private fun run(seed: Long, steps: Int, md: MessageDigest): Pair<Int, Int> {
        AutoSettings.resetForTest(); prefs.edit().clear().commit(); AutoSettings.refresh(prefs); setStatics(null)
        val r = Random(seed)
        val pOther = DoubleArray(keys.size) { listOf(0.5, 0.3, 0.7, 0.9, 0.1, 0.45, 0.62)[r.nextInt(7)] }
        var words = 0L
        var changes = 0; val lastChanges = IntArray(32); var decided = 0
        val ctx = RuntimeEnvironment.getApplication()
        for (step in 0 until steps) {
            words += 20 + r.nextInt(180)
            if (step % 500 == 499) for (i in pOther.indices) pOther[i] = listOf(0.5, 0.3, 0.7, 0.9, 0.1, 0.45, 0.62)[r.nextInt(7)]   // the person's typing changes
            for ((i, k) in keys.withIndex()) {
                repeat(r.nextInt(7)) {
                    val curOn = if (r.nextInt(400) == 0) !live(k) else live(k)   // now and then a hook that reports the other state
                    val other = r.nextDouble() < pOther[i]
                    val res = if (r.nextInt(12) == 0) 3 else if (other) 2 else 1
                    when (k) {
                        AutoSettings.K_SPELL -> AutoSettings.onSpellWord(curOn, if (r.nextInt(6) == 0) 0 else res)
                        AutoSettings.K_FN -> AutoSettings.onFnPress(curOn, res)
                        AutoSettings.K_REPAIR, AutoSettings.K_STRAY -> { AutoSettings.onDuelCase(k); if (other && r.nextInt(3) > 0) AutoSettings.onDuelRestored(k); if (r.nextInt(20) == 0) AutoSettings.onDuel(k, curOn, res) }
                        else -> AutoSettings.onDuel(k, curOn, res)
                    }
                }
            }
            if (r.nextInt(400) == 0) { val k = keys[r.nextInt(keys.size)]; if (prefs.contains(k)) prefs.edit().remove(k).commit() else prefs.edit().putBoolean(k, r.nextBoolean()).commit() }
            if (r.nextInt(800) == 0) { prefs.edit().putBoolean(AutoSettings.PREF_ON, !AutoSettings.enabled(prefs)).commit(); AutoSettings.refresh(prefs) }
            if (r.nextInt(700) == 0) { AutoSettings.onCrash(ctx); AutoSettings.clearBansForTest() }   // the revert and the pause are pinned here as they were; the remembered option is new and has its own test (AutoCrashBanTest)
            AutoSettings.evaluateTypingForTest(prefs, words)
            setStatics { k -> if (prefs.contains(k)) prefs.getBoolean(k, false) else AutoSettings.valueFor(prefs, k)?.let { it == 1 } ?: defaults.getValue(k) }
            val rows = AutoSettings.rows(prefs).filter { it.key != AutoSettings.K_FORGIVE }   // (the forgiving space bar is not a duel: it has its own tests, AutoSpaceSettingsTest)
            rows.forEachIndexed { i, x -> if (x.changes > lastChanges[i]) changes += x.changes - lastChanges[i]; lastChanges[i] = x.changes }
            decided = maxOf(decided, rows.count { it.phase == AutoRules.DECIDED })
            val line = AutoSettings.encode() + "|" + wanted() + "|" + rows.joinToString(";") { "${it.key},${it.state},${it.value},${it.phase},${it.changes},${it.evidence},${it.sinceWords}" } + "|" +
                AutoSettings.changes().joinToString(";") { it.joinToString(",") } + "|" + keys.joinToString("") { if (live(it)) "1" else "0" } + "\n"
            md.update(line.toByteArray())
            if (seed == 7919L && blob.isEmpty() && step >= 1200 && AutoSettings.enabled(prefs) && rows.count { it.phase == AutoRules.DECIDED } >= 4) { blob = AutoSettings.encode(); blobFacts = facts() }
        }
        return changes to decided
    }

    private var blob = ""
    private var blobFacts = ""

    /** the decided value and the pending candidate of every chooser, whatever the stored preferences say (the screen's rows show the person's own value for a setting they set) */
    private fun chooserValues(): String {
        val f = AutoSettings::class.java.getDeclaredField("states"); f.isAccessible = true
        @Suppress("UNCHECKED_CAST") val st = f.get(AutoSettings) as Array<AutoRules.ChooserState>
        return st.take(AutoSettings.C_FORGIVE).joinToString(",") { "${it.value}/${it.pending}/${it.ruleVersion}" }
    }

    /** what a reader of the stored list sees: every row, the two older tallies and the progress of each duel */
    private fun facts(): String = AutoSettings.rows(prefs).filter { it.key != AutoSettings.K_FORGIVE }.joinToString(";") { "${it.key},${it.phase},${it.changes},${it.evidence},${it.sinceWords}" } + "|" + chooserValues() + "|" +
        AutoSettings.spellTally().joinToString(",") + "|" + AutoSettings.fnTally().joinToString(",") + "|" + keys.drop(2).joinToString(",") { AutoSettings.duelProgress(it).joinToString("/") }

    /** a list written by the code before the refactor (taken from the stream of seed 7919: switch on, several choosers decided, one still counting, tallies, a log) loads unchanged and is written back unchanged */
    @Test fun aStoredListOfTheCurrentFormatLoadsUnchanged() {
        AutoSettings.resetForTest(); prefs.edit().clear().commit(); AutoSettings.refresh(prefs)
        assertTrue(AutoSettings.enabled(prefs))
        AutoSettings.decode(BLOB)
        assertEquals(BLOB_FACTS, facts(), "the stored numbers are read into the same choosers and tallies")
        assertEquals(BLOB, AutoSettings.encode(), "and written back as the same list")
        // an older list (written before the duels and the safety numbers existed) still loads: cut the phase C numbers and the safety numbers, nothing is read from them
        val older = BLOB.split(',').dropLast(12 * 5 + 4).joinToString(",")
        AutoSettings.resetForTest(); AutoSettings.refresh(prefs); AutoSettings.decode(older)
        assertEquals(BLOB_FACTS.substringBefore('|').let { it.split(';').size }, AutoSettings.rows(prefs).count { it.key != AutoSettings.K_FORGIVE })
    }

    @Test fun theSevenChoosersDecideExactlyAsBeforeTheRefactor() {
        val md = MessageDigest.getInstance("SHA-256")
        var changes = 0; var decided = 0
        for (seed in 1L..8L) { val (c, d) = run(seed * 7919L, 3000, md); changes += c; decided += d }
        val digest = md.digest().joinToString("") { "%02x".format(it) }
        println("DUEL IDENTITY: digest $digest, $changes changes, $decided choosers decided at most per run, summed")
        println("DUEL BLOB: $blob")
        println("DUEL BLOBFACTS: $blobFacts")
        assertTrue(changes >= 20, "the streams must make decisions: $changes")
        assertEquals(GOLDEN, digest, "a decision, a tally, a window or a stored number differs from the code before the refactor")
    }

    private companion object {
        const val GOLDEN = "085b5ca9399dfd07c8dd0b59735b248695ec3d0165b1ca9d423579d2a15c3389"
        const val BLOB = "1,2,0,0,189374,-1,0,0,0,-2147483648,0,0,2,0,-1,0,0,0,-2147483648,0,0,2,0,-1,0,0,0,-2147483648,0,0,2,0,-1,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,9,7,0,1,1,2418,8,1,0,1,2867,6,0,1,1,6279,7,0,1,1,45269,8,1,0,1,47012,6,0,1,1,49308,5,0,1,1,62333,6,0,1,1,93676,7,0,1,1,189374,0,0,0,-2147483648,0,0,2,0,-1,0,0,0,-2147483648,0,0,2,0,782,0,0,0,-2147483648,0,0,2,0,588,15,54,12,0,35,50,0,1,1,189374,-2147483648,188858,0,2,1,918,6,68,0,1,1,189182,-2147483648,0,0,2,0,93,58,6,1,0,0,0,-2147483648,0,0,2,0,512,452,475,1,1,1,44124,-2147483648,0,0,2,0,283,43,17,1,1,1,45027,-2147483648,0,0,2,0,225,48,14,1,0,0,1000,86458"
        const val BLOB_FACTS = "vb_llm_wait_ms,0,0,-1,0;vb_llm_thread_preset,0,0,-1,0;vb_llm_threads_wait,0,0,-1,0;vb_shadow_sample_every,0,0,-1,0;vb_learned_weights,0,0,-1,0;vb_punct_model,1,1,918,189374;vb_eager_split,1,0,93,189182;vb_repair_missing_spaces,0,0,512,0;vb_repair_stray_spaces,1,0,283,44124;vb_number_row_by_touch,1,0,225,45027;vb_function_key_targets,0,0,588,0;vb_spelling_channel,0,0,782,0|0/-2147483648/2,0/-2147483648/2,0/-2147483648/2,0/-2147483648/2,0/-2147483648/2,0/-2147483648/2,1/-2147483648/2,1/-2147483648/2,0/-2147483648/2,1/-2147483648/2,1/-2147483648/2|15,54,12|35,50|74/60,64/60,927/60,60/60,62/60"
    }
}
