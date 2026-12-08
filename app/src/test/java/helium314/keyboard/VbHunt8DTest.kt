// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.keyboard.emoji.SupportedEmojis
import helium314.keyboard.keyboard.internal.keyboard_parser.getEmojiDefaultVersion
import helium314.keyboard.keyboard.internal.keyboard_parser.loadEmojiDefaultVersionsAndPopupSpecs
import helium314.keyboard.latin.App
import helium314.keyboard.latin.common.lastGraphemeLength
import helium314.keyboard.latin.common.splitOnWhitespace
import helium314.keyboard.latin.common.stepsToCharCount
import helium314.keyboard.compat.CompatBreakIterator
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Emoji panel: default skin tone, and backspace over every emoji of the panel. */
@RunWith(RobolectricTestRunner::class)
class VbHunt8DTest {
    /** App.onCreate loads the supported emoji in the background, of this test and of earlier ones: let it finish before the test sets its own state. */
    @org.junit.Before fun settle() { assertTrue(dev.vibeboard.startup.StartupJobs.awaitBackgroundIdle()) }

    private val tones = listOf("🏻", "🏼", "🏽", "🏾", "🏿")
    private fun emojiLines(name: String) = File("src/main/assets/emoji/$name.txt").readLines()

    private fun toneCount(s: String) = s.codePoints().filter { it in 0x1F3FB..0x1F3FF }.count().toInt()

    @Test fun `a default skin tone never shows a mixed tone couple`() {
        val context = ApplicationProvider.getApplicationContext<App>()
        val lines = emojiLines("PEOPLE_AND_BODY").map { it.splitOnWhitespace() }
        val bad = mutableListOf<String>()
        for (tone in tones) {
            context.prefs().edit { putString(Settings.PREF_EMOJI_SKIN_TONE, tone) }
            loadEmojiDefaultVersionsAndPopupSpecs(context)
            for (l in lines) {
                val shown = getEmojiDefaultVersion(l.first())
                val used = shown.codePoints().filter { it in 0x1F3FB..0x1F3FF }.distinct().count()
                if (used > 1) bad.add("$tone: $shown")
            }
        }
        context.prefs().edit { putString(Settings.PREF_EMOJI_SKIN_TONE, "") }
        loadEmojiDefaultVersionsAndPopupSpecs(context)
        assertEquals(emptyList(), bad.take(10))
    }

    @Test fun `a default skin tone the font cannot draw does not hide the emoji`() {
        val context = ApplicationProvider.getApplicationContext<App>()
        context.prefs().edit { putInt(Settings.PREF_EMOJI_MAX_SDK, 24); putString(Settings.PREF_EMOJI_SKIN_TONE, tones[2]) }
        SupportedEmojis.load(context)
        loadEmojiDefaultVersionsAndPopupSpecs(context)
        val neutrals = emojiLines("PEOPLE_AND_BODY").map { it.splitOnWhitespace() }.filter { !SupportedEmojis.isUnsupported(it.first()) }
        // the test must exercise the case: a drawable emoji whose toned version the font cannot draw
        val exercised = neutrals.count { l -> l.any { it.contains(tones[2]) && SupportedEmojis.isUnsupported(it) } }
        val bad = neutrals.map { getEmojiDefaultVersion(it.first()) }.filter { SupportedEmojis.isUnsupported(it) }
        context.prefs().edit { putString(Settings.PREF_EMOJI_SKIN_TONE, ""); remove(Settings.PREF_EMOJI_MAX_SDK) }
        loadEmojiDefaultVersionsAndPopupSpecs(context)
        SupportedEmojis.load(context)
        assertTrue(exercised > 0, "no emoji exercises the case")
        assertEquals(emptyList(), bad.take(10))
    }

    @Test fun `backspace takes every emoji of the panel as one grapheme`() {
        val bad = mutableListOf<String>()
        File("src/main/assets/emoji").listFiles()!!.filter { it.name != "minApi.txt" && it.name != "EMOTICONS.txt" }.forEach { f ->
            f.readLines().forEach { line ->
                line.splitOnWhitespace().forEach { e ->
                    for (before in listOf("a", "🙂", "a ", "ab🇺🇸")) {
                        val t = before + e
                        if (t.lastGraphemeLength != e.length) bad.add("${f.name} before='$before' len ${e.length} got ${t.lastGraphemeLength}: ${e.map { Integer.toHexString(it.code) }}")
                    }
                    val it = CompatBreakIterator.graphemeInstance
                    if (stepsToCharCount(e + "a", 1, it) != e.length) bad.add("${f.name} forward $e")
                }
            }
        }
        assertTrue(bad.isEmpty(), bad.size.toString() + " " + bad.take(12))
    }
}
