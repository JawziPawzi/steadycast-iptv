package app.steadycast.player.ui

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
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.steadycast.player.AppModel
import app.steadycast.player.PlayerController
import app.steadycast.player.R
import app.steadycast.player.Screen
import app.steadycast.player.core.Picture
import kotlinx.coroutines.delay

/**
 * Puts the remote's focus here when the screen opens. Does nothing on phones. In a scrolling list,
 * pass a flag kept outside it in [done], or focus jumps back each time the row is created again.
 */
fun Modifier.autoFocus(done: MutableState<Boolean>? = null): Modifier = composed {
    val requester = remember { FocusRequester() }
    val tv = LocalIsTv.current
    val wanted = done?.value != true
    LaunchedEffect(wanted) {
        if (tv && wanted) {
            runCatching { requester.requestFocus() }
            // A new window can take a moment to accept focus.
            delay(80)
            runCatching { requester.requestFocus() }
            done?.value = true
        }
    }
    focusRequester(requester)
}

@OptIn(UnstableApi::class)
@Composable
fun VideoSurface(
    model: AppModel, modifier: Modifier = Modifier, focusRetry: Boolean = false, controller: PlayerController = model.player, canRetry: Boolean = true,
) {
    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        AndroidView(
            factory = { context ->
                PlayerView(context).apply {
                    useController = false
                    keepScreenOn = true
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    // The video only takes on a new size when the window is next drawn. If nothing else on
                    // screen changes, that never comes and the picture stays small, so ask for it.
                    addOnLayoutChangeListener { v, l, t, r, b, oldL, oldT, oldR, oldB ->
                        if (r - l != oldR - oldL || b - t != oldB - oldT) v.post { videoSurfaceView?.requestLayout(); v.invalidate() }
                    }
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = {
                it.player = controller.player
                it.resizeMode = when (model.settings.picture) {
                    Picture.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                    Picture.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    Picture.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                }
            },
            onRelease = { it.player = null },
        )
        val error = controller.error
        if (error != null) {
            Column(Modifier.padding(24.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
                Label(error, 15 to 18)
                if (canRetry) Tap(controller::retry, Modifier.height(48.dp).then(if (focusRetry) Modifier.autoFocus() else Modifier), Ink.Raised) { Label("Try again", 15 to 18, Modifier.padding(horizontal = 20.dp), FontWeight.SemiBold) }
            }
        } else if (controller.buffering) {
            CircularProgressIndicator(Modifier.size(36.dp), color = Ink.Text, strokeWidth = 3.dp)
        }
    }
}

@Composable
fun NoticeBar(text: String, modifier: Modifier = Modifier) {
    Box(modifier.background(Ink.Notice, RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 9.dp)) {
        Label(text, 14 to 17, color = Ink.Text)
    }
}

@Composable
fun PlayButton(controller: PlayerController) =
    Tap(controller::togglePlay, Modifier.size(48.dp), Ink.Focus, Ink.OnFocus, RoundedCornerShape(24.dp)) {
        if (controller.wanted && controller.error == null) Glyph(R.drawable.ic_pause, "Pause") else Glyph(R.drawable.ic_play, "Play")
    }

@Composable
fun Immersive() {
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
