// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

import androidx.core.content.edit
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowProximityInfo
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * With no long-press menu edits, the popup keys of every bundled English layout are exactly what HeliBoard made before the menus became editable. The golden file
 * (src/test/golden/popup-defaults-en.txt) was made from the code before the feature (origin/main at 0.3.2-rc2): one line per key, with its popup entries, hint and
 * flags, for every layout, the unshifted and the shifted keyboard, and the unshifted one again with the number row on. Run with VB_WRITE_GOLDEN=path to write it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodManager2::class, ShadowProximityInfo::class])
class PopupDefaultsTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    init { ShadowLog.setupLogging(); ShadowLog.stream = System.out }

    private fun all(): List<String> {
        val out = ArrayList<String>()
        for (numberRow in listOf(false, true)) {
            latinIME.prefs().edit { putBoolean(Settings.PREF_SHOW_NUMBER_ROW, numberRow) }
            helium314.keyboard.keyboard.KeyboardLayoutSet.onKeyboardThemeChanged()
            val elements = if (numberRow) listOf(KeyboardElement.ALPHABET) else listOf(KeyboardElement.ALPHABET, KeyboardElement.ALPHABET_MANUAL_SHIFTED)
            for (layout in PopupTestKit.ENGLISH_LAYOUTS) for (e in elements)
                out.addAll(PopupTestKit.dump(PopupTestKit.build(latinIME, layout, e), layout, e, if (numberRow) "numrow" else "default"))
        }
        return out
    }

    @Test fun withNoEditsThePopupKeysOfEveryEnglishLayoutAreUnchanged() {
        val now = all()
        val write = System.getenv("VB_WRITE_GOLDEN")
        if (!write.isNullOrEmpty()) { File(write).apply { parentFile?.mkdirs() }.writeText(now.joinToString("\n") + "\n"); return }
        val golden = File("src/test/golden/popup-defaults-en.txt").readLines().filter { it.isNotEmpty() }
        assertTrue(golden.size > 1000, "golden file looks empty: ${golden.size} lines")
        assertEquals(golden.size, now.size, "number of keys")
        for ((i, g) in golden.withIndex()) assertEquals(g, now[i], "line $i")
    }
}
