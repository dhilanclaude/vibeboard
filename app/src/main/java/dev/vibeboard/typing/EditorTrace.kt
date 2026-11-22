// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.util.function.IntSupplier

/**
 * Editor trace (setting vb_debug_editor_trace, off by default): every call the keyboard makes on the editor's InputConnection and every
 * callback it gets, as numbers (lengths, positions, flags, key codes of key events and 16-bit fingerprints of texts, no text as such, though a key code can be a letter)
 * plus the package name of the app of each text field, in a RAM
 * ring of the last [CAPACITY] entries. Written out only by an explicit export; cleared when the setting is off. Never active in
 * password, incognito and no-learning fields. Disabled it costs one boolean read per connection lookup.
 */
object EditorTrace {
    const val CAPACITY = 600

    /** what the keyboard itself believes, read for every entry */
    interface Belief {
        fun cursor(): Int
        fun cacheLength(): Int
        fun cacheFingerprint(): Int
    }

    @Volatile @JvmField var active = false
    @JvmField var belief: Belief? = null
    @JvmField var composerLength: IntSupplier? = null
    @Volatile private var tag = ""

    private val ring = arrayOfNulls<String>(CAPACITY)
    private var next = 0
    private var count = 0
    private var t0 = -1L
    private var lastTarget: InputConnection? = null
    private var lastProxy: InputConnection? = null

    /** 16-bit fingerprint of a text; 0 for no text. Short texts could be guessed by trying candidates, so it is not a way to hide a text. */
    @JvmStatic fun fingerprint(text: CharSequence?): Int {
        if (text == null || text.isEmpty()) return 0
        var h = 0x811C9DC5.toInt()
        for (i in text.indices) { h = (h xor text[i].code) * 16777619 }
        return (h xor (h ushr 16)) and 0xFFFF
    }

    /** which of our features issues the next calls ("key", "repeat", "held-release", "resume", "mem-resume", "update", ...) */
    @JvmStatic fun tag(name: String) { if (active) tag = name }

    /** called at every onStartInput: switches the trace on or off for this field */
    @JvmStatic fun start(setting: Boolean, password: Boolean, packageName: String?, inputType: Int, imeOptions: Int, restarting: Boolean) {
        if (!setting) { if (active || count > 0) clear(); active = false; return }
        active = !password
        if (!active) return
        callback("onStartInput", "restarting=$restarting pkg=${packageName ?: "?"} inputType=0x${Integer.toHexString(inputType)} imeOptions=0x${Integer.toHexString(imeOptions)}")
    }

    @Synchronized @JvmStatic fun clear() { ring.fill(null); next = 0; count = 0; t0 = -1L; tag = "" }

    @JvmStatic fun callback(name: String, numbers: String) { if (active) add("cb", name, numbers, "") }

    @JvmStatic fun wrap(ic: InputConnection?): InputConnection? {
        if (!active || ic == null) return ic
        if (ic === lastTarget) return lastProxy
        val proxy = Proxy.newProxyInstance(InputConnection::class.java.classLoader, arrayOf(InputConnection::class.java)) { _, method, args ->
            val result = try {
                method.invoke(ic, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                if (active) add("call", method.name, describeArgs(args), "threw")
                throw e.cause ?: e
            }
            if (active) add("call", method.name, describeArgs(args), describeResult(result))
            result
        } as InputConnection
        lastTarget = ic; lastProxy = proxy
        return proxy
    }

    private fun describeArgs(args: Array<Any?>?): String = args?.joinToString(",") {
        when (it) {
            null -> "null"
            is CharSequence -> "len=${it.length}"
            is Int, is Long, is Boolean -> it.toString()
            is KeyEvent -> "act=${it.action},key=${it.keyCode}"
            is ExtractedText -> "x"
            else -> it.javaClass.simpleName
        }
    } ?: ""

    private fun describeResult(r: Any?): String = when (r) {
        null -> "null"
        is Boolean -> r.toString()
        is CharSequence -> "len=${r.length} fp=${Integer.toHexString(fingerprint(r))}"
        is ExtractedText -> "sel=${r.selectionStart},${r.selectionEnd} off=${r.startOffset} len=${r.text?.length ?: -1} fp=${Integer.toHexString(fingerprint(r.text))}"
        else -> r.javaClass.simpleName
    }

    @Synchronized private fun add(kind: String, name: String, args: String, result: String) {
        val now = SystemClock.uptimeMillis()
        if (t0 < 0) t0 = now
        val b = belief
        val line = "t=${now - t0} $kind=$name args=[$args] res=[$result] | cursor=${b?.cursor() ?: -1} composing=${composerLength?.asInt ?: -1} " +
            "cache=${b?.cacheLength() ?: -1}/${Integer.toHexString(b?.cacheFingerprint() ?: 0)} tag=$tag"
        ring[next] = line
        next = (next + 1) % CAPACITY
        if (count < CAPACITY) count++
    }

    /** the entries, oldest first, one per line */
    @Synchronized @JvmStatic fun export(): String {
        val sb = StringBuilder()
        val first = if (count < CAPACITY) 0 else next
        for (i in 0 until count) sb.append(ring[(first + i) % CAPACITY]).append('\n')
        return sb.toString()
    }

    @Synchronized @JvmStatic fun size() = count
}
