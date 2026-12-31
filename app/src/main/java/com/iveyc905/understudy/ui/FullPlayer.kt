package com.iveyc905.understudy.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.iveyc905.understudy.AppModel
import com.iveyc905.understudy.MainActivity
import com.iveyc905.understudy.Popup
import com.iveyc905.understudy.Screen
import com.iveyc905.understudy.core.Archive
import com.iveyc905.understudy.core.Channel
import com.iveyc905.understudy.core.Film
import com.iveyc905.understudy.core.FrameRate
import com.iveyc905.understudy.core.GuideLayout
import com.iveyc905.understudy.core.PlayerAction
import com.iveyc905.understudy.core.RemoteButton
import kotlinx.coroutines.delay

private enum class Panel { NONE, BANNER, CONTROLS, CHANNELS, HISTORY }

@Composable
fun FullPlayer(model: AppModel) {
    val tv = LocalIsTv.current
    val s = model.settings
    val controller = model.player
    val activity = LocalContext.current as? MainActivity
    var panel by remember { mutableStateOf(Panel.BANNER) }
    var pokes by remember { mutableIntStateOf(0) }
    var digits by remember { mutableStateOf("") }
    var backDown by remember { mutableStateOf(false) }
    val press = remember { Press() }
    val focus = remember { FocusRequester() }
    val lists = panel == Panel.CHANNELS || panel == Panel.HISTORY

    val film = controller.film
    LaunchedEffect(controller.channel?.key, controller.archive, film?.key) { if (!lists) { panel = if (panel == Panel.CONTROLS) panel else Panel.BANNER; pokes++ } }
    LaunchedEffect(panel, pokes, model.popup) {
        if (panel == Panel.NONE || model.popup != null) return@LaunchedEffect
        if (panel != Panel.BANNER && s.panelSeconds == 0) return@LaunchedEffect
        // Give lists longer than a glance.
        delay(maxOf(s.panelSeconds, 3) * (if (lists) 3_000L else 1_000L))
        panel = Panel.NONE
    }
    LaunchedEffect(digits) {
        if (digits.isEmpty()) return@LaunchedEffect
        delay(1_600)
        model.playNumber(digits.toInt())
        digits = ""
    }
    // The video holds focus unless a panel with buttons is open.
    LaunchedEffect(panel == Panel.NONE || panel == Panel.BANNER, controller.error, model.popup) {
        if ((panel == Panel.NONE || panel == Panel.BANNER) && controller.error == null && model.popup == null) {
            // Removing the panel that had focus clears it a moment later, so ask again after that.
            repeat(4) {
                runCatching { focus.requestFocus() }
                delay(60)
            }
        }
    }
    BackHandler(panel != Panel.NONE && panel != Panel.BANNER) { panel = Panel.NONE }
    if (!tv && !model.inPip) Immersive()
    MatchFrameRate(model)

    fun skip(seconds: Int) {
        if (!controller.skip(seconds)) model.say("This stream can't be rewound.")
        if (panel == Panel.NONE) panel = Panel.BANNER
        pokes++
    }

    fun run(a: PlayerAction) {
        when (a) {
            PlayerAction.NONE -> Unit
            PlayerAction.INFO -> { panel = Panel.CONTROLS; pokes++ }
            PlayerAction.MENU -> if (controller.film != null) model.filmPlayerMenu(activity?.pictureInPicture()) else model.playerMenu(activity?.pictureInPicture())
            PlayerAction.CHANNELS -> panel = Panel.CHANNELS
            PlayerAction.HISTORY -> panel = Panel.HISTORY
            PlayerAction.GUIDE -> model.screen = Screen.LIVE
            PlayerAction.SEARCH -> model.screen = Screen.SEARCH
            PlayerAction.NEXT_CHANNEL -> model.zap(1)
            PlayerAction.PREVIOUS_CHANNEL -> model.zap(-1)
            PlayerAction.LAST_CHANNEL -> model.playLast()
            PlayerAction.PROGRAMS -> controller.channel?.let { model.popup = Popup.Programs(it) }
            PlayerAction.FAVORITE -> controller.channel?.let {
                model.say(if (it.key in model.config.favorites) "Removed from favorites." else "Added to favorites.")
                model.toggleFavorite(it)
            }
            PlayerAction.PICTURE -> model.nextPicture()
            PlayerAction.AUDIO -> model.audioMenu()
            PlayerAction.SUBTITLES -> model.subtitleMenu()
            PlayerAction.REWIND -> skip(-model.settings.skipSeconds)
            PlayerAction.FORWARD -> skip(model.settings.skipSeconds)
            PlayerAction.RECORD -> controller.channel?.let { c -> model.recordMenu(c, model.epg[c.key]?.let { GuideLayout.current(it, model.now) }) }
            PlayerAction.MULTIVIEW -> model.openMultiview()
            PlayerAction.PAUSE -> { controller.togglePlay(); panel = Panel.BANNER; pokes++ }
        }
    }

    /** With a film there are no channels to change, so the arrows skip and everything else opens the controls. */
    fun filmKey(e: KeyEvent): Boolean {
        val way = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> 0 }
        if (way == 0) return press.handle(e) { run(if (it == RemoteButton.HOLD_OK || it == RemoteButton.MENU) PlayerAction.MENU else PlayerAction.INFO) }
        val n = e.nativeKeyEvent.repeatCount
        // Holding skips again and again, in bigger steps the longer it's held.
        if (e.type == KeyEventType.KeyDown && n % 4 == 0) skip(way * s.skipSeconds * (if (n > 40) 10 else if (n > 16) 4 else 1))
        return true
    }

    Box(
        Modifier.fillMaxSize()
            // Left alone, the first Back only moves focus from the panel to the video and the panel stays.
            .onPreviewKeyEvent { e ->
                val open = panel != Panel.NONE && panel != Panel.BANNER
                if (e.key != Key.Back || !(open || backDown)) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown) backDown = true
                else if (backDown) { backDown = false; panel = Panel.NONE }
                true
            }
            .focusRequester(focus)
            .onKeyEvent { e ->
                if (controller.error != null || (panel != Panel.NONE && panel != Panel.BANNER)) return@onKeyEvent false
                val down = e.type == KeyEventType.KeyDown
                val digit = digitOf(e.key)
                when {
                    digit != null && film == null -> { if (down && digits.length < 5) digits += digit; true }
                    film != null && (e.key == Key.ChannelUp || e.key == Key.ChannelDown) -> true
                    e.key == Key.ChannelUp -> { if (down) model.zap(1); true }
                    e.key == Key.ChannelDown -> { if (down) model.zap(-1); true }
                    e.key == Key.MediaPlayPause || e.key == Key.MediaPlay || e.key == Key.MediaPause -> { if (down) run(PlayerAction.PAUSE); true }
                    e.key == Key.MediaRewind -> { if (down) skip(-s.skipSeconds); true }
                    e.key == Key.MediaFastForward -> { if (down) skip(s.skipSeconds); true }
                    film != null -> filmKey(e)
                    else -> press.handle(e) { run(s.action(it)) }
                }
            }
            .focusable()
            .pointerInput(Unit) { detectTapGestures(onLongPress = { run(PlayerAction.MENU) }) { panel = if (panel == Panel.NONE || panel == Panel.BANNER) Panel.CONTROLS else Panel.NONE; pokes++ } },
    ) {
        VideoSurface(model, Modifier.fillMaxSize(), focusRetry = true)
        if (model.inPip) return@Box
        controller.notice?.let { NoticeBar(it, Modifier.align(Alignment.TopCenter).padding(top = 32.dp)) }
        if (digits.isNotEmpty()) Box(Modifier.align(Alignment.TopStart).padding(48.dp).background(Ink.Bar, RoundedCornerShape(12.dp)).padding(horizontal = 24.dp, vertical = 12.dp)) {
            Label(digits, 28 to 40, weight = FontWeight.SemiBold)
        }
        val shade = Ink.Ground.copy(alpha = s.panelOpacity / 100f)
        if (panel != Panel.NONE && s.clockInPlayer) Box(Modifier.align(Alignment.TopEnd).padding(28.dp).background(shade, RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 8.dp)) {
            Label(clock(model.now), 16 to 20, weight = FontWeight.SemiBold)
        }
        val keepOpen = Modifier.onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) pokes++; false }
        when (panel) {
            Panel.NONE -> Unit
            Panel.BANNER, Panel.CONTROLS -> if (film != null) {
                Column(Modifier.align(Alignment.BottomStart).then(keepOpen).fillMaxWidth().background(shade).padding(horizontal = if (tv) 48.dp else 28.dp, vertical = 22.dp), Arrangement.spacedBy(16.dp)) {
                    FilmBanner(model, film) { pokes++ }
                    if (panel == Panel.CONTROLS) FilmControls(model, ::skip) { run(it) }
                }
            } else controller.channel?.let { c ->
                Column(Modifier.align(Alignment.BottomStart).then(keepOpen).fillMaxWidth().background(shade).padding(horizontal = if (tv) 48.dp else 28.dp, vertical = 22.dp), Arrangement.spacedBy(16.dp)) {
                    Banner(model, c)
                    if (panel == Panel.CONTROLS) Controls(model, c, activity, ::skip) { run(it) }
                }
            }
            Panel.CHANNELS, Panel.HISTORY -> {
                val list = if (panel == Panel.CHANNELS) model.visibleChannels() else remember(model.config.history, model.channels) {
                    model.config.history.mapNotNull { model.channel(it) }
                }
                Column(Modifier.then(keepOpen).width(if (tv) 470.dp else 360.dp).fillMaxHeight().background(shade).padding(horizontal = 14.dp)) {
                    ChannelPanel(model, if (panel == Panel.CHANNELS) "Channels" else "Recent channels", list) { panel = Panel.NONE }
                }
            }
        }
    }
}

@Composable
private fun Banner(model: AppModel, c: Channel) {
    val controller = model.player
    val guide = model.epg[c.key].orEmpty()
    val span = controller.archive
    val now = GuideLayout.current(guide, model.now)
    val next = GuideLayout.next(guide, model.now)
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
        Logo(model, c, 64.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(5.dp)) {
            Label(if (model.settings.showNumbers) "${c.number}  ${c.name}" else c.name, 15 to 19, color = Ink.Muted, lines = 1)
            Label(if (span != null) controller.archiveTitle else now?.title ?: "No guide for this channel", 20 to 28, weight = FontWeight.SemiBold, lines = 1)
            val behind = polled(controller, 1_000) { controller.behind() }
            if (behind > LATE) Label("${time(behind)} behind live", 14 to 17, color = Ink.Focus)
            if (span != null) Label("Catch-up from ${clock(span.start)}", 14 to 17, color = Ink.Muted)
            else if (now != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Label(clock(now.start), 14 to 16, color = Ink.Muted)
                    val part = ((model.now - now.start).toFloat() / (now.stop - now.start)).coerceIn(0f, 1f)
                    Box(Modifier.width(220.dp).height(4.dp).background(Ink.Raised, RoundedCornerShape(2.dp))) {
                        Box(Modifier.fillMaxWidth(part).height(4.dp).background(Ink.Focus, RoundedCornerShape(2.dp)))
                    }
                    Label(clock(now.stop), 14 to 16, color = Ink.Muted)
                    if (next != null) Label("Next: ${next.title}", 14 to 17, Modifier.weight(1f), color = Ink.Muted, lines = 1)
                }
            }
        }
    }
}

/** The player doesn't announce its position, so this asks for it again and again. */
@Composable
private fun <T> polled(key: Any, everyMs: Long, get: () -> T): T {
    var value by remember(key) { mutableStateOf(get()) }
    LaunchedEffect(key) { while (true) { value = get(); delay(everyMs) } }
    return value
}

/** Being a few seconds behind is normal for a stream. */
private const val LATE = 15_000L

@Composable
private fun FilmBanner(model: AppModel, film: Film, touched: () -> Unit) {
    val controller = model.player
    val (at, length) = polled(film.key, 500) { controller.filmProgress() }
    var dragged by remember(film.key) { mutableStateOf<Float?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (film.subtitle.isNotBlank()) Label(film.subtitle, 15 to 19, color = Ink.Muted, lines = 1)
        Label(film.title, 20 to 28, weight = FontWeight.SemiBold, lines = 1)
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            val part = if (length > 0) (at.toFloat() / length).coerceIn(0f, 1f) else 0f
            Label(time(dragged?.let { (it * length).toLong() } ?: at), 14 to 17, color = Ink.Muted)
            if (LocalIsTv.current) Box(Modifier.weight(1f).height(5.dp).background(Ink.Raised, RoundedCornerShape(3.dp))) {
                Box(Modifier.fillMaxWidth(part).height(5.dp).background(Ink.Focus, RoundedCornerShape(3.dp)))
            } else Slider(
                dragged ?: part, { dragged = it; touched() }, Modifier.weight(1f), enabled = length > 0,
                onValueChangeFinished = { dragged?.let { controller.seekFilm((it * length).toLong()) }; dragged = null },
            )
            if (length > 0) Label(time(length), 14 to 17, color = Ink.Muted)
        }
    }
}

@Composable
private fun FilmControls(model: AppModel, skip: (Int) -> Unit, run: (PlayerAction) -> Unit) {
    val controller = model.player
    val step = model.settings.skipSeconds
    val next = model.nextEpisode()
    ButtonRow(
        listOfNotNull<Pair<String, () -> Unit>>(
            (if (controller.wanted) "Pause" else "Play") to { controller.togglePlay() },
            "Back $step s" to { skip(-step) },
            "Forward $step s" to { skip(step) },
            if (next != null) "Next episode" to { model.play(next, 0) } else null,
            "Audio" to { run(PlayerAction.AUDIO) },
            "Subtitles" to { run(PlayerAction.SUBTITLES) },
            "Picture" to { run(PlayerAction.PICTURE) },
            "Menu" to { run(PlayerAction.MENU) },
            if (!LocalIsTv.current) "Close" to { model.leavePlayer() } else null,
        ),
    )
}

@Composable
private fun ButtonRow(buttons: List<Pair<String, () -> Unit>>) = LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    itemsIndexed(buttons) { i, (name, click) ->
        Tap(click, Modifier.height(48.dp).then(if (i == 0) Modifier.autoFocus() else Modifier), Ink.Raised) {
            Label(name, 15 to 18, Modifier.padding(horizontal = 18.dp), FontWeight.SemiBold, lines = 1)
        }
    }
}

@Composable
private fun Controls(model: AppModel, c: Channel, activity: MainActivity?, skip: (Int) -> Unit, run: (PlayerAction) -> Unit) {
    val controller = model.player
    val now = model.epg[c.key]?.let { GuideLayout.current(it, model.now) }
    val past = controller.archive != null
    val step = model.settings.skipSeconds
    val late = polled(controller, 1_000) { controller.behind() > LATE }
    val buttons = listOfNotNull<Pair<String, () -> Unit>>(
        (if (controller.wanted) "Pause" else "Play") to { controller.togglePlay() },
        if (past || controller.canRewind) "Back $step s" to { skip(-step) } else null,
        if (past || late) "Forward $step s" to { skip(step) } else null,
        if (past || late) "Go to live" to { controller.goLive() } else null,
        if (!past && now != null && Archive.available(c, now, model.now)) "From the start" to { model.playProgramme(c, now) } else null,
        (if (model.recordingOn(c) != null) "Stop recording" else "Record") to { run(PlayerAction.RECORD) },
        "Channels" to { run(PlayerAction.CHANNELS) },
        "Programs" to { run(PlayerAction.PROGRAMS) },
        "Audio" to { run(PlayerAction.AUDIO) },
        "Subtitles" to { run(PlayerAction.SUBTITLES) },
        "Picture" to { run(PlayerAction.PICTURE) },
        "Multiview" to { run(PlayerAction.MULTIVIEW) },
        "Menu" to { run(PlayerAction.MENU) },
        if (!LocalIsTv.current) "Close" to { model.screen = Screen.LIVE } else null,
    )
    ButtonRow(buttons)
}

@Composable
private fun ChannelPanel(model: AppModel, title: String, list: List<Channel>, close: () -> Unit) {
    val at = list.indexOfFirst { it.key == model.player.channel?.key }.coerceAtLeast(0)
    val first = remember { at }
    val placed = remember { mutableStateOf(false) }
    Label(title, 18 to 22, Modifier.padding(start = 12.dp, top = 28.dp, bottom = 12.dp), FontWeight.SemiBold)
    if (list.isEmpty()) Label("Nothing here yet.", 16 to 18, Modifier.padding(12.dp), color = Ink.Muted)
    LazyColumn(state = rememberLazyListState((first - 3).coerceAtLeast(0)), contentPadding = PaddingValues(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        itemsIndexed(list, key = { _, c -> c.key }) { i, c ->
            LoadEpg(model, c)
            Tap(
                { if (c.key != model.player.channel?.key) model.play(c); close() },
                Modifier.fillMaxWidth().height(66.dp).then(if (i == first) Modifier.autoFocus(placed) else Modifier),
                if (i == at) Ink.Raised else Ink.Ground.copy(alpha = 0f), align = Alignment.CenterStart, onHold = { model.channelMenu(c) },
            ) {
                Row(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    if (model.settings.showNumbers) Label(c.number.toString(), 14 to 16, Modifier.width(48.dp), lines = 1)
                    Logo(model, c, 40.dp)
                    Column(Modifier.weight(1f)) {
                        Label(c.name, 16 to 18, weight = FontWeight.SemiBold, lines = 1)
                        model.epg[c.key]?.let { GuideLayout.current(it, model.now) }?.let { Label(it.title, 14 to 16, lines = 1) }
                    }
                }
            }
        }
    }
}

/** Tells a press from a hold: a hold acts once the button repeats, a press when it's let go. */
private class Press {
    private var key: Key? = null
    private var held = false

    fun handle(e: KeyEvent, act: (RemoteButton) -> Unit): Boolean {
        val (short, long) = when {
            e.isOk() -> RemoteButton.OK to RemoteButton.HOLD_OK
            e.key == Key.DirectionUp -> RemoteButton.UP to RemoteButton.HOLD_UP
            e.key == Key.DirectionDown -> RemoteButton.DOWN to RemoteButton.HOLD_DOWN
            e.key == Key.DirectionLeft -> RemoteButton.LEFT to RemoteButton.HOLD_LEFT
            e.key == Key.DirectionRight -> RemoteButton.RIGHT to RemoteButton.HOLD_RIGHT
            e.key == Key.Menu -> RemoteButton.MENU to RemoteButton.MENU
            else -> return false
        }
        if (e.type == KeyEventType.KeyDown) {
            if (e.nativeKeyEvent.repeatCount == 0) { key = e.key; held = false }
            else if (key == e.key && !held) { held = true; act(long) }
        } else if (e.type == KeyEventType.KeyUp && key == e.key) {
            key = null
            if (!held) act(short)
        }
        return true
    }
}

private val DIGITS = listOf(
    Key.Zero to Key.NumPad0, Key.One to Key.NumPad1, Key.Two to Key.NumPad2, Key.Three to Key.NumPad3, Key.Four to Key.NumPad4,
    Key.Five to Key.NumPad5, Key.Six to Key.NumPad6, Key.Seven to Key.NumPad7, Key.Eight to Key.NumPad8, Key.Nine to Key.NumPad9,
)

private fun digitOf(k: Key) = DIGITS.indexOfFirst { it.first == k || it.second == k }.takeIf { it >= 0 }?.toString()

/** Switches the TV to a refresh rate that fits the video, and back afterwards. */
@Composable
private fun MatchFrameRate(model: AppModel) {
    val activity = LocalContext.current as? Activity ?: return
    val fps = if (model.settings.matchFrameRate && LocalIsTv.current) model.player.frameRate else 0f
    @Suppress("DEPRECATION")
    LaunchedEffect(fps) {
        if (fps <= 0f) return@LaunchedEffect
        val display = activity.windowManager.defaultDisplay
        val now = display.mode
        val modes = display.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
        val rate = FrameRate.best(fps, modes.map { it.refreshRate }) ?: return@LaunchedEffect
        val mode = modes.first { it.refreshRate == rate }
        activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = mode.modeId }
    }
    DisposableEffect(Unit) {
        onDispose { activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = 0 } }
    }
}
