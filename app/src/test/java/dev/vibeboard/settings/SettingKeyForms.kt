// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import dev.vibeboard.collect.SettingsBlock
import helium314.keyboard.latin.settings.Settings
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.lang.reflect.Modifier
import kotlin.test.Test

/** How a preference is stored: [type] is bool, int, long, float, string, choice or none (the code names no default); [values] are the stored strings of a choice, sorted and joined by commas. */
data class SettingKeyForm(val type: String, val values: String = "")

/**
 * Every preference this build reads and the form it is stored in, as the settings export registry knows it (SettingsBlock.known() and SettingsBlock.CHOICES, which
 * SettingsBlockCoverageTest ties to the settings screens), plus every PREF_ key constant of Settings. SettingKeyStabilityTest compares it with the published list;
 * tools/published-setting-keys.sh writes it for a published release.
 */
object SettingKeyForms {
    fun typeOf(v: Any?): String = when (v) { null -> "none"; is Boolean -> "bool"; is Int -> "int"; is Long -> "long"; is Float, is Double -> "float"; is String -> "string"; else -> "other" }

    fun current(): Map<String, SettingKeyForm> {
        val out = sortedMapOf<String, SettingKeyForm>()
        for (f in Settings::class.java.fields)
            if (Modifier.isStatic(f.modifiers) && f.type == String::class.java && f.name.startsWith("PREF_")) (f.get(null) as? String)?.let { out[it] = SettingKeyForm("none") }
        for ((k, v) in SettingsBlock.known()) out[k] = SettingKeyForm(typeOf(v))
        for ((k, c) in SettingsBlock.CHOICES) out[k] = SettingKeyForm("choice", c.values.sorted().joinToString(","))
        return out
    }
}

/** Not a test of anything: with VB_KEYS_OUT set to a file name it writes [SettingKeyForms.current] there (key, type, values; tab separated). Copied into old checkouts by tools/published-setting-keys.sh. */
@RunWith(RobolectricTestRunner::class)
class SettingKeysDump {
    @Test fun dump() {
        val out = System.getenv("VB_KEYS_OUT") ?: return
        File(out).writeText(SettingKeyForms.current().entries.joinToString("") { "${it.key}\t${it.value.type}\t${it.value.values}\n" })
    }
}
