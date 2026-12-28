package com.iveyc905.understudy.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.iveyc905.understudy.AppModel
import com.iveyc905.understudy.PlayerController
import com.iveyc905.understudy.R
import com.iveyc905.understudy.Screen
import com.iveyc905.understudy.core.GuideLayout
import kotlinx.coroutines.delay

/**
 * Puts the remote's focus here when the screen opens. Does nothing on phones. In a scrolling list,
 * pass a flag kept outside it in [done], or focus jumps back each time the row is created again.
 */
fun Modifier.autoFocus(done: MutableState<Boolean>? = null): Modifier = composed {
    val requester = remember { FocusRequester() }
    val tv = LocalIsTv.current
    LaunchedEffect(Unit) {
        if (tv && done?.value != true) {
            runCatching { requester.requestFocus() }
            done?.value = true
        }
    }
    focusRequester(requester)
}

@OptIn(UnstableApi::class)
@Composable
fun VideoSurface(controller: PlayerController, modifier: Modifier = Modifier, focusRetry: Boolean = false) {
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                PlayerView(context).apply {
                    useController = false
                    keepScreenOn = true
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    player = controller.player
                }
            },
            modifier = Modifier.fillMaxSize(),
            onRelease = { it.player = null },
        )
        val error = controller.error
        if (error != null) {
            Column(Modifier.padding(24.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
                Label(error, 15 to 18)
                Tap(controller::retry, Modifier.height(48.dp).then(if (focusRetry) Modifier.autoFocus() else Modifier), Ink.Raised) { Label("Try again", 15 to 18, Modifier.padding(horizontal = 20.dp), FontWeight.SemiBold) }
            }
        } else if (controller.buffering) {
            CircularProgressIndicator(Modifier.size(36.dp), color = Ink.Text, strokeWidth = 3.dp)
        }
    }
}

@Composable
fun NoticeBar(text: String, modifier: Modifier = Modifier) {
    Box(modifier.background(Ink.Notice, RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 9.dp)) {
        Label(text, 14 to 17, color = Color(0xFFCFE9E4))
    }
}

@Composable
fun FullPlayer(model: AppModel) {
    val tv = LocalIsTv.current
    val controller = model.player
    var pokes by remember { mutableIntStateOf(0) }
    var info by remember { mutableStateOf(true) }
    LaunchedEffect(pokes, controller.channel?.key) {
        info = true
        delay(4_000)
        info = false
    }
    if (!tv) Immersive()
    val focus = remember { FocusRequester() }
    LaunchedEffect(controller.error) { if (controller.error == null) runCatching { focus.requestFocus() } }
    Box(
        Modifier.fillMaxSize()
            .focusRequester(focus)
            .onKeyEvent { e ->
                if (controller.error != null) return@onKeyEvent false
                val step = when (e.key) {
                    Key.DirectionUp, Key.ChannelUp -> 1
                    Key.DirectionDown, Key.ChannelDown -> -1
                    else -> 0
                }
                val handled = step != 0 || e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.MediaPlayPause
                if (handled && e.type == KeyEventType.KeyDown) when {
                    step != 0 -> model.zap(step)
                    e.key == Key.MediaPlayPause -> controller.togglePlay()
                    else -> pokes++
                }
                handled
            }
            .focusable()
            .pointerInput(Unit) { detectTapGestures { pokes++ } },
    ) {
        VideoSurface(controller, Modifier.fillMaxSize(), focusRetry = true)
        controller.notice?.let { NoticeBar(it, Modifier.align(Alignment.TopCenter).padding(top = 32.dp)) }
        val c = controller.channel
        if (info && c != null) {
            val now = model.epg[c.key]?.let { GuideLayout.current(it, model.now) }
            Row(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0xCC0E1416)).padding(horizontal = 48.dp, vertical = 24.dp),
                Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                    Label(now?.title ?: c.name, 20 to 30, weight = FontWeight.SemiBold, lines = 1)
                    Label(if (now != null) "${c.name}, ${minutesLeft(now, model.now)}" else "Live", 15 to 19, color = Ink.Muted, lines = 1)
                }
                if (!tv) {
                    PlayButton(controller)
                    Tap({ model.screen = Screen.LIVE }, Modifier.size(48.dp), Ink.Raised) { Glyph(R.drawable.ic_back, "Leave full screen") }
                }
            }
        }
    }
}

@Composable
fun PlayButton(controller: PlayerController) =
    Tap(controller::togglePlay, Modifier.size(48.dp), Ink.Focus, Ink.OnFocus, RoundedCornerShape(24.dp)) {
        if (controller.playing) Glyph(R.drawable.ic_pause, "Pause") else Glyph(R.drawable.ic_play, "Play")
    }

@Composable
private fun Immersive() {
    val activity = LocalContext.current as? Activity ?: return
    DisposableEffect(activity) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}
