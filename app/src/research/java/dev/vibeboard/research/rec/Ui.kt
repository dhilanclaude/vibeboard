// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research.rec

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.vibeboard.research.ResearchHook
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Which recorded files the start screen lists: the newest [SHOWN] until the person asks for all of them (the list is newest first). */
object StartList {
    const val SHOWN = 3
    fun visible(all: List<Files.Entry>, expanded: Boolean): List<Files.Entry> = if (expanded || all.size <= SHOWN) all else all.take(SHOWN)
    /** the expander is there when there is more than the newest few */
    fun hasExpander(all: List<Files.Entry>): Boolean = all.size > SHOWN
}

/** the recorded-session option of the typing test screen (research build only) */
class ResearchUi(private val rec: ResearchRecorder, private val context: android.content.Context) : ResearchHook.Ui {
    private val chosenState = mutableStateOf(false)
    private val files = mutableStateOf<List<Files.Entry>>(emptyList())

    override val chosen: Boolean get() = chosenState.value
    override val turnedNote: String get() = "The phone was turned: the recording ended there, the test went on without it."

    @Composable override fun StartPanel() {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().selectable(selected = chosenState.value, onClick = { chosenState.value = !chosenState.value }, role = Role.Checkbox), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = chosenState.value, onCheckedChange = null)
                Text("Recorded session (research build)")
            }
            Text("Records everything of this session in a file on this phone: every touch, what the keyboard decided for each key and word, the suggestions, and every change of the text, " +
                "with exact times. The phrases are public test phrases. The file is kept apart from the normal data and leaves the phone only when you share or save it.", style = MaterialTheme.typography.bodySmall)
        }
    }

    @Composable override fun StartFiles() {
        val ctx = LocalContext.current
        var confirm by remember { mutableStateOf<String?>(null) }
        var expanded by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { files.value = withContext(Dispatchers.IO) { Files.list(ctx) } }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (files.value.isNotEmpty()) {
                Text("Recorded sessions", style = MaterialTheme.typography.titleSmall)
                // collapsed: the newest few; expanded: all of them in a list of bounded height that scrolls (the screen itself stays short)
                val shown = StartList.visible(files.value, expanded)
                val listMod = if (expanded) Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()) else Modifier
                Column(listMod, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (e in shown) {
                    Text("${e.name}  (${Files.sizeText(e.bytes)})", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { Files.shareIntent(ctx, e.name)?.let { ctx.startActivity(it) } }) { Text("Share") }
                        TextButton(onClick = { Toast.makeText(ctx, if (Files.saveToDownloads(ctx, e.name)) "Saved to Downloads" else "Saving needs Android 10 or later: use Share", Toast.LENGTH_LONG).show() }) { Text("Save to Downloads") }
                        TextButton(onClick = { confirm = e.name }) { Text("Delete") }
                    }
                }
                }
                if (StartList.hasExpander(files.value))
                    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Show fewer" else "Show all (${files.value.size})") }
            }
        }
        confirm?.let { name ->
            AlertDialog(onDismissRequest = { confirm = null }, text = { Text("Delete $name?") },
                confirmButton = { TextButton(onClick = { Files.delete(ctx, name); files.value = Files.list(ctx); confirm = null }) { Text("Delete") } },
                dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
        }
    }

    override fun begin(number: Int, phraseSet: Int): String? = try { Scope.marker(rec.arm(number, phraseSet)) } catch (_: Throwable) { null }

    override fun phraseStart(index: Int, phraseId: Int, target: String) = rec.phraseStart(index, phraseId, target)
    override fun textEvent(kind: Int, before: String, after: String, selStart: Int, selEnd: Int) = rec.textEvent(kind, before, after, selStart, selEnd)
    override fun phraseEnd(finalText: String, skipped: Boolean) = rec.phraseEnd(finalText, skipped)

    override fun end(): String? {
        val s = rec.disarm() ?: return null
        return try {
            val f = Files.save(context, s)
            files.value = Files.list(context)
            "Recorded session saved: ${f.name} (${Files.sizeText(f.length())}); ${s.touch.size} touch samples, ${s.keyDecisions.size} key decisions, ${s.wordDecisions.size} word decisions."
        } catch (_: Throwable) { "The recorded session could not be saved." }
    }
}
