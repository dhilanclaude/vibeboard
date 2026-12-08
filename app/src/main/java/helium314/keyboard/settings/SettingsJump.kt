// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * "Show in settings" (vibeboard): a settings search result can be opened on the screen that shows the setting, scrolled to
 * the row and with the row highlighted for a moment. The row is found by its title (what [helium314.keyboard.settings.preferences.Preference]
 * shows as its name, which is what the search result shows too), so every kind of row, with or without a stored key, works
 * the same way. [navigateTo] with a title asks for it; the first row that shows that title consumes the request.
 */
object SettingsJump {
    /** the title of the row to show; null: none */
    val target = MutableStateFlow<String?>(null)

    /** how long a request stays valid when no row shows it (the screen does not have it, or it is hidden) */
    private const val EXPIRES_MS = 6000L

    private var requestedAt = 0L

    /** tests: called with the title of the row that found the request and starts to highlight */
    @Volatile var litHook: ((String) -> Unit)? = null

    fun request(title: String?) {
        requestedAt = android.os.SystemClock.elapsedRealtime()
        dev.vibeboard.engine.DiagLog.i("VbJump", "request " + title)
        target.value = title
    }

    /** false once the request is older than [EXPIRES_MS] */
    fun fresh() = android.os.SystemClock.elapsedRealtime() - requestedAt < EXPIRES_MS

    fun done(title: String) { target.compareAndSet(title, null) }
}

/** true inside the list of search results: those rows are the result itself and never take part in the jump */
val LocalInSearchResults = compositionLocalOf { false }

/** closes the search field of the screen that shows the search results (a jump to the screen that is already open starts with this) */
val LocalCloseSearch = compositionLocalOf<() -> Unit> { {} }

/**
 * The jump modifier of the row titled [name]: nothing unless a jump to that title is pending; then it scrolls the row into view
 * (with some of its surroundings), and highlights it for about two seconds.
 */
@Composable
fun jumpModifier(name: String): Modifier {
    if (LocalInSearchResults.current) return Modifier
    val target by SettingsJump.target.collectAsState()
    if (target != name || !SettingsJump.fresh()) return Modifier
    return highlightModifier(name)
}

@Composable
private fun highlightModifier(name: String): Modifier {
    val requester = remember { BringIntoViewRequester() }
    var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    var lit by remember { mutableStateOf(true) }
    val margin = with(LocalDensity.current) { 160.dp.toPx() }
    LaunchedEffect(name) {
        delay(350) // the screen is laid out and the navigation animation has started
        requester.bringIntoView(Rect(0f, -margin, size.width.toFloat(), size.height + margin))
        dev.vibeboard.engine.DiagLog.i("VbJump", "lit " + name) // the row was found and is highlighted (read by the emulator sweep of the jumps)
        SettingsJump.litHook?.invoke(name)
        delay(1800)
        lit = false
        delay(600)
        SettingsJump.done(name)
    }
    val color by animateColorAsState(
        if (lit) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        tween(400), label = "jump highlight",
    )
    return Modifier.onSizeChanged { size = it }.bringIntoViewRequester(requester).background(color)
}

/**
 * A long press (the system's long-press time, without moving) calls [onLongPress]. Watches in the initial pass without consuming, so rows that
 * have a click of their own (a switch row, a list row) keep working; once the long press fires, the rest of that touch is consumed so
 * that the row does not also get its click.
 */
fun Modifier.onLongPress(onLongPress: () -> Unit): Modifier = pointerInput(onLongPress) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val slop = viewConfiguration.touchSlop
        var fired = false
        try {
            withTimeout(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    if (ev.changes.none { it.pressed }) break
                    if (ev.changes.any { (it.position - down.position).getDistance() > slop }) break
                }
            }
        } catch (_: PointerEventTimeoutCancellationException) {
            fired = true
        }
        if (fired) {
            onLongPress()
            while (true) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                ev.changes.forEach { it.consume() }
                if (ev.changes.none { it.pressed }) break
            }
        }
    }
}
