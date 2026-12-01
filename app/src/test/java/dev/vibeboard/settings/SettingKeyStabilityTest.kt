// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Setting keys are never renamed or removed, and what a key stores does not change under the people who have it stored: friends update over older builds and branches
 * read each other's preferences. setting_keys_published.tsv lists every key that a published build (v0.3.0-rc2, v0.3.1-rc7, v0.3.2-rc2, ...) reads, with its type and, for a
 * choice, its stored strings. This test fails when such a key is no longer read, when its type changes, or when a choice loses a stored value, unless
 * setting_key_migrations.tsv has a row for it (the old stored value must still be read: say by what). A slider that replaces a choice but keeps writing the same
 * strings (the swipe start allowance) is a "form" row. After a release, `tools/published-setting-keys.sh add LABEL REF` adds its keys to the list.
 */
@RunWith(RobolectricTestRunner::class)
class SettingKeyStabilityTest {
    private class Published(val key: String, val form: SettingKeyForm, val seen: String)
    private class Migration(val key: String, val kind: String, val from: String, val to: String, val note: String)

    private fun rows(name: String): List<List<String>> {
        val text = SettingKeyStabilityTest::class.java.getResourceAsStream("/$name")?.bufferedReader()?.readText() ?: error("resource $name is missing")
        return text.lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
    }
    private val published = rows("setting_keys_published.tsv").map { Published(it[0], SettingKeyForm(it[1], it.getOrElse(2) { "" }), it.getOrElse(3) { "" }) }
    private val migrations = rows("setting_key_migrations.tsv").map { Migration(it[0], it[1], it.getOrElse(2) { "" }, it.getOrElse(3) { "" }, it.getOrElse(4) { "" }) }
    private val current = SettingKeyForms.current()

    private fun form(f: SettingKeyForm) = if (f.type == "choice") "choice{${f.values}}" else f.type
    private val MIGRATIONS_FILE = "app/src/test/resources/setting_key_migrations.tsv"

    @Test fun theListWasRead() {
        assertTrue(published.size >= 200, "setting_keys_published.tsv has only ${published.size} rows: was the resource moved or emptied?")
        assertTrue(published.any { it.key.startsWith("vb_") } && published.any { !it.key.startsWith("vb_") }, "the list must have Vibeboard's and the inherited keys")
        val kinds = setOf("form", "renamed", "retired")
        migrations.forEach { m ->
            assertTrue(m.kind in kinds, "migration row for ${m.key}: kind must be one of $kinds, not '${m.kind}'")
            assertTrue(m.note.isNotBlank(), "migration row for ${m.key}: the last column must say what still reads the old stored value")
            assertTrue(published.any { it.key == m.key }, "migration row for ${m.key}: that key is not in setting_keys_published.tsv (a typo?)")
        }
    }

    @Test fun everyPublishedKeyIsStillReadInItsPublishedForm() {
        val problems = ArrayList<String>()
        for (p in published) {
            val cur = current[p.key]
            val rows = migrations.filter { it.key == p.key }
            if (cur == null) {
                val m = rows.firstOrNull { it.kind == "retired" || it.kind == "renamed" }
                when {
                    m == null -> problems += "KEY NOT READ: ${p.key} (stored by ${p.seen}) is no longer read. Setting keys are never renamed or removed: other people's installs keep its stored value. " +
                        "Put the key back (keep reading it, as the fallback of a new key if the setting moved). If it truly has to go, add a row to $MIGRATIONS_FILE: " +
                        "${p.key}<TAB>retired<TAB><TAB><TAB>why an old stored value is harmless, or ${p.key}<TAB>renamed<TAB><TAB>NEW_KEY<TAB>where the old value is carried over."
                    m.kind == "renamed" && m.to !in current -> problems += "KEY RENAMED TO NOTHING: ${p.key} is listed as renamed to '${m.to}' in $MIGRATIONS_FILE, but no key '${m.to}' is read."
                }
                continue
            }
            if (p.form.type == "none" || cur.type == "none") continue // one side names no default: the type is not recorded
            val widened = p.form.type == "choice" && cur.type == "choice" && cur.values.split(",").containsAll(p.form.values.split(","))
            if (p.form == cur || widened) continue
            val lost = if (p.form.type == "choice" && cur.type == "choice") " (lost stored values: ${p.form.values.split(",").filter { it !in cur.values.split(",") }})" else ""
            val ok = rows.any { it.kind == "form" && (it.from.isEmpty() || it.from == p.form.type) && it.to == cur.type }
            if (!ok) problems += "STORED FORM CHANGED: ${p.key} was ${form(p.form)} in ${p.seen} and is now ${form(cur)}$lost. Installs have the old form stored, and an older or newer build must still read it. " +
                "Keep the stored form (a slider or a different row may write the same strings or numbers), or read the old form and add a row to $MIGRATIONS_FILE: " +
                "${p.key}<TAB>form<TAB>${p.form.type}<TAB>${cur.type}<TAB>what reads the old stored value, and the test that proves it."
        }
        assertTrue(problems.isEmpty(), "\n" + problems.joinToString("\n"))
    }

    @Test fun theSwipeStartAllowanceKeepsItsStoredStrings() {
        // the slider writes "off" or the number as text, as the choice did: a migration row alone would not prove the old strings still read
        for (s in listOf("off", "150", "200", "300")) assertTrue(dev.vibeboard.typing.VbTypingSettings.swipeStartFromStored(s) >= 0, "the old stored value '$s' of vb_swipe_start_ms is no longer read")
        assertEquals(0, dev.vibeboard.typing.VbTypingSettings.swipeStartFromStored("off"))
        assertEquals(150, dev.vibeboard.typing.VbTypingSettings.swipeStartFromStored("150"))
    }
}
