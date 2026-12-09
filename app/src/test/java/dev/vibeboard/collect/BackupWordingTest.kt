// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import helium314.keyboard.latin.R
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The setup and data texts about what is stored and backed up are true: written from [BackupPolicy], and the clipboard history is never named as backed up. */
@RunWith(RobolectricTestRunner::class)
class BackupWordingTest {
    private val ctx get() = RuntimeEnvironment.getApplication()

    @Test fun theFactsAreWhatTheBackupAgentCarries() {
        assertEquals(BackupWording.Facts(settings = true, learned = true, clipboard = false, modelCloud = false, modelTransfer = true), BackupWording.facts(true))
        assertEquals(BackupWording.Facts(settings = true, learned = false, clipboard = false, modelCloud = false, modelTransfer = true), BackupWording.facts(false))
    }

    @Test fun theClipboardHistoryIsOnlyEverNamedAsNotCarried() {
        for (on in listOf(true, false)) {
            val t = BackupWording.text(ctx, on, true)
            val (carries, rest) = t.split("It does not carry").let { it[0] to it.getOrElse(1) { "" } }
            assertFalse(carries.contains("clipboard"), "switch $on: the carried part names the clipboard: $t")
            assertTrue(rest.contains("your clipboard history"), "switch $on: the clipboard history is named as not carried: $t")
        }
    }

    @Test fun theLearnedDataIsNamedAsCarriedOnlyWhileTheSwitchIsOn() {
        val on = BackupWording.text(ctx, true, false); val off = BackupWording.text(ctx, false, false)
        assertTrue(on.substringBefore("It does not carry").contains("what the keyboard learned"))
        assertTrue(off.substringBefore("It does not carry").let { it.contains("your settings") && !it.contains("learned") }, off)
        assertTrue(off.substringAfter("It does not carry").contains("what the keyboard learned"), off)
    }

    @Test fun theSentenceFollowsTheFlagsNotACopiedClaim() {
        // were the clipboard ever carried, the generated text would say so in the carried part: it is built from the flags
        val t = BackupWording.text(ctx, BackupWording.Facts(settings = true, learned = true, clipboard = true, modelCloud = true, modelTransfer = true), true)
        assertTrue(t.substringBefore("The language model").contains("and your clipboard history"), t)
        assertFalse(t.contains("does not carry"), t)
    }

    @Test fun theModelSentenceIsTheTransferRule() {
        assertTrue(BackupWording.text(ctx, true, true).contains("not in Google's backup; a phone-to-phone transfer on Android 12 and up carries it"))
        assertFalse(BackupWording.text(ctx, true, false).contains("language model"), "the first step does not mention it")
    }

    private val describing = listOf(
        R.string.vb_backup_summary, R.string.vb_backup_setup_file, R.string.vb_backup_one_summary, R.string.vb_backup_restore_message,
        R.string.vb_data_intro, R.string.vb_setup_learning_line, R.string.vb_data_export_summary, R.string.vb_share_summary, R.string.vb_share_intro,
        R.string.vb_share_never, R.string.vb_wording_carries, R.string.vb_wording_does_not_carry, R.string.vb_model_restore_text,
    )

    @Test fun noDescribingTextSaysTheClipboardHistoryIsBackedUpOrSent() {
        for (id in describing) {
            val text = ctx.getString(id, "X")
            for (sentence in text.split(". ")) {
                if (!sentence.contains("clipboard", ignoreCase = true)) continue
                if (!Regex("backup|back up|backed up|carries|sent|leave", RegexOption.IGNORE_CASE).containsMatchIn(sentence)) continue
                assertTrue(Regex("\\bnot\\b|\\bnever\\b|\\bno\\b|\\bnothing\\b", RegexOption.IGNORE_CASE).containsMatchIn(sentence), "names the clipboard history near a backup without a negation: $sentence")
            }
        }
    }

    @Test fun theTextsDoNotSayTheKeyboardCollectsTypedWords() {
        for (id in describing) assertFalse(ctx.getString(id, "X").contains("words you use"), "old wording is back")
        assertFalse(ctx.getString(R.string.vb_setup_learning_line, "X").contains("records how you type"))
    }
}
