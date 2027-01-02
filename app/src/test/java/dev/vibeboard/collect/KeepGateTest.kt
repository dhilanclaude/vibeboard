// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The one gate for everything that is kept ([Keep]): every store refuses its write entry points while a private field is open, so a consumer that
 * writes from a private field (a new one included) is refused at the store; and every file of the app's own code that persists something is either
 * such a gated store or a reviewed exception, so a new store without the gate fails here.
 */
class KeepGateTest {
    @BeforeTest fun open() { Keep.resetForTest() }
    @AfterTest fun close() { Keep.resetForTest() }

    private fun tap(code: Int = 'a'.code) = TestKb.tap(code, 1000L)

    @Test fun everyStatisticsWriteIsRefusedWhileTheFieldIsPrivate() {
        val s = StatsStore()
        val w = 2900
        Keep.setPrivate(true)
        s.count(w, "x"); s.count(w, Counter.CHARS, 5)
        s.addTapObservation(tap(), w); s.addSpecialTap(tap(' '.code), w, true); s.addSpaceSampleOnly(tap(' '.code), w)
        s.addSwipeSums(0, w, DoubleArray(dev.vibeboard.engine.swipe.SwipeSums.N + 1))
        s.addNearEdge(EdgeKey(0, w, 0, 0, 0, 0, 'a'.code), true)
        assertTrue(s.isEmpty(), "nothing reached the statistics")
        assertTrue(Keep.refusedCount() >= 7)
        Keep.setPrivate(false)
        s.count(w, "x")
        assertEquals(1L, s.counter(w, "x"), "the gate opens again with the next ordinary field")
    }

    @Test fun theLogsRefuseWhileTheFieldIsPrivate() {
        val timing = TimingLog { 20000L }
        val tuning = TuningLog { 20000L }
        Timing.log = timing
        try {
            Keep.setPrivate(true)
            Timing.record("stage", 3f, 1)
            assertTrue(timing.isEmpty(), "no timing entry")
            assertEquals(0L, tuning.begin(0, 3, emptyList(), "abc", emptyList()), "no suggestion-log event")
            assertTrue(tuning.isEmpty())
        } finally { Timing.log = null }
    }

    @Test fun aTicketFromAPrivateFieldNeverKeepsAndOneFromBeforeIsVoidAfterOne() {
        val before = Keep.ticket()
        assertTrue(Keep.allowed(before))
        Keep.setPrivate(true)
        val inside = Keep.ticket()
        Keep.setPrivate(false)
        assertFalse(Keep.allowed(inside), "begun in the private field")
        assertFalse(Keep.allowed(before), "begun before it: a private field started since")
        assertTrue(Keep.allowed(Keep.ticket()))
    }

    @Test fun lateEntriesAreRefusedForAMomentAfterAPrivateField() {
        Keep.lateMs = 60_000L
        try {
            Keep.setPrivate(true); Keep.setPrivate(false)
            assertTrue(Keep.allowed())
            assertFalse(Keep.allowedLate())
        } finally { Keep.lateMs = 2_000L }
    }

    /**
     * Files of the app's own code (dev.vibeboard) that persist something, and where their gate is. A new file that persists must be added here
     * after review: either its write entry points call [Keep.allowed] (name the file that holds that gate) or it is a reviewed exception (settings
     * screens and user actions, copies of data that is already kept).
     */
    private val persisting = mapOf(
        "collect/VbCollect.kt" to "gate:collect/Stats.kt,collect/Logs.kt",           // statistics, timing and suggestion log: gated in the stores
        "collect/CorrLogStore.kt" to "gate:collect/CorrLogStore.kt",                  // the correction log
        "collect/FieldLearn.kt" to "exception: reads the per-field switch values (booleans) and the state Keep sets; stores nothing typed",
        "collect/FieldTable.kt" to "exception: the table of the page: reads and writes the per-field switch booleans only; stores nothing typed",
        "collect/SecureStore.kt" to "exception: the encrypted container, writes what its gated owner holds",
        "collect/BackupTransport.kt" to "exception: copies of stores that are already kept",
        "collect/HealthLog.kt" to "exception: health counters: a private file of fixed counter names (nine, no text, no field, no device data) left by the crash handler and read at the next start, then counted through Collector.countHealth (collection switch only; dropped when it is off)",
        "collect/ExitLog.kt" to "exception: exit counters by build: a private file of numbers only (the newest processed time and one versionCode with its first-seen time per line, at most 16 lines, no text, no field, no device data) and counters exit.REASON.vNNN made from the system's exit records (reason, signal number, importance, time), counted through Collector.countExit (collection switch only; owner-approved numbers-only evaluation counters; not on the share allowlist)",
        "collect/VbBackupAgent.kt" to "exception: the restore of the backup copy: streams the saved files back through AtomicFiles; it reads the copies the gated backup wrote and holds no text of its own",
        "collect/AtomicFiles.kt" to "exception: a helper that replaces a small file whole; what it writes is handed over by callers that are gated (the correction log counters) or are user actions (the blacklist)",
        "collect/ui/LearnedListDialog.kt" to "exception: settings screen (the Hide dictionary words checkbox: one boolean, no typed content)",
        "collect/ui/BackupControls.kt" to "exception: settings screen",
        "collect/ui/VibeboardDataScreen.kt" to "exception: settings screen (a preference switch of the editor trace, set after its confirmation dialog)",
        "collect/ui/DeveloperScreen.kt" to "exception: settings screen (the editor trace switch set after its confirmation dialog, the context weight)",
        "collect/ShareFiles.kt" to "exception: the share export: a numbers-only text built by an allowlist (ShareExport) from what the stores hold under their own gates, written to the cache only on the person's tap on Share; the install identifier is a random number",
        "collect/ui/ShareScreen.kt" to "exception: settings screen (writes the share file after a tap on Share, through ShareFiles)",
        "typingtest/TypingTestStore.kt" to "exception: the known-phrase typing test (Developer > Testing; a person types public phrases into the test screen's own field on purpose): two tables of NUMBERS (scores, counts, times, the week), never a typed or shown text; the app's own fields are not collected from, so no field gate applies; deleted by Erase and by its own button",
        "settings/KeysSetupStep.kt" to "exception: setup screen (writes the key targets preference and the pause button switch after a tap on Continue, never anything typed)",
        "settings/MergedRows.kt" to "exception: settings screen (rows that write the stored preferences of the old switches)",
        "settings/SwipeStartSlider.kt" to "exception: settings screen (the swipe start allowance slider writes its one setting value, never anything typed)",
        "settings/PopupMenusModel.kt" to "exception: settings screen (the long-press menus the person makes on purpose: entries chosen on the screen, never text typed in a field; kept in one preference that no statistics or share export reads)",
        "settings/PopupMenusScreen.kt" to "exception: settings screen (the switch for web address fields writes one boolean setting value, never anything typed)",
        "settings/YourChanges.kt" to "exception: settings screen (a revert removes the stored values of the settings it lists, never anything typed)",
        "personal/ClipRetention.kt" to "exception: preferences only (the clipboard retention time's number and unit, written from its settings dialog on OK or Default, never anything typed)",
        "settings/DefaultsMigration.kt" to "exception: preferences only (the one-time migration of defaults and the recommended-defaults action write setting values, never anything typed)",
        "llm/LanguageModelScreen.kt" to "exception: settings screen",
        "llm/LlmSetup.kt" to "exception: model import and its settings",
        "llm/ModelMemo.kt" to "exception: the installed model name, size, SHA-256 and file name in the settings (no typed text)",
        "auto/AutoSettings.kt" to "exception: \"Let the keyboard choose\": one list of integers (counts of answer times, chosen values, a log of changes), no text and no field; fed from the decision record, which exists only for fields that are collected from",
        "auto/AutoSettingsScreen.kt" to "exception: settings screen",
        "auto/AutoSetupStep.kt" to "exception: setup step (the switch)",
        "llm/ModelSuggest.kt" to "exception: settings screen (the card dismissal switch; no typed text)",
        "engine/KeyPriors.kt" to "exception: settings (the old key-target switch migrated to the new setting once)",
        "engine/TestHook.kt" to "exception: the hidden test hook (off by default): its own switch and the time it was turned on, written when it switches itself off after an hour; never anything typed",
        "typing/SepStats.kt" to "exception: reads the calling thread's own scheduler statistics file (the run-queue time) and writes nothing; its records are numbers in the timing histograms, gated as the other timing stages",
        "typing/ThreadPrio.kt" to "exception: the emulator probe (a hidden test file, off by default) writes the nice values the system accepts and the names and nice values of the keyboard's own threads, never anything typed",
        "start/StartSuggestionsScreen.kt" to "exception: settings screen",
        "collect/VbLearner.kt" to "gate:collect/VbLearner.kt",                      // learned decision weights: onWord, onTap, onTaught pass Keep.allowed()
        "personal/VbPersonal.kt" to "gate:personal/VbPersonal.kt",                    // personal word store: recording passes allowed()
        "typing/LearnedCapitals.kt" to "gate:typing/LearnedCapitals.kt",              // learned capitals
        "typing/LearnedCorrections.kt" to "gate:typing/LearnedCorrections.kt",        // learned corrections
    )
    /** in-memory sinks that outlive a field (no file): each passes the gate */
    private val memorySinks = listOf("typing/EditorTrace.kt", "shadow/SpaceRepair.kt", "shadow/CascadeLive.kt")

    private val gateCall = Regex("""Keep\.(allowed|allowedWords|wordsFor)\(""")

    private val persistsRe =Regex("""SecureStore\(|FileOutputStream|openFileOutput|AtomicFile|\.writeBytes\(|\.writeText\(|\.edit\(\)|\.edit\s*\{|RandomAccessFile|Files\.write""")

    private fun sourceRoot(): File = listOf(File("src/main/java/dev/vibeboard"), File("app/src/main/java/dev/vibeboard")).firstOrNull { it.isDirectory }
        ?: fail("source tree not found from ${File(".").absolutePath}")

    @Test fun everyFileThatPersistsIsBehindTheGateOrAReviewedException() {
        val root = sourceRoot()
        val found = root.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") && persistsRe.containsMatchIn(it.readText()) }
            .map { it.relativeTo(root).path.replace(File.separatorChar, '/') }.toSortedSet()
        val unknown = found - persisting.keys
        assertTrue(unknown.isEmpty(), "new persisting code, not reviewed for private fields (add it to the table with its gate): $unknown")
        for ((file, how) in persisting) {
            if (!how.startsWith("gate:")) continue
            // the word stores ask the words gate of the open field's class (Keep.wordsFor / Keep.allowedWords: the per-field "learn words here" switch), every other store the general one
            for (g in how.removePrefix("gate:").split(',')) assertTrue(gateCall.containsMatchIn(File(root, g).readText()), "$file: its gate in $g calls Keep.allowed, Keep.allowedWords or Keep.wordsFor")
        }
        for (f in memorySinks) assertTrue(File(root, f).readText().contains("Keep.allowed("), "$f passes the gate")
    }
}
