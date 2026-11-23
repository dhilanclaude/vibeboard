// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.BackupFile
import dev.vibeboard.collect.CorrLog
import dev.vibeboard.collect.CorrRow
import dev.vibeboard.collect.FakeCipher
import dev.vibeboard.collect.SecureStore
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The debug correction log through the real InputLogic: off by default, what an entry holds for an autocorrection, a restore and a pick, nothing
 * in private fields, and none of its text in the numbers-only export, the learned-data backup file or the backed-up folders.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
class VbCorrLogTest : VbInputHarness() {
    private var t = 100_000L
    private val store get() = assertNotNull(VbCollect.corrLogStore())

    @BeforeTest fun setUp() {
        VbCollect.corrCipherForTest = FakeCipher()
        store.clear()
        VbCollect.data()?.clear()
        // "wierd" is autocorrected to "weird" by the keyboard's own rules
        FakeDictionary.typing["wierd"] = listOf(word("weird", 20000000))
        FakeDictionary.valid["weird"] = 4000
        setText("")
    }

    // the switch goes off before the next test's keyboard starts (it would create the log's store before setUp names the fake cipher)
    @AfterTest fun tearDown() { DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); store.clear(); latinIME.prefs().edit { putBoolean(CorrLog.PREF, false) } }

    private fun switch(on: Boolean) { latinIME.prefs().edit { putBoolean(CorrLog.PREF, on) }; setText(text) }

    private fun tapKey(ch: Char, dxP: Float = 0f) { t += 180; VbCollect.onTap(TestKb.tap(ch.code, t, dxP)); key(ch.code) }
    private fun typeTaps(s: String) = s.forEach { if (it == ' ') key(' '.code) else tapKey(it) }

    /** the word is final and every append queued on the background thread has been written */
    private fun settle() {
        VbCollect.keyboardHidden()
        val l = CountDownLatch(1)
        VbCollect.corrLogTask { l.countDown() }
        assertTrue(l.await(10, TimeUnit.SECONDS))
        val c = VbCollect.corrLogCost()
        println("settle: ring ${VbCollect.data()?.tuning?.ring?.size()} builds ${c?.builds} appends ${c?.appends} failed ${c?.failures} stored ${store.size()} untouched ${store.readAll().untouched} problem ${store.problem} ${store.lastError}")
    }

    private fun entries(): List<JsonObject> = store.readAll().entries.map { Json.parseToJsonElement(it) as JsonObject }
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content

    @Test fun offByDefaultNothingIsStored() {
        typeTaps("wierd ")
        assertEquals("weird ", text)
        settle()
        assertEquals(0, store.size())
        assertFalse(File(VbCollect.credentialFilesDir(latinIME), CorrLog.FILE).exists())
    }

    @Test fun anAutocorrectionIsLoggedWithWhatEachSideDidAndAnUntouchedWordIsOnlyCounted() {
        switch(true)
        typeTaps("zorblax wierd ")
        assertEquals("zorblax weird ", text)
        settle()
        val e = entries().single()
        assertEquals("wierd", e.s("typed"))
        assertEquals("weird", (e["heliboard"] as JsonObject).s("out"))
        assertEquals("heliboard", e.s("live")); assertEquals("weird", e.s("committed")); assertEquals("weird", e.s("kept")); assertEquals("kept", e.s("how"))
        assertEquals(helium314.keyboard.latin.BuildConfig.VERSION_CODE.toString(), e.s("app"))
        assertTrue(e.s("t")!!.matches(Regex("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\dZ")), "minute only: ${e.s("t")}")
        assertTrue(e.keys.none { it.contains("package") || it.contains("field") }, "no app or field name: ${e.keys}")
        assertEquals(1L, store.readAll().untouched, "zorblax was left alone: counted, not stored")
        // the file holds no plain text
        val raw = File(VbCollect.credentialFilesDir(latinIME), CorrLog.FILE).readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("wierd" in raw || "weird" in raw)
        // the viewer's row and filters
        val row = assertNotNull(CorrRow.parse(store.readAll().entries.single()))
        assertFalse(row.wrong)
    }

    @Test fun aRestoredAutocorrectionAndAPickAreLoggedAsSuch() {
        switch(true)
        typeTaps("wierd "); assertEquals("weird ", text)
        backspace()                                                        // reverts the autocorrection (HeliBoard's behaviour in this harness)
        assertEquals("wierd", text)
        key(' '.code)
        typeTaps("wierd")
        pick("weird")
        settle()
        val all = entries()
        val restored = all.single { it.s("how") == "restored" }
        assertEquals("wierd", restored.s("typed")); assertEquals("weird", restored.s("committed")); assertEquals("wierd", restored.s("kept"))
        assertTrue(CorrRow.parse(restored.toString())!!.wrong, "what acted is not what was kept")
        val picked = all.single { it.s("how") == "picked" }
        assertEquals("weird", picked.s("kept"))
    }

    @Test fun theTypedStringTappedInTheStripOfAResumedWordIsARestore() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }   // the Vibeboard default: Backspace resumes the word with its strip
        switch(true)
        FakeDictionary.typing["recieve"] = listOf(word("receive", 20000000))
        // a restored word is not corrected again, so each round uses its own word
        for ((resumedTwice, typed, corrected) in listOf(Triple(false, "wierd", "weird"), Triple(true, "recieve", "receive"))) {
            store.clear(); setText("")
            typeTaps("we saw $typed "); assertEquals("we saw $corrected ", text)
            backspace()
            assertEquals("we saw $corrected", text)
            // on a phone the editor's cursor report after the resume resumes the same word a second time (seen on the emulator)
            if (resumedTwice) VbCollect.composingRestarted(corrected)
            pick(typed)
            assertEquals("we saw $typed ", text)
            typeTaps("dog today ")
            settle()
            val restored = entries().single { it.s("typed") == typed }
            assertEquals("restored", restored.s("how"), "resumed twice: $resumedTwice"); assertEquals(typed, restored.s("kept"))
        }
    }

    @Test fun switchingOffStopsLoggingAndKeepsTheEntriesClearDeletesThem() {
        switch(true)
        typeTaps("wierd "); settle()
        assertEquals(1, store.size())
        switch(false)
        typeTaps("wierd "); settle()
        assertEquals(1, store.size(), "off: nothing new, the old entry stays")
        store.clear()
        assertEquals(0, store.size())
        assertFalse(File(VbCollect.credentialFilesDir(latinIME), CorrLog.FILE).exists())
    }

    @Test fun nothingIsLoggedOrCountedInPrivateFields() {
        switch(true)
        val private = listOf(
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        )
        for (it in private) { setInputType(it); setText(""); typeTaps("hello wierd "); settle() }
        setInputType(InputType.TYPE_CLASS_TEXT)
        ShadowInputMethodService.currentImeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING    // the app asks for no learning
        setText(""); typeTaps("hello wierd "); settle()
        ShadowInputMethodService.currentImeOptions = 0
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }               // incognito from the start of a field
        setText(""); typeTaps("hello wierd "); settle()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        setText(""); typeTaps("hello wierd ")
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, true) }               // switched on in the open field: pending words are dropped
        typeTaps("hello wierd "); settle()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        val r = store.readAll()
        assertEquals(0, r.entries.size, "nothing stored: ${r.entries}")
        assertEquals(0L, r.untouched, "not even counted")
        // and in a normal field it does log
        setText(""); typeTaps("wierd "); settle()
        assertEquals(1, store.size())
    }

    @Test fun theTextNeverReachesTheExportTheBackupFileOrTheBackedUpFolders() {
        switch(true)
        latinIME.prefs().edit { putBoolean(dev.vibeboard.collect.LearnedBackup.PREF, true) }          // the learned-data copy for Android backup is on
        typeTaps("zorblax wierd "); typeTaps("wierd"); pick("weird"); settle()
        assertTrue(store.size() >= 2)
        val words = listOf("zorblax", "wierd", "weird")
        // the numbers-only export
        val out = ByteArrayOutputStream()
        assertTrue(VbCollect.export(out, mapOf("app_version" to "test")))
        val export = GZIPInputStream(out.toByteArray().inputStream()).readBytes().toString(Charsets.UTF_8)
        assertTrue(export.length > 100)
        for (w in words) assertFalse(w in export, "$w in the export")
        // the passphrase backup file of the learned data
        val (file, result) = VbCollect.backupFile("pass phrase".toCharArray(), iterations = 1000)
        assertEquals(VbCollect.BackupResult.OK, result)
        val parts = (BackupFile.decode("pass phrase".toCharArray(), assertNotNull(file)) as BackupFile.Decoded.Ok).parts
        for ((p, bytes) in parts) {
            val plain = try { SecureStore.gunzip(bytes) } catch (_: Exception) { bytes }
            for (w in words) assertFalse(w in plain.toString(Charsets.ISO_8859_1), "$w in backup part $p")
        }
        // everything outside the excluded folders (what Android backup can take): no log file, no text
        val root = VbCollect.credentialFilesDir(latinIME).parentFile!!
        root.walkTopDown().filter { it.isFile && !it.path.contains("/files/vibeboard/") && !it.path.contains("/files/llm/") && !it.path.contains("/files/dicts/") }.forEach { f -> // not dicts/: the installed dictionaries hold every word
            assertFalse(f.name.startsWith("corrlog"), "log file outside the excluded folder: $f")
            val s = f.readBytes().toString(Charsets.ISO_8859_1)
            for (w in words) assertFalse(w in s, "$w in $f")
        }
    }

    @Test fun theLogFileIsInAFolderTheBackupRulesExclude() {
        assertTrue(CorrLog.FILE.startsWith("vibeboard/"))
        val res = latinIME.resources
        for (xml in listOf(R.xml.vb_backup_rules, R.xml.vb_data_extraction_rules)) {
            val p = res.getXml(xml)
            val sections = HashMap<String, MutableSet<String>>()   // section -> excluded file paths
            var section = ""
            while (p.next() != XmlPullParser.END_DOCUMENT) {
                if (p.eventType != XmlPullParser.START_TAG) continue
                when (p.name) {
                    "full-backup-content", "cloud-backup", "device-transfer" -> { section = p.name; sections.getOrPut(section) { HashSet() } }
                    "exclude" -> if (p.getAttributeValue(null, "domain") == "file") sections.getOrPut(section) { HashSet() }.add(p.getAttributeValue(null, "path"))
                }
            }
            assertTrue(sections.isNotEmpty())
            for ((s, paths) in sections) assertTrue(paths.any { CorrLog.FILE.startsWith(it) }, "$s does not exclude ${CorrLog.FILE}: $paths")
        }
    }

    // ---- with the word decoder deciding

    private val lexicon = Lexicon.of("the" to 100000L, "cat" to 8000L, "hat" to 5000L, "is" to 60000L, "it" to 50000L, "go" to 20000L)

    @Test fun theDecodersDecisionItsCandidatesAndContextAreInTheEntry() {
        latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true); putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true) }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        switch(true)
        typeTaps("the "); tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t'); key(' '.code)       // "cst": the a tap slipped onto s
        assertEquals("the cat ", text)
        settle()
        val e = entries().single { it.s("typed") == "cst" }
        assertEquals("decoder", e.s("live").let { if (it == "decoder+model") "decoder" else it })
        val dec = e["decoder"] as JsonObject
        assertEquals("cat", dec.s("out"))
        assertTrue(dec.s("rule")!!.toInt() >= 1, "the decision rule version is recorded: $dec")
        val cands = dec["cands"] as kotlinx.serialization.json.JsonArray
        assertTrue(cands.size in 1..5)
        assertEquals("cat", (cands[0] as JsonObject).s("w"))
        assertEquals("cat", e.s("kept"))
        println("decoder entry: $e")
    }
}
