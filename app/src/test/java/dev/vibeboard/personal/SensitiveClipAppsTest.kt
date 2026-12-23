// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import dev.vibeboard.personal.SensitiveClipApps.Entry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** "Ignore the sensitive mark" and its list of apps whose mark is kept. */
class SensitiveClipAppsTest {
    @Test fun offByDefaultWithPasswordStoreListedAndChecked() {
        assertFalse(SensitiveClipApps.DEFAULT_IGNORE)
        val d = SensitiveClipApps.parse(null)
        assertEquals(SensitiveClipApps.PASSWORD_STORE, d.map { it.pkg })
        assertEquals(3, d.size, "Password Store under its three package names")
        assertTrue(d.all { it.checked }, "a password manager's sensitive mark counts unless the person unchecks it")
        assertEquals(d, SensitiveClipApps.parse(SensitiveClipApps.DEFAULT_APPS))
        assertEquals(SensitiveClipApps.PASSWORD_STORE.toSet(), SensitiveClipApps.keptMarks(SensitiveClipApps.DEFAULT_APPS))
        assertEquals(SensitiveClipApps.PASSWORD_STORE.toSet(), SensitiveClipApps.keptMarks(null))
    }

    @Test fun storedListRoundTripsAndSkipsWhatIsMalformed() {
        val l = listOf(Entry("org.mozilla.firefox", false), Entry("com.x8bit.bitwarden", true))
        assertEquals(l, SensitiveClipApps.parse(SensitiveClipApps.format(l)))
        assertEquals(listOf(Entry("a.b", true)), SensitiveClipApps.parse("a.b=1,a.b=0,bad pkg=1,c.d=2,=1,e.f"))
        assertEquals(emptyList(), SensitiveClipApps.parse(""))
        assertEquals(setOf("com.x8bit.bitwarden"), SensitiveClipApps.keptMarks(SensitiveClipApps.format(l)))
    }

    @Test fun theMarkIsIgnoredOnlyWithTheSwitchOnAndTheAppKnownAndNotChecked() {
        val kept = setOf("com.x8bit.bitwarden")
        assertEquals(true, SensitiveClipApps.effective(true, false, kept, "org.mozilla.firefox"), "switch off: as before")
        assertEquals(false, SensitiveClipApps.effective(true, true, kept, "org.mozilla.firefox"), "on: an app not checked")
        assertEquals(true, SensitiveClipApps.effective(true, true, kept, "com.x8bit.bitwarden"), "on: a checked app keeps its mark")
        assertEquals(true, SensitiveClipApps.effective(true, true, kept, null), "no app known: the mark stays")
        assertEquals(true, SensitiveClipApps.effective(true, true, kept, ""))
        assertEquals(false, SensitiveClipApps.effective(false, true, kept, "org.mozilla.firefox"), "a clip with no mark stays unmarked")
        assertNull(SensitiveClipApps.effective(null, true, kept, "org.mozilla.firefox"), "where Android cannot tell, nothing changes")
        // Password Store as listed by default (checked): its mark counts with the switch on, under each of its three package names, until its box is unchecked
        for (p in SensitiveClipApps.PASSWORD_STORE) assertEquals(true, SensitiveClipApps.effective(true, true, SensitiveClipApps.keptMarks(null), p), p)
        val unchecked = SensitiveClipApps.toggled(SensitiveClipApps.parse(null), "app.passwordstore.agrahn", false)
        assertEquals(false, SensitiveClipApps.effective(true, true, SensitiveClipApps.keptMarks(SensitiveClipApps.format(unchecked)), "app.passwordstore.agrahn"))
        assertEquals(true, SensitiveClipApps.effective(true, true, SensitiveClipApps.keptMarks(SensitiveClipApps.format(unchecked)), "dev.msfjarvis.aps"), "the other names keep their boxes")
    }

    @Test fun addToggleRemoveAndWhatIsShown() {
        var l = SensitiveClipApps.parse(null)
        l = SensitiveClipApps.added(l, "com.x8bit.bitwarden")
        assertEquals(Entry("com.x8bit.bitwarden", true), l.last(), "an added app starts checked")
        assertEquals(l, SensitiveClipApps.added(l, "com.x8bit.bitwarden"), "no second entry")
        assertEquals(l, SensitiveClipApps.added(l, "not a package"))
        l = SensitiveClipApps.toggled(l, "com.x8bit.bitwarden", false)
        assertFalse(l.last().checked)
        // shown: a Password Store name only when installed, whatever its box says; anything else always
        val installed = { p: String -> p == "app.passwordstore.pando85" }
        assertEquals(listOf("app.passwordstore.pando85", "com.x8bit.bitwarden"), SensitiveClipApps.shown(l, installed).map { it.pkg })
        l = SensitiveClipApps.toggled(l, "dev.msfjarvis.aps", false)
        assertEquals(listOf("app.passwordstore.pando85", "com.x8bit.bitwarden"), SensitiveClipApps.shown(l, installed).map { it.pkg }, "not installed: not shown, checked or not")
        assertEquals(listOf("app.passwordstore.agrahn", "app.passwordstore.pando85", "dev.msfjarvis.aps", "com.x8bit.bitwarden"), SensitiveClipApps.shown(l) { true }.map { it.pkg })
        l = SensitiveClipApps.removed(l, "com.x8bit.bitwarden")
        assertTrue(l.none { it.pkg == "com.x8bit.bitwarden" })
    }
}
