// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import android.content.Context
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/** [ShadowQueuedWorkInline] is in force for every Robolectric test (robolectric.properties): a preference write is on disk when apply() or commit() returns, and no looper thread does it. */
@RunWith(RobolectricTestRunner::class)
class QueuedWorkInlineTest {
    @Test fun aPreferenceWriteIsOnDiskWhenApplyReturnsAndNoLooperThreadWritesIt() {
        val ctx = RuntimeEnvironment.getApplication()
        val p = ctx.getSharedPreferences("queued_work_inline", Context.MODE_PRIVATE)
        val f = File(ctx.dataDir, "shared_prefs/queued_work_inline.xml")
        p.edit().putString("k", "first").apply()
        assertTrue(f.isFile && f.readText().contains(">first<"), "apply(): the file has the value at once")
        p.edit().putString("k", "second").apply()
        p.edit().putString("k", "third").commit()
        assertTrue(f.readText().contains(">third<"), "commit() after apply()s")
        assertTrue(Thread.getAllStackTraces().keys.none { it.name == "queued-work-looper" }, "no looper thread for the disk writes")
    }
}
