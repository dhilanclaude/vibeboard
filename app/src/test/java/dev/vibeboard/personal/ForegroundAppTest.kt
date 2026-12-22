// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The app on screen when a clip is copied: the last one brought to the front, read only with "Usage access" granted. */
@RunWith(RobolectricTestRunner::class)
class ForegroundAppTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private fun access(mode: Int) = shadowOf(ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager)
        .setMode(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName, mode)

    private fun resumed(pkg: String, at: Long) = shadowOf(ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).addEvent(pkg, at, ForegroundApp.RESUMED)

    @Test fun theLastAppBroughtToTheFrontIsTheOne() {
        assertNull(ForegroundApp.latest(emptySequence()))
        assertEquals("b", ForegroundApp.latest(sequenceOf(1 to "a", 2 to "a", 1 to "b", 2 to "b", 23 to "c")), "a pause or a stop does not change it")
        assertEquals("a", ForegroundApp.latest(sequenceOf(1 to "a", 1 to null, 1 to "")))
    }

    @Test fun nothingIsReadWithoutUsageAccess() {
        val now = System.currentTimeMillis()
        resumed("app.passwordstore.agrahn", now - 2000)
        access(AppOpsManager.MODE_IGNORED)
        assertFalse(ForegroundApp.hasAccess(ctx))
        assertNull(ForegroundApp.at(ctx, now))
        access(AppOpsManager.MODE_ALLOWED)
        assertTrue(ForegroundApp.hasAccess(ctx))
        assertEquals("app.passwordstore.agrahn", ForegroundApp.at(ctx, now))
    }

    @Test fun theLatestInTheWindowWinsAndOneBeforeItIsNotFound() {
        access(AppOpsManager.MODE_ALLOWED)
        val now = System.currentTimeMillis()
        resumed("org.mozilla.firefox", now - ForegroundApp.WINDOW_MS - 60_000)
        assertNull(ForegroundApp.at(ctx, now), "brought to the front before the window: unknown")
        resumed("org.mozilla.firefox", now - 60_000)
        resumed("app.passwordstore.agrahn", now - 1000)
        assertEquals("app.passwordstore.agrahn", ForegroundApp.at(ctx, now))
    }

    @Test fun theGrantScreenIsTheSystemUsageAccessScreen() {
        val i = ForegroundApp.grantIntents(ctx)
        assertTrue(i.all { it.action == android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS })
        assertEquals("package:${ctx.packageName}", i.first().dataString)
    }
}
