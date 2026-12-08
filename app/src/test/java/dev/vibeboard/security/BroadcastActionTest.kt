// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.security

import helium314.keyboard.latin.SystemBroadcastReceiver
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The exported receiver acts only on the actions the manifest declares; anything else (no action, another app's action) is ignored. */
@RunWith(RobolectricTestRunner::class)
class BroadcastActionTest {
    @Test fun declaredActionsAreAccepted() {
        for (a in listOf("android.intent.action.MY_PACKAGE_REPLACED", "android.intent.action.BOOT_COMPLETED", "android.intent.action.LOCKED_BOOT_COMPLETED",
            "android.intent.action.USER_INITIALIZE", "android.intent.action.LOCALE_CHANGED")) assertTrue(SystemBroadcastReceiver.isDeclaredAction(a), a)
    }

    @Test fun otherActionsAreIgnored() {
        for (a in listOf(null, "", "com.other.app.PING", "android.intent.action.VIEW", "android.intent.action.boot_completed"))
            assertFalse(SystemBroadcastReceiver.isDeclaredAction(a), a.toString())
    }
}
