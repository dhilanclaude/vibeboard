// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.security.SecureRandom
import java.util.function.IntSupplier
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Editor trace (setting vb_debug_editor_trace, off by default): every call the keyboard makes on the editor's InputConnection (with
 * how long it took) and every callback it gets, as numbers (lengths, positions, flags, key codes of key events and 16-bit keyed
 * fingerprints of texts, no text as such, though a key code can be a letter) plus the package name of the app of each text field and
 * the keyboard's own state at each entry (expected selection, batch nesting depth, slow-connection mode, composing length, cache),
 * in a RAM ring of the last [CAPACITY] entries. Written out only by an explicit export; cleared when the setting is off.
 * Never active in password fields, in fields that ask for no personalized learning or for no suggestions, or with the always-incognito setting on;
 * every entry also passes [dev.vibeboard.collect.Keep] (nothing is kept from a private field).
 * Disabled it costs one boolean read per connection lookup.
 *
 * Fingerprints are keyed with a random secret made for each process and again at every clear, kept in RAM only and never exported:
 * equal texts have equal fingerprints within one trace, but a fingerprint in an exported trace cannot be matched against guesses.
 */
object EditorTrace {
    /** a full ring of typical entries (~120 characters) is about 0.7 MB and lasts two to three minutes of typing */
    const val CAPACITY = 4000

    /** what the keyboard itself believes, read for every entry */
    interface Belief {
        fun cursor(): Int
        fun selectionEnd(): Int
        fun cacheLength(): Int
        fun cacheFingerprint(): Int
        fun nestLevel(): Int
        fun slow(): Boolean
    }

    @Volatile @JvmField var active = false
    @JvmField var belief: Belief? = null
    @JvmField var composerLength: IntSupplier? = null
    @Volatile private var tag = ""

    /** entries refused by the privacy gate ([dev.vibeboard.collect.Keep]) since the last one that was kept: shown as dropped= on that one, so a
     *  stretch of private fields (whose start callbacks are never kept) is visible instead of looking like a missing callback */
    private var dropped = 0
    /** the field that started last is one the keyboard keeps nothing from (set by start) */
    @Volatile private var fieldPrivate = false
    /** the user's switch vb_debug_trace_private (read at each start): entries from private fields are recorded, without fingerprints and marked priv=1 */
    @Volatile private var privateSwitch = false
    private fun priv() = fieldPrivate || dev.vibeboard.collect.Keep.isPrivate()
    /** callers that add their own fingerprints to an entry: false in a private field (its entries carry none) */
    @JvmStatic fun fingerprintsAllowed(): Boolean = !priv()
    /** how often the editor connection handed to [wrap] changed (ic=): a new number is a new connection */
    private var connectionGen = 0
    /** life cycle of the keyboard as the system last told it: b=bound, i=input started (onStartInput, not yet finished), v=input view started, w=window shown */
    @Volatile @JvmField var lifeInput = false
    @Volatile @JvmField var lifeView = false
    @Volatile @JvmField var lifeWindow = false
    @Volatile @JvmField var lifeBound = false

    private val ring = arrayOfNulls<String>(CAPACITY)
    private var next = 0
    private var count = 0
    private var t0 = -1L
    private var lastTarget: InputConnection? = null
    private var lastProxy: InputConnection? = null

    private val random = SecureRandom()
    private var mac = newMac()
    private fun newMac(): Mac = Mac.getInstance("HmacSHA256").apply {
        val key = ByteArray(32).also { random.nextBytes(it) }
        init(SecretKeySpec(key, "HmacSHA256"))
        key.fill(0)
    }

    /** 16-bit fingerprint of a text, keyed with the secret of this trace (see the class comment); 0 for no text */
    @Synchronized @JvmStatic fun fingerprint(text: CharSequence?): Int {
        if (text == null || text.isEmpty()) return 0
        val bytes = ByteArray(text.length * 2)
        for (i in text.indices) { val c = text[i].code; bytes[2 * i] = (c ushr 8).toByte(); bytes[2 * i + 1] = c.toByte() }
        val h = mac.doFinal(bytes)
        return ((h[0].toInt() and 0xFF) shl 8) or (h[1].toInt() and 0xFF)
    }

    /** which of our features issues the next calls ("key", "repeat", "held-release", "resume", "mem-resume", "update",
     *  "no-resume:REASON" when the strip is set neutral instead of resuming, ...) */
    @JvmStatic fun tag(name: String) { if (active) tag = name }

    /** called at every onStartInput: switches the trace on or off for this field */
    @JvmStatic fun start(setting: Boolean, password: Boolean, packageName: String?, inputType: Int, imeOptions: Int, restarting: Boolean) =
        start(setting, password, false, false, packageName, inputType, imeOptions, restarting)

    /** [hardOff]: password, e-mail, address, own app, lock screen: never recorded. [privateField]: incognito, no personalized learning, no suggestions: recorded only with [privateSwitch] (priv=1, no fingerprints) */
    @JvmStatic fun start(setting: Boolean, hardOff: Boolean, privateField: Boolean, privateSwitch: Boolean, packageName: String?, inputType: Int, imeOptions: Int, restarting: Boolean) {
        this.fieldPrivate = privateField; this.privateSwitch = privateSwitch
        if (!setting) { if (active || count > 0) clear(); active = false; return }
        active = !hardOff
        if (!active) return
        callback("onStartInput", "restarting=$restarting pkg=${packageName ?: "?"} inputType=0x${Integer.toHexString(inputType)} imeOptions=0x${Integer.toHexString(imeOptions)}")
    }

    @Synchronized @JvmStatic fun clear() { ring.fill(null); next = 0; count = 0; t0 = -1L; tag = ""; dropped = 0; mac = newMac() }

    @JvmStatic fun callback(name: String, numbers: String) { if (active) add("cb", name, numbers, "", -1) }
    /** every channel that can say where the editor's selection is, as numbers (no text), for the trace of a restarted field: getSurroundingText (API 31+) and getExtractedText */
    @JvmStatic fun channels(ic: InputConnection?) {
        if (!active || ic == null) return
        val sb = StringBuilder()
        try {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                val s = ic.getSurroundingText(48, 48, 0)
                if (s == null) sb.append("surround=null") else sb.append("surround sel=").append(s.selectionStart).append(',').append(s.selectionEnd).append(" off=").append(s.offset).append(" len=").append(s.text.length)
            }
            val et = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest().also { it.hintMaxChars = 0; it.hintMaxLines = 0; it.token = 1 }, 0)
            if (et == null) sb.append(" extracted=null") else sb.append(" extracted sel=").append(et.selectionStart).append(',').append(et.selectionEnd).append(" len=").append(et.text?.length ?: -1)
        } catch (e: Exception) { sb.append(" error") }
        add("cb", "channels", sb.toString(), "", -1)
    }

    /** a write the keyboard is about to make (key event, delete): numbers only, plus whether it goes through the traced connection (via=proxy), an untraced one (via=raw) or nowhere (via=none) */
    @JvmStatic fun write(name: String, numbers: String, ic: InputConnection?) {
        if (!active) return
        val via = if (ic == null) "none" else if (Proxy.isProxyClass(ic.javaClass)) "proxy" else "raw"
        add("cb", "write-$name", "$numbers via=$via", "", -1)
    }

    @JvmStatic fun wrap(ic: InputConnection?): InputConnection? {
        if (ic == null) return null
        val timed = TimedInputConnection.wrap(ic)!! // every call is timed (IcStats); the trace, when on, is the outer layer
        if (!active) return timed
        if (ic === lastTarget) return lastProxy
        connectionGen++
        val proxy = Proxy.newProxyInstance(InputConnection::class.java.classLoader, arrayOf(InputConnection::class.java)) { _, method, args ->
            val start = System.nanoTime()
            val result = try {
                method.invoke(timed, *(args ?: emptyArray()))
            } catch (e: InvocationTargetException) {
                if (active) add("call", method.name, describeArgs(args), "threw", System.nanoTime() - start)
                throw e.cause ?: e
            }
            if (active) add("call", method.name, describeArgs(args), describeResult(result), System.nanoTime() - start)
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
            is KeyEvent -> if (priv()) "act=${it.action}" else "act=${it.action},key=${it.keyCode}"   // the key code of a typed key says which letter: not in a private field
            is ExtractedText -> "x"
            else -> it.javaClass.simpleName
        }
    } ?: ""

    private fun describeResult(r: Any?): String = when (r) {
        null -> "null"
        is Boolean -> r.toString()
        is CharSequence -> if (priv()) "len=${r.length}" else "len=${r.length} fp=${Integer.toHexString(fingerprint(r))}"
        is ExtractedText -> "sel=${r.selectionStart},${r.selectionEnd} off=${r.startOffset} len=${r.text?.length ?: -1}${if (priv()) "" else " fp=" + Integer.toHexString(fingerprint(r.text))}"
        else -> r.javaClass.simpleName
    }

    /** one entry: d= is the duration of a call in ms (wall clock on the calling thread); cursor= is the keyboard's expected selection
     *  (start, and ..end when it is a range; -1 = unknown), nest= its batch-edit depth, slow=1 while it is in the slow-connection mode */
    @Synchronized private fun add(kind: String, name: String, args: String, result: String, nanos: Long) {
        if (dev.vibeboard.collect.Keep.isPassword()) { dev.vibeboard.collect.Keep.allowed(); return } // a password field: never recorded, whatever the switch says, not even as a gap; only the refusal is counted in memory
        val priv = priv()
        if (priv && !privateSwitch) { dev.vibeboard.collect.Keep.allowed(); dropped++; return } // nothing is kept from a private field; only the number of refusals is counted
        if (!priv && dropped > 0) { val n = dropped; dropped = 0; addEntry("cb", "private-gap", "events=$n", "", -1, false) } // one entry says why the trace has a hole
        addEntry(kind, name, args, result, nanos, priv)
    }

    private fun addEntry(kind: String, name: String, args: String, result: String, nanos: Long, priv: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (t0 < 0) t0 = now
        val b = belief
        val start = b?.cursor() ?: -1
        val end = b?.selectionEnd() ?: start
        val sb = StringBuilder(200)
        sb.append("t=").append(now - t0).append(' ').append(kind).append('=').append(name).append(" args=[").append(args).append("] res=[").append(result).append(']')
        if (nanos >= 0) sb.append(" d=").append((nanos + 500_000) / 1_000_000)
        sb.append(" | cursor=").append(start)
        if (end != start) sb.append("..").append(end)
        sb.append(" composing=").append(composerLength?.asInt ?: -1)
            .append(" cache=").append(b?.cacheLength() ?: -1).append(if (priv) "" else "/" + Integer.toHexString(b?.cacheFingerprint() ?: 0))
            .append(" nest=").append(b?.nestLevel() ?: -1).append(" slow=").append(if (b?.slow() == true) 1 else 0)
            .append(" tag=").append(tag)
            .append(" life=").append(if (lifeBound) "b" else "-").append(if (lifeInput) "i" else "-").append(if (lifeView) "v" else "-").append(if (lifeWindow) "w" else "-")
            .append(" ic=").append(connectionGen)
        if (priv) sb.append(" priv=1")
        ring[next] = sb.toString()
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
