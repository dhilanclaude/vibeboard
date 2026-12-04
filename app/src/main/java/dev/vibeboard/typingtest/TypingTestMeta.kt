// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

import android.content.Context
import dev.vibeboard.collect.CollectCodec
import dev.vibeboard.collect.IsoWeek
import dev.vibeboard.collect.SettingsBlock
import dev.vibeboard.collect.VbCollect
import helium314.keyboard.latin.utils.prefs
import java.io.StringReader
import java.util.TimeZone

/**
 * The numbers that say under which configuration a session ran, so that sessions on different settings can be compared: the build, the key-target mode, the
 * scorecard arm (the switches in force, [dev.vibeboard.collect.Arm]), whether a language model is installed, and a fingerprint of the Vibeboard settings that
 * differ from their defaults. The fingerprint is a 32-bit hash (a number): equal fingerprints, equal settings; it cannot be turned back into settings, and the
 * export's `settings` block says what they were at the time of the export.
 */
object TypingTestMeta {
    /** the fingerprint and the number of changed settings from a settings block ([SettingsBlock.render]): only `vb_` entries that differ from their default, switches, numbers and choices */
    fun fingerprint(settingsJson: String): Pair<Int, Int> {
        val root = try { CollectCodec.Pull(StringReader(settingsJson)).any() as? Map<*, *> } catch (_: Throwable) { null } ?: return 0 to 0
        val parts = ArrayList<String>()
        for (e in (root["entries"] as? List<*>) ?: emptyList<Any?>()) {
            val m = e as? Map<*, *> ?: continue
            val k = m["key"] as? String ?: continue
            if (!k.startsWith("vb_") || (m["changed"] as? Number)?.toInt() != 1) continue
            parts.add("$k=${m["value"]}")
        }
        parts.sort()
        var h = -0x7ee3623b // FNV-1a, 32 bit
        for (ch in parts.joinToString(";")) { h = h xor ch.code; h *= 0x01000193 }
        return (if (parts.isEmpty()) 0 else h) to parts.size
    }

    fun of(ctx: Context): TypingTestRun.Meta {
        val app = ctx.applicationContext
        val fp = try { fingerprint(SettingsBlock.renderFor(app.prefs())) } catch (_: Throwable) { 0 to 0 }
        val now = System.currentTimeMillis() + TimeZone.getDefault().getOffset(System.currentTimeMillis())
        val mode = try { dev.vibeboard.engine.KeyPriors.modeFrom(app.prefs()).ordinal } catch (_: Throwable) { -1 }
        val model = try { if (dev.vibeboard.llm.LlmRuntime.modelInstalled(app)) 1 else 0 } catch (_: Throwable) { 0 }
        return TypingTestRun.Meta(IsoWeek.of(now / 86_400_000L), dev.vibeboard.collect.BuildMark.versionCode, model, mode, VbCollect.armNow(app), fp.first, fp.second)
    }
}
