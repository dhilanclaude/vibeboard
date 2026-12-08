// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.security

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Debug mode keeps its timings and counters but writes no typed word, context, suggestion or clip text to the log (and so not to the in-memory log, crash reports or the
 * exported log file, which all read from it). A source scan: a log call whose arguments name such a value fails the test.
 */
class DebugModeLogsNoTextTest {
    private val root = File("src/main/java")

    // names of values that hold what the person typed, what surrounds it, what was suggested or what was copied
    private val sensitive = "chosenWord|consideredWord|tempWord|typedWord|composingText|ngramContext|suggestions?|suggestedWords|text|word|builder|selection|before|after|appLabel|clipText|query|completion|applicationSpecifiedCompletions\\[i\\]|pseudoTypedWordInfo|first\\.word|wordProperty\\.mWord|word1\\.mWord"
    private val operand = Regex("(?:[+,(]\\s*|\\$\\{?)(?:$sensitive)\\b(?!\\.(?:length|size|isEmpty|isBlank))(?!\\()")

    /** the text of each log call (from the call to the end of the statement) */
    private fun logCalls(f: File): List<Pair<Int, String>> {
        val s = f.readText()
        val java = f.extension == "java"
        val out = mutableListOf<Pair<Int, String>>()
        for (m in Regex("\\bLog\\.[vdiwe]\\(").findAll(s)) {
            val end = if (java) s.indexOf(';', m.range.first) else s.indexOf('\n', m.range.first)
            if (end < 0) continue
            val lineStart = s.lastIndexOf('\n', m.range.first) + 1
            if (s.substring(lineStart, m.range.first).contains("//")) continue   // commented out
            val line = s.substring(0, m.range.first).count { it == '\n' } + 1
            out += line to s.substring(m.range.first, end)
        }
        return out
    }

    @Test fun noLogCallInterpolatesTypedOrCopiedText() {
        val bad = mutableListOf<String>()
        root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.forEach { f ->
            // hardcoded off (DEBUG = false, "data should not be logged even in normal debug mode"); a posture label, not typed text
            if (f.name == "GestureDataGathering.kt" || f.name == "PostureBadge.kt") return@forEach
            for ((line, call) in logCalls(f)) {
                // a quoted label such as "word" or "text" is not an interpolation: only operands outside quotes and ${...} / $name inside quotes count
                if (operand.containsMatchIn(call.replace(Regex("\"[^\"$]*\""), "\"\""))) bad += "${f.name}:$line"
            }
        }
        assertEquals(emptyList(), bad, "log calls that write text")
    }

    @Test fun theKnownSitesAreClean() {
        fun src(p: String) = File(root, p).readText()
        val logic = src("helium314/keyboard/latin/inputlogic/InputLogic.java")
        assertFalse(logic.contains("commitChosenWord() : [\" + chosenWord"), "the committed word")
        assertFalse(logic.contains("NgramContext = \" + ngramContext"), "the context before the cursor")
        val spell = src("helium314/keyboard/latin/spellcheck/AndroidWordLevelSpellCheckerSession.kt")
        assertFalse(spell.contains("[\$text]"), "the checked word")
        assertFalse(spell.contains("builder.append(suggestion)"), "the suggestions")
        val strip = src("helium314/keyboard/latin/suggestions/SuggestionStripView.kt")
        assertFalse(strip.contains("typedWordInfo.word}"), "the toast with the typed word")
    }
}
