package app.steadycast.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.steadycast.player.AppModel
import app.steadycast.player.core.RemoteButton
import kotlinx.coroutines.delay

/** What a button is when pressed, and when held. The same twice means holding it is nothing special. */
fun buttonsFor(e: KeyEvent): Pair<RemoteButton, RemoteButton>? = when {
    e.isOk() -> RemoteButton.OK to RemoteButton.HOLD_OK
    e.key == Key.DirectionUp -> RemoteButton.UP to RemoteButton.HOLD_UP
    e.key == Key.DirectionDown -> RemoteButton.DOWN to RemoteButton.HOLD_DOWN
    e.key == Key.DirectionLeft -> RemoteButton.LEFT to RemoteButton.HOLD_LEFT
    e.key == Key.DirectionRight -> RemoteButton.RIGHT to RemoteButton.HOLD_RIGHT
    e.key == Key.MediaPlayPause || e.key == Key.MediaPlay || e.key == Key.MediaPause -> RemoteButton.PLAY to RemoteButton.HOLD_PLAY
    e.key == Key.ChannelUp -> RemoteButton.CHANNEL_UP to RemoteButton.CHANNEL_UP
    e.key == Key.ChannelDown -> RemoteButton.CHANNEL_DOWN to RemoteButton.CHANNEL_DOWN
    e.key == Key.MediaRewind -> RemoteButton.REWIND to RemoteButton.REWIND
    e.key == Key.MediaFastForward -> RemoteButton.FORWARD to RemoteButton.FORWARD
    e.key == Key.Menu -> RemoteButton.MENU to RemoteButton.MENU
    else -> null
}

/**
 * Tells a press from a hold. A press acts when the button is let go, since until then it may turn
 * into a hold. Where [quick] says so, a button acts at once, and again and again while it's held.
 */
class Presses(private val quick: (RemoteButton) -> Boolean) {
    private var key: Key? = null
    private var held = false
    private var done = false

    /** [act] also gets how many times the button has repeated. */
    fun handle(e: KeyEvent, act: (RemoteButton, Int) -> Unit): Boolean {
        val (short, long) = buttonsFor(e) ?: return false
        val n = e.nativeKeyEvent.repeatCount
        if (e.type == KeyEventType.KeyDown) when {
            n == 0 -> { key = e.key; held = false; done = quick(short); if (done) act(short, 0) }
            key != e.key -> Unit // It went down somewhere else.
            short == long -> if (done) act(short, n)
            quick(long) -> { held = true; act(long, n) }
            !held -> { held = true; act(long, n) }
        } else if (e.type == KeyEventType.KeyUp && key == e.key) {
            key = null
            if (!held && !done) act(short, 0)
        }
        return true
    }
}

/** Runs [act] when Back is held on this screen. */
@Composable
fun OnHoldBack(model: AppModel, act: () -> Unit) {
    val latest by rememberUpdatedState(act)
    DisposableEffect(model) {
        val mine = { latest() }
        model.holdBack = mine
        onDispose { if (model.holdBack === mine) model.holdBack = null }
    }
}

/** Shows a channel number while it's typed, then passes it on. */
@Composable
fun Digits(digits: String, modifier: Modifier, done: (Int) -> Unit) {
    val latest by rememberUpdatedState(done)
    LaunchedEffect(digits) {
        if (digits.isEmpty()) return@LaunchedEffect
        delay(1_600)
        latest(digits.toInt())
    }
    if (digits.isNotEmpty()) Box(modifier.background(Ink.Bar, RoundedCornerShape(12.dp)).padding(horizontal = 24.dp, vertical = 12.dp)) {
        Label(digits, 28 to 40, weight = FontWeight.SemiBold)
    }
}

private val DIGITS = listOf(
    Key.Zero to Key.NumPad0, Key.One to Key.NumPad1, Key.Two to Key.NumPad2, Key.Three to Key.NumPad3, Key.Four to Key.NumPad4,
    Key.Five to Key.NumPad5, Key.Six to Key.NumPad6, Key.Seven to Key.NumPad7, Key.Eight to Key.NumPad8, Key.Nine to Key.NumPad9,
)

fun digitOf(k: Key) = DIGITS.indexOfFirst { it.first == k || it.second == k }.takeIf { it >= 0 }?.toString()

/** "KEYCODE_PROG_RED" as "Red". */
fun keyName(code: Int): String = android.view.KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_").removePrefix("PROG_")
    .let { if (it.all(Char::isDigit)) "Button $it" else it.replace('_', ' ').lowercase().replaceFirstChar(Char::uppercase) }
