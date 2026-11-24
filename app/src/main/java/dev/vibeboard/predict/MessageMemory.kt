// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

/**
 * The last message(s) sent from one text field, kept IN MEMORY ONLY as context for the model's next-word predictions at the start of the next message
 * (chat apps empty their field at every send, so the model would start every message with nothing). Never written anywhere, never logged.
 *
 * Lifecycle (all calls on the main thread; [nowMs] is the uptime clock):
 *  - [startField]: a field starts. Another field (another app, another field id or input type), or a private field (key null), drops everything.
 *  - [sent]: the app emptied the field after text was in it (a send). The text is kept (the last [keep], each at most [maxChars] characters).
 *  - [prefix]: the model's context for the new message: the kept messages, oldest first, each followed by a line break (never joined into one sentence),
 *    or "" when there are none. Each use renews the time limit; nothing is used [maxAgeMs] after the last send or use.
 *  - [clear]: the screen turned off or locked, the switch was turned off, the keyboard's process state was reset.
 */
class MessageMemory(private val maxAgeMs: Long = MAX_AGE_MS, private val keep: Int = 2, private val maxChars: Int = 400) {
    private var fieldKey: String? = null
    private val messages = ArrayDeque<String>()
    private var lastMs = 0L

    /** the field whose messages are kept (null: none) */
    @get:Synchronized val currentField: String? get() = fieldKey
    @get:Synchronized val size: Int get() = messages.size

    /** counts the messages: it changes when a send was seen, another field started or the memory was cleared (a message of the field starts) */
    @Volatile var epoch = 1L
        private set

    @Synchronized fun startField(key: String?) {
        if (key == null || key != fieldKey) { messages.clear(); epoch++ }
        fieldKey = key
    }

    /** The field [key] was emptied by the app; [text] is what it held (the text before the cursor as the keyboard knew it). */
    @Synchronized fun sent(key: String?, text: CharSequence?, nowMs: Long) {
        if (key == null || key != fieldKey) { messages.clear(); fieldKey = key; epoch++; return }
        expire(nowMs)
        val t = text?.toString()?.trim()?.let { if (it.length > maxChars) it.substring(it.length - maxChars) else it } ?: return
        if (t.none { it.isLetterOrDigit() }) return
        messages.addLast(t)
        epoch++
        while (messages.size > keep) messages.removeFirst()
        lastMs = nowMs
    }

    /** The context the model reads before the text of the field [key]: the kept messages (each through [form]) each followed by a line break; "" when none. */
    @Synchronized fun prefix(key: String?, nowMs: Long, form: (String) -> String = { it }): String {
        if (key == null || key != fieldKey) { messages.clear(); fieldKey = key; return "" }
        expire(nowMs)
        if (messages.isEmpty()) return ""
        lastMs = nowMs
        val sb = StringBuilder()
        for (m in messages) sb.append(form(m)).append('\n')
        return sb.toString()
    }

    /** the last kept message of field [key], if it is still in time (no renewal) */
    @Synchronized fun last(key: String?, nowMs: Long): String? {
        if (key == null || key != fieldKey) return null
        expire(nowMs)
        return messages.lastOrNull()
    }

    @Synchronized fun clear() { messages.clear(); epoch++ }

    private fun expire(nowMs: Long) { if (messages.isNotEmpty() && nowMs - lastMs > maxAgeMs) messages.clear() }

    companion object {
        const val MAX_AGE_MS = 5 * 60_000L
    }
}
