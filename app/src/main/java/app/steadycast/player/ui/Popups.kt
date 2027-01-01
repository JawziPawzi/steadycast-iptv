package app.steadycast.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.steadycast.player.AppModel
import app.steadycast.player.Popup
import app.steadycast.player.R
import app.steadycast.player.Recordings
import app.steadycast.player.core.Archive
import app.steadycast.player.core.Channel
import app.steadycast.player.core.Programme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun PopupHost(model: AppModel) {
    val popup = model.popup ?: return
    val density = LocalDensity.current
    Dialog({ if (model.popup === popup) model.popup = null }, DialogProperties(usePlatformDefaultWidth = false)) {
        // A dialog is its own window, which resets the scale the rest of the app uses.
        CompositionLocalProvider(LocalDensity provides density) {
            Column(
                Modifier.padding(20.dp).widthIn(max = 620.dp).fillMaxWidth().imePadding()
                    .background(Ink.Bar, RoundedCornerShape(20.dp)).padding(24.dp),
                Arrangement.spacedBy(14.dp),
            ) {
                when (popup) {
                    is Popup.Choose -> ChooseBody(model, popup)
                    is Popup.Ask -> AskBody(model, popup)
                    is Popup.Programs -> ProgramsBody(model, popup)
                    is Popup.About -> AboutBody(model, popup)
                    is Popup.Press -> PressBody(model, popup)
                    is Popup.Move -> popup.channel.let { c -> MoveBody(model, c.name, c.key, model.neighbors(c).map { it.key to it.name }) { model.move(c, it) } }
                    is Popup.MoveGroup -> MoveBody(model, popup.title, popup.id, model.groupsIn(popup.list)) { model.moveGroup(popup.list, popup.id, it) }
                }
            }
        }
    }
}

@Composable
private fun ChooseBody(model: AppModel, p: Popup.Choose) {
    Label(p.title, 21 to 25, weight = FontWeight.SemiBold)
    if (p.note.isNotEmpty()) Label(p.note, 15 to 17, color = Ink.Muted)
    val first = p.at?.coerceIn(p.options.indices) ?: p.options.indexOfFirst { it.selected }.coerceAtLeast(0)
    val list = rememberLazyListState(first)
    val placed = remember(p) { mutableStateOf(false) }
    LazyColumn(Modifier.heightIn(max = 480.dp), list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(p.options) { i, o ->
            Tap(
                { if (model.popup === p) model.popup = null; o.pick() },
                Modifier.fillMaxWidth().heightIn(min = 54.dp).then(if (i == first) Modifier.autoFocus(placed) else Modifier),
                Ink.Card, align = Alignment.CenterStart,
            ) {
                Row(Modifier.padding(horizontal = 18.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Label(o.label, 17 to 19, weight = if (o.selected) FontWeight.Bold else FontWeight.Medium)
                        if (o.detail.isNotEmpty()) Label(o.detail, 14 to 16)
                    }
                    if (o.selected) Label("Current", 14 to 16, weight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun AskBody(model: AppModel, p: Popup.Ask) {
    var text by remember(p) { mutableStateOf(p.initial) }
    var wrong by remember(p) { mutableStateOf<String?>(null) }
    Label(p.title, 21 to 25, weight = FontWeight.SemiBold)
    if (p.note.isNotEmpty()) Label(p.note, 15 to 17, color = Ink.Muted)
    Field(
        text, { t -> text = if (p.pin) t.filter { it.isDigit() }.take(8) else t; wrong = null }, p.label,
        Modifier.fillMaxWidth().autoFocus(), if (p.pin) KeyboardType.NumberPassword else KeyboardType.Text, p.secret,
    )
    wrong?.let { Label(it, 15 to 17, color = Ink.Bad) }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Action("Cancel", Modifier.weight(1f)) { model.popup = null }
        Action("OK", Modifier.weight(1f), main = true) {
            wrong = p.done(text)
            // Accepting may open another popup; only close this one.
            if (wrong == null && model.popup === p) model.popup = null
        }
    }
}

@Composable
private fun AboutBody(model: AppModel, a: Popup.About) {
    val p = a.programme
    Label(p?.title ?: a.channel.name, 21 to 25, weight = FontWeight.SemiBold)
    if (p != null) Label("${a.channel.name}, ${day.format(Date(p.start))} ${clock(p.start)} to ${clock(p.stop)}", 15 to 17, color = Ink.Muted)
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val text = p?.description.orEmpty().ifBlank { if (p == null) "There's no guide for this program." else "The guide has no description for this program." }
    Label(text, 16 to 19, Modifier.heightIn(max = 360.dp).verticalScroll(scroll))
    // Close keeps the focus, so on a TV its Up and Down scroll the text.
    val arrows = Modifier.onPreviewKeyEvent { e ->
        val way = when (e.key) { Key.DirectionUp -> -1; Key.DirectionDown -> 1; else -> return@onPreviewKeyEvent false }
        if (e.type == KeyEventType.KeyDown) scope.launch { scroll.animateScrollBy(way * 160f) }
        true
    }
    Action("Close", Modifier.fillMaxWidth().then(arrows).autoFocus()) { model.popup = null }
}

/** Android keeps these for itself. */
private val RESERVED = setOf(
    android.view.KeyEvent.KEYCODE_HOME, android.view.KeyEvent.KEYCODE_POWER,
    android.view.KeyEvent.KEYCODE_VOLUME_UP, android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent.KEYCODE_VOLUME_MUTE,
)

/** Waits for a button that isn't on the list yet. */
@Composable
private fun PressBody(model: AppModel, p: Popup.Press) {
    var wrong by remember(p) { mutableStateOf<String?>(null) }
    var down by remember(p) { mutableStateOf(0) }
    Label(p.title, 21 to 25, weight = FontWeight.SemiBold)
    Box(
        Modifier.fillMaxWidth().autoFocus().onPreviewKeyEvent { e ->
            val code = e.nativeKeyEvent.keyCode
            if (e.key == Key.Back || code in RESERVED) return@onPreviewKeyEvent false
            if (e.type == KeyEventType.KeyDown) down = code
            else if (down == code) {
                if (buttonsFor(e) != null || digitOf(e.key) != null) wrong = "${buttonsFor(e)?.first?.label ?: "That"} is already on the list or has a fixed job. Press another."
                else { model.popup = null; p.done(code) }
            }
            true
        }.focusable(),
    ) { Label(wrong ?: "Press the button on your remote. Press Back to cancel.", 16 to 19, color = Ink.Muted) }
}

/** Stays open while the channel moves, with the ones around it for reference. */
@Composable
private fun MoveBody(model: AppModel, title: String, key: String, list: List<Pair<String, String>>, move: (Int) -> Unit) {
    val at = list.indexOfFirst { it.first == key }
    if (at < 0) { model.popup = null; return }
    Label("Move $title", 21 to 25, weight = FontWeight.SemiBold, lines = 1)
    Label("Position ${at + 1} of ${list.size}", 15 to 17, color = Ink.Muted)
    val from = (at - 2).coerceIn(0, (list.size - 5).coerceAtLeast(0))
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
        list.subList(from, minOf(from + 5, list.size)).forEach { x ->
            val me = x.first == key
            Label(x.second, 16 to 18, Modifier.fillMaxWidth().background(if (me) Ink.Raised else Ink.Card, RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 8.dp), if (me) FontWeight.SemiBold else FontWeight.Normal, if (me) Ink.Text else Ink.Muted, 1)
        }
    }
    val moves = listOf("Up" to at - 1, "Down" to at + 1, "Top" to 0, "Bottom" to list.size)
    // Four in a row cut their labels off on a phone.
    moves.chunked(if (LocalIsTv.current) 4 else 2).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            row.forEach { (name, to) -> Action(name, Modifier.weight(1f).then(if (name == "Up") Modifier.autoFocus() else Modifier)) { move(to) } }
        }
    }
    // On a TV the highlight shows where the remote is, so only one button can have it.
    Action("Done", Modifier.fillMaxWidth(), main = !LocalIsTv.current) { model.popup = null }
}

private val day get() = SimpleDateFormat("EEE", Locale.getDefault())

@Composable
private fun ProgramsBody(model: AppModel, p: Popup.Programs) {
    val c = p.channel
    var all by remember(p) { mutableStateOf<List<Programme>?>(null) }
    LaunchedEffect(p) { all = model.allProgrammes(c) }
    Label(c.name, 21 to 25, weight = FontWeight.SemiBold, lines = 1)
    val list = all?.filter { it.stop > model.now || Archive.available(c, it, model.now) }
    when {
        list == null -> Label("Loading programs", 16 to 18, Modifier.autoFocus(), color = Ink.Muted)
        list.isEmpty() -> {
            Label("There's no guide for this channel.", 16 to 18, color = Ink.Muted)
            Action("Close", Modifier.autoFocus()) { model.popup = null }
        }
        else -> {
            val at = list.indexOfFirst { model.now < it.stop }.coerceAtLeast(0)
            val state = rememberLazyListState(maxOf(0, at - 1))
            val placed = remember(p) { mutableStateOf(false) }
            LazyColumn(Modifier.heightIn(max = 500.dp), state, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(list) { i, x ->
                    val live = model.now in x.start until x.stop
                    val past = x.stop <= model.now
                    val recording = Recordings.list.any { it.channelKey == c.key && it.waiting(model.now) && it.start < x.stop && it.stop > x.start }
                    val reminded = model.config.reminders.any { it.channelKey == c.key && it.start == x.start }
                    val hint = when {
                        live && Archive.available(c, x, model.now) -> "Live now. OK plays from the start."
                        live -> "Live now"
                        past -> "Catch-up"
                        recording -> "Set to record"
                        reminded -> "Reminder set"
                        else -> "Record or set a reminder"
                    }
                    Tap(
                        { if (past || live) { model.popup = null; model.playProgramme(c, x) } else model.laterMenu(c, x) },
                        Modifier.fillMaxWidth().heightIn(min = 62.dp).then(if (i == at) Modifier.autoFocus(placed) else Modifier),
                        if (live) Ink.Raised else Ink.Card, align = Alignment.CenterStart,
                    ) {
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 9.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                            Column(Modifier.width(92.dp)) {
                                Label(clock(x.start), 15 to 17, weight = FontWeight.Medium, lines = 1)
                                Label(day.format(Date(x.start)), 13 to 15)
                            }
                            Column(Modifier.weight(1f)) {
                                Label(x.title, 16 to 18, weight = FontWeight.SemiBold, lines = 1)
                                Label(hint, 13 to 15, lines = 1)
                            }
                            if (past) Box { Glyph(R.drawable.ic_catchup, null, 22.dp) }
                        }
                    }
                }
            }
        }
    }
}
