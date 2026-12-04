// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Nothing the user typed goes to the log (the log is kept in memory, printed to logcat and written into crash reports and the saved log).
 * These four log calls used to put a word, or the text before the cursor, into their message; they now carry lengths only.
 * A call that is added back with the typed text in it fails here.
 */
class PrivacyLogsTest {
    private val appDir = File(".").absoluteFile.let { if (File(it, "src/main").isDirectory) it else File(it, "app") }.canonicalFile
    private fun src(rel: String) = File(appDir, "src/main/java/helium314/keyboard/latin/$rel").readText()

    @Test fun noWordInThoseLogMessages() {
        val ric = src("RichInputConnection.java")
        assertTrue(!Regex("""Log\.w\(TAG, "did set " \+ text""").containsMatchIn(ric), "RichInputConnection logs the typed text")
        val ebd = src("dictionary/ExpandableBinaryDictionary.java")
        assertTrue(!Regex("""Cannot add unigram entry\. word: " \+ word\)""").containsMatchIn(ebd), "ExpandableBinaryDictionary logs a word")
        val df = src("DictionaryFacilitatorImpl.kt")
        assertTrue(!Regex("""Exception while trying to (add|remove) word \\"[$]word""").containsMatchIn(df), "DictionaryFacilitatorImpl logs a word")
        assertTrue(ric.contains("did set text of length") && ebd.contains("word length") && df.contains("(length \${word.length})"), "the length-only messages are gone: update this test with them")
    }
}
