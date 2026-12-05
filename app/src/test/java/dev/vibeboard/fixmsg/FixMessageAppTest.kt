// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import android.text.InputType
import dev.vibeboard.collect.ShareAllowlist
import dev.vibeboard.engine.fixmsg.AppliedChange
import dev.vibeboard.engine.fixmsg.FieldSnapshot
import dev.vibeboard.engine.fixmsg.Proposal
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Fix this message" in the app (docs/engine-decoder.md, "Fix this message"): which fields it refuses, the counters, and that nothing of the text is kept or written anywhere. */
class FixMessageAppTest {
    private val T = InputType.TYPE_CLASS_TEXT

    @AfterTest fun tearDown() { FixCounters.sink = { n, by -> try { dev.vibeboard.collect.VbCollect.countOnly(n, by) } catch (_: Throwable) {} } }

    // ---- the guards
    @Test fun passwordFieldsOfEveryKindAreRefusedQuietly() {
        for (v in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
            assertEquals(FixGuard.PASSWORD, FixGuard.refusal(T or v))
        assertEquals(FixGuard.PASSWORD, FixGuard.refusal(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        assertEquals(FixGuard.PASSWORD, FixGuard.refusal(T or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_VARIATION_PASSWORD))   // flags do not hide it
    }

    @Test fun addressNumberPhoneDateAndTypelessFieldsAreRefused() {
        for (v in listOf(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_URI))
            assertEquals(FixGuard.FIELD, FixGuard.refusal(T or v))
        for (c in listOf(InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME, InputType.TYPE_NULL))
            assertEquals(FixGuard.FIELD, FixGuard.refusal(c))
        assertEquals(FixGuard.FIELD, FixGuard.refusal(T or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))      // a field that asks for no suggestions (user names, codes)
    }

    @Test fun ordinaryTextFieldsAreAllowed() {
        assertNull(FixGuard.refusal(T))
        assertNull(FixGuard.refusal(T or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        assertNull(FixGuard.refusal(T or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE))
        assertNull(FixGuard.refusal(T or InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT))
        assertNull(FixGuard.refusal(T or InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT))
    }

    // ---- the counters
    @Test fun everyCounterIsOnTheShareAllowlistAndShortEnough() {
        for (n in FixCounters.COUNTER_NAMES) assertTrue(ShareAllowlist.counterAllowed(n), "not on the allowlist: $n")
        assertTrue(FixCounters.COUNTER_NAMES.all { it.length <= 80 })
        assertEquals(FixCounters.COUNTER_NAMES.size, FixCounters.COUNTER_NAMES.toSet().size)
    }

    @Test fun theSourceCountsOnlyNamesOfTheList() {
        val names = FixCounters.COUNTER_NAMES.toSet()
        var found = 0
        for (f in sources()) {
            for (m in Regex("\"(fixmsg\\.[a-z_.0-9]+)\"").findAll(f.readText())) {
                found++
                if (f.name == "FixMessage.kt") assertTrue(m.groupValues[1] in names || m.groupValues[1] == "fixmsg.proposed.", "unknown counter ${m.groupValues[1]} in ${f.name}")
            }
        }
        assertTrue(found >= 20, "found only $found counter names in the source")
    }

    @Test fun countersAreNumbersOnly() {
        val seen = ArrayList<Pair<String, Long>>()
        FixCounters.sink = { n, by -> seen.add(n to by) }
        FixCounters.count("fixmsg.pressed"); FixCounters.count("fixmsg.applied", 3); FixCounters.count("fixmsg.applied", 0); FixCounters.count(FixCounters.msBucket(2400))
        assertEquals(listOf("fixmsg.pressed" to 1L, "fixmsg.applied" to 3L, "fixmsg.ms.lt3000" to 1L), seen)       // a zero count is not written
        assertEquals("fixmsg.ms.lt500", FixCounters.msBucket(499)); assertEquals("fixmsg.ms.lt1000", FixCounters.msBucket(500))
        assertEquals("fixmsg.ms.lt10000", FixCounters.msBucket(9999)); assertEquals("fixmsg.ms.ge10000", FixCounters.msBucket(10000))
    }

    // ---- nothing is kept
    @Test fun everythingOfTheActionIsDroppedWhenTheFieldChanges() {
        fun set(name: String, v: Any?) { val f = FixMessage::class.java.getDeclaredField(name); f.isAccessible = true; f.set(FixMessage, v) }
        fun get(name: String): Any? { val f = FixMessage::class.java.getDeclaredField(name); f.isAccessible = true; return f.get(FixMessage) }
        set("snapshot", FieldSnapshot("a secret message", 0, 0))
        set("proposals", listOf(Proposal(0, 1, "secrt", "secret", 0, 5, 3.0, "", "")))
        set("rejected", BooleanArray(1))
        set("applied", listOf(AppliedChange(0, 1, "secrt", "secret", 0, 5, 0, 6)))
        set("afterSnapshot", FieldSnapshot("a secret message", 0, 0))
        FixMessage.fieldChanged()
        assertNull(get("snapshot")); assertNull(get("afterSnapshot"))
        assertTrue((get("proposals") as List<*>).isEmpty()); assertTrue((get("applied") as List<*>).isEmpty()); assertEquals(0, (get("rejected") as BooleanArray).size)
        assertEquals(FixMessage.State.IDLE, FixMessage.state)
    }

    @Test fun theFeatureWritesNothingAndLogsNothing() {
        val forbidden = listOf("SharedPreferences", "java.io.File", "FileOutputStream", "openFileOutput", "writeText", "android.util.Log", "Log.d(", "Log.i(", "Log.w(", "Log.e(", "Log.v(",
            "putString(", ".edit {", "Timing.record", "SecureStore", "CorrStore", "ClipData", "println(")
        val files = sources()
        assertTrue(files.size >= 2)
        for (f in files) for (w in forbidden) assertTrue(!f.readText().contains(w), "${f.name} contains $w")
    }

    @Test fun theScoredTextNeverLeavesTheDevice() {
        for (f in sources()) { val t = f.readText(); assertTrue(!t.contains("java.net") && !t.contains("okhttp") && !t.contains("HttpURLConnection"), f.name) }
    }

    private fun sources(): List<File> {
        val dir = listOf(File("src/main/java/dev/vibeboard/fixmsg"), File("app/src/main/java/dev/vibeboard/fixmsg")).first { it.isDirectory }
        return dir.listFiles { x -> x.name.endsWith(".kt") }!!.toList().also { assertNotNull(it) }
    }
}
