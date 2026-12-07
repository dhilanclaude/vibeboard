// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import dev.vibeboard.personal.InheritedData
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * the share export is written to cache/share for the share sheet and stays there ([ShareFiles.clean] has no caller). "Erase collected data" and a new identifier
 * both leave the file (statistics with the old identifier) on the phone, readable through the file provider's grant until the next share.
 */
@RunWith(RobolectricTestRunner::class)
class ShareFileErasedTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun left(): List<String> = File(ctx.cacheDir, ShareFiles.DIR).listFiles()?.map { it.name }.orEmpty()

    @Test fun eraseCollectedDataRemovesTheShareFileLeftInTheCache() {
        ShareFiles.write(ctx, "{\"id\":\"0123456789abcdef\"}", 49)
        assertEquals(1, left().size, "the share file is there")
        InheritedData.eraseAll(ctx)
        assertEquals(emptyList(), left(), "Erase collected data leaves no share file in the cache")
    }
}
