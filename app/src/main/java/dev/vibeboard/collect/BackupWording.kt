// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.Context
import helium314.keyboard.latin.R

/**
 * The sentences of the setup wizard (and of the learned-data switch's own paragraph) about what Android's backup carries. They are written from the same
 * rules the backup agent applies, [BackupPolicy.included], for the position of the switch "Include learned data in Android backup": a thing the policy
 * does not carry can only be named as not carried, so the wizard cannot say that the clipboard history (or the learned data with the switch off) is backed up.
 */
object BackupWording {
    /** what [BackupPolicy] carries in one position of the switch; the sample paths are one of each kind of file the policy tells apart */
    data class Facts(val settings: Boolean, val learned: Boolean, val clipboard: Boolean, val modelCloud: Boolean, val modelTransfer: Boolean)

    fun facts(includeLearned: Boolean): Facts = Facts(
        settings = BackupPolicy.included("shared_prefs/dev.vibeboard.keyboard_preferences.xml", includeLearned),
        learned = listOf("vb_backup/personal.vbt", "UserHistoryDictionary.en_US.dict/UserHistoryDictionary.en_US.body").all { BackupPolicy.included(it, includeLearned) },
        clipboard = listOf("clipboard/1.txt", "heliboard.db").any { BackupPolicy.included(it, includeLearned) },
        modelCloud = BackupPolicy.included("llm/model.gguf", includeLearned),
        modelTransfer = BackupPolicy.included("llm/model.gguf", includeLearned, deviceTransfer = true),
    )

    /** "Android's backup carries X. It does not carry Y." (and, with [withModel], one sentence about the language model) for the given facts */
    fun text(ctx: Context, f: Facts, withModel: Boolean): String {
        val carried = ArrayList<String>(); val notCarried = ArrayList<String>()
        (if (f.settings) carried else notCarried).add(ctx.getString(R.string.vb_wording_item_settings))
        (if (f.learned) carried else notCarried).add(ctx.getString(if (f.learned) R.string.vb_wording_item_learned else R.string.vb_wording_item_not_learned))
        (if (f.clipboard) carried else notCarried).add(ctx.getString(R.string.vb_wording_item_clipboard))
        val out = ArrayList<String>()
        if (carried.isNotEmpty()) out.add(ctx.getString(R.string.vb_wording_carries, carried.joinToString(" and ")))
        if (notCarried.isNotEmpty()) out.add(ctx.getString(R.string.vb_wording_does_not_carry, notCarried.joinToString(" or ")))
        if (withModel) out.add(ctx.getString(when {
            f.modelCloud -> R.string.vb_wording_model_all
            f.modelTransfer -> R.string.vb_wording_model_transfer
            else -> R.string.vb_wording_model_none
        }))
        return out.joinToString(" ")
    }

    fun text(ctx: Context, includeLearned: Boolean, withModel: Boolean): String = text(ctx, facts(includeLearned), withModel)

    /** the paragraph of the first wizard step */
    fun learningLine(ctx: Context, includeLearned: Boolean): String = ctx.getString(R.string.vb_setup_learning_line, text(ctx, includeLearned, false))
}
