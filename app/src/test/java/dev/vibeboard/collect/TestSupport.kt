// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

/** A portrait QWERTY geometry with 1080 px width (P = 108), used by all collect tests. */
object TestKb {
    const val WIDTH = 1080
    const val P = 108f
    const val ROW_H = 140f
    val profile = Profile.of(false, WIDTH, (ROW_H * 4).toInt(), P, ROW_H, "qwerty")
    val geometry: KeyGeometry = KeyGeometry(profile, buildMap {
        // the number row, one row above and exactly over the top letter row: 1 over q, 5 over t, 0 over p
        "1234567890".forEachIndexed { i, c -> put(c.code, floatArrayOf((i + 0.5f) * P, -0.5f * ROW_H)) }
        val rows = listOf("qwertyuiop" to 0.5f, "asdfghjkl" to 1f, "zxcvbnm" to 2f)
        rows.forEachIndexed { r, (keys, x0) ->
            keys.forEachIndexed { i, c -> put(c.code, floatArrayOf((x0 + i) * P, (r + 0.5f) * ROW_H)) }
        }
        put(Keys.SHIFT, floatArrayOf(0.75f * P, 2.5f * ROW_H)); put(Keys.BACKSPACE, floatArrayOf(9.25f * P, 2.5f * ROW_H))
        put(Keys.SYMBOLS, floatArrayOf(0.75f * P, 3.5f * ROW_H)); put(Keys.COMMA, floatArrayOf(2.5f * P, 3.5f * ROW_H))
        put(Keys.SPACE, floatArrayOf(5f * P, 3.5f * ROW_H, 5f * P, ROW_H)); put(Keys.PERIOD, floatArrayOf(7.5f * P, 3.5f * ROW_H)) // the bar is 5 P wide: a missed space is measured against its rectangle
        put(Keys.ENTER, floatArrayOf(9.25f * P, 3.5f * ROW_H))
    })

    fun cx(code: Int) = geometry.centreX(code)
    fun cy(code: Int) = geometry.centreY(code)

    /** A tap exactly on the center of [code] (or at an offset in P), down at [downMs], up 60 ms later. */
    fun tap(code: Int, downMs: Long, dxP: Float = 0f, dyP: Float = 0f, pressed: Int = code): Tap {
        val t = Tap(pressed, cx(code) + dxP * P, cy(code) + dyP * P, downMs, geometry, 0, 20f, 15f, 0.1f, 0.4f)
        t.upMs = downMs + 60
        return t
    }

    /** Taps for the letters of [word], [gapMs] apart starting at [start], linked in order. */
    fun taps(word: String, start: Long = 1000, gapMs: Long = 200, linker: TapLinker = TapLinker()): List<Tap> =
        word.mapIndexed { i, c -> tap(c.code, start + i * gapMs).also { linker.link(it) } }
}
