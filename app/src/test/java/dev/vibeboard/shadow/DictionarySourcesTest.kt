// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.dictionary.DictionaryInfoUtils
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The decoder only READS the main dictionary file. The keyboard has that file memory-mapped, so writing to it (as
 * extracting it from the assets again does) makes the keyboard's own native reader crash with SIGBUS.
 */
@RunWith(RobolectricTestRunner::class)
class DictionarySourcesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun dir(locale: Locale) = File(DictionaryInfoUtils.getCacheDirectoryForLocale(locale, context)!!)

    @Test fun nothingExtractedMeansNoFileAndNothingWritten() {
        val locale = Locale.forLanguageTag("en-US")
        val d = dir(locale)
        d.listFiles()?.forEach { it.delete() }
        assertNull(DictionarySources.mainDictFile(context, locale))
        assertTrue(d.listFiles().orEmpty().isEmpty(), "the lookup must not create or extract a dictionary file")
    }

    @Test fun extractedFileIsReturnedUntouched() {
        val locale = Locale.forLanguageTag("en-US")
        val d = dir(locale)
        d.listFiles()?.forEach { it.delete() }
        val f = File(d, "main.dict").apply { writeBytes(byteArrayOf(1, 2, 3, 4, 5)) }
        f.setLastModified(1_000_000L)
        val got = DictionarySources.mainDictFile(context, locale)
        assertEquals(f, got)
        assertEquals(5L, f.length(), "the file must not be rewritten")
        assertEquals(1_000_000L, f.lastModified(), "the file must not be rewritten")
    }

    @Test fun userDictionaryOfTheMainTypeWins() {
        val locale = Locale.forLanguageTag("en-US")
        val d = dir(locale)
        d.listFiles()?.forEach { it.delete() }
        File(d, "main.dict").writeBytes(byteArrayOf(1))
        val user = File(d, "main_" + DictionaryInfoUtils.USER_DICTIONARY_SUFFIX).apply { writeBytes(byteArrayOf(2)) }
        File(d, "emoji_x.dict").writeBytes(byteArrayOf(3))
        assertEquals(user, DictionarySources.mainDictFile(context, locale))
    }
}
