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

    // ---- the decoder's private copy of the bundled dictionary (used only when the keyboard's file is missing)

    private val vbDir get() = File(context.filesDir, "vibeboard")
    private fun privateFiles() = vbDir.listFiles().orEmpty().filter { it.name.startsWith("decoder-main-") }
    private fun listing(d: File) = d.listFiles().orEmpty().map { it.name + ":" + it.length() + ":" + it.lastModified() }.sorted()
    private fun clean(locale: Locale): File { val d = dir(locale); d.listFiles()?.forEach { it.delete() }; vbDir.listFiles()?.forEach { it.delete() }; return d }

    /** a fake asset folder, so these tests do not depend on the dictionaries bundled in the APK */
    private class FakeAssets(val files: Map<String, ByteArray>) : DictionarySources.AssetSource {
        var opened = 0
        override fun list() = files.keys.toList()
        override fun open(name: String): java.io.InputStream { opened++; return java.io.ByteArrayInputStream(files.getValue(name)) }
        override fun size(name: String) = files.getValue(name).size.toLong()
    }

    @Test fun keyboardFileWinsAndNoPrivateCopyIsMade() {
        val locale = Locale.forLanguageTag("en-US")
        val d = clean(locale)
        val f = File(d, "main.dict").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val assets = FakeAssets(mapOf("main_en-US.dict" to ByteArray(100) { 7 }))
        val src = DictionarySources.mainSource(context, locale, assets)!!
        assertEquals(f, src.file); assertEquals(false, src.isPrivate)
        assertEquals(0, assets.opened); assertTrue(privateFiles().isEmpty())
    }

    @Test fun missingKeyboardFileGivesAPrivateCopyAndNothingUnderTheKeyboardsCache() {
        val locale = Locale.forLanguageTag("en-US")
        val d = clean(locale)
        val wordListDir = File(DictionaryInfoUtils.getWordListCacheDirectory(context))
        val before = wordListDir.walkTopDown().map { it.relativeTo(wordListDir).path + ":" + it.length() }.sorted().toList()
        val bytes = ByteArray(1000) { (it % 251).toByte() }
        val assets = FakeAssets(mapOf("main_de.dict" to ByteArray(10), "main_en-US.dict" to bytes, "emoji_en.dict" to ByteArray(5)))
        val src = DictionarySources.mainSource(context, locale, assets)!!
        assertTrue(src.isPrivate)
        assertEquals(File(vbDir, "decoder-main-en-US.dict"), src.file)
        assertTrue(src.file.length() > 0); assertTrue(bytes.contentEquals(src.file.readBytes()))
        assertEquals(listOf("decoder-main-en-US.dict"), vbDir.listFiles().orEmpty().map { it.name }, "no temporary file is left")
        val after = wordListDir.walkTopDown().map { it.relativeTo(wordListDir).path + ":" + it.length() }.sorted().toList()
        assertEquals(before, after, "nothing is created, written or deleted under the keyboard's dictionary directory")
        assertTrue(d.listFiles().orEmpty().isEmpty())
    }

    @Test fun secondCallReusesTheCopyAndAChangedAssetReplacesIt() {
        val locale = Locale.forLanguageTag("en-US")
        clean(locale)
        val assets = FakeAssets(mapOf("main_en-US.dict" to ByteArray(500) { 1 }))
        val first = DictionarySources.mainSource(context, locale, assets)!!.file
        first.setLastModified(2_000_000L)
        assertEquals(1, assets.opened)
        val again = DictionarySources.mainSource(context, locale, assets)!!.file
        assertEquals(first, again); assertEquals(2_000_000L, again.lastModified(), "reused, not rewritten"); assertEquals(1, assets.opened)
        val bigger = FakeAssets(mapOf("main_en-US.dict" to ByteArray(600) { 2 }))
        val replaced = DictionarySources.mainSource(context, locale, bigger)!!.file
        assertEquals(600L, replaced.length()); assertEquals(1, bigger.opened)
    }

    @Test fun noMatchingAssetMeansNull() {
        val locale = Locale.forLanguageTag("en-US")
        clean(locale)
        assertNull(DictionarySources.mainSource(context, locale, FakeAssets(emptyMap())))
        assertNull(DictionarySources.mainSource(context, locale, FakeAssets(mapOf("main_de.dict" to ByteArray(9), "emoji_en.dict" to ByteArray(9)))))
        assertTrue(privateFiles().isEmpty())
    }

    @Test fun theBundledAssetsAreFoundAndCopied() {
        val locale = Locale.forLanguageTag("en-US")
        val d = clean(locale)
        val src = DictionarySources.mainSource(context, locale)
        if (src == null) return // no dictionary assets in this test environment: the fake-asset tests above cover the logic
        assertTrue(src.isPrivate); assertTrue(src.file.length() > 1000); assertTrue(d.listFiles().orEmpty().isEmpty())
    }
}
