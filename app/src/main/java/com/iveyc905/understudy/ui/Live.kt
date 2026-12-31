package com.iveyc905.understudy.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GeoSize
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import coil.compose.AsyncImage
import com.iveyc905.understudy.core.Groups
import com.iveyc905.understudy.core.Size
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.iveyc905.understudy.AppModel
import com.iveyc905.understudy.R
import com.iveyc905.understudy.Recordings
import com.iveyc905.understudy.Screen
import com.iveyc905.understudy.core.Channel
import com.iveyc905.understudy.core.GuideCell
import com.iveyc905.understudy.core.GuideLayout
import com.iveyc905.understudy.core.Programme
import com.iveyc905.understudy.core.RecordingState
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

/** Set from the clock setting. Null follows the device. */
var clockPattern: String? by mutableStateOf(null)

fun clock(t: Long): String =
    (clockPattern?.let { SimpleDateFormat(it, Locale.getDefault()) } ?: DateFormat.getTimeInstance(DateFormat.SHORT)).format(Date(t))
fun minutesLeft(p: Programme, now: Long) = "${((p.stop - now + 59_999) / 60_000).coerceAtLeast(0)} min left"

@Composable
fun LoadEpg(model: AppModel, c: Channel) = LaunchedEffect(c.key, model.guideVersion, model.now / 600_000) {
    delay(250) // Skip rows that are only scrolling past.
    model.ensureEpg(c)
}

@Composable
private fun emptyMessage(model: AppModel) = when {
    model.loading > 0 -> "Loading channels"
    model.query.isNotBlank() -> "No channels match that search."
    model.shown.isEmpty() && model.channels.isNotEmpty() && !model.favoritesOnly -> "All groups are hidden. Choose Groups to show some."
    model.favoritesOnly -> "No favorites yet. Hold a channel, then choose Add to favorites."
    model.recentOnly -> "Channels you watch will appear here."
    model.customGroup != null -> "This group is empty. Hold a channel, then choose Add to a group."
    else -> model.problem ?: "This server has no live channels."
}

@Composable
private fun Filters(model: AppModel) {
    val categories = remember(model.shown) { model.shown.map { it.category }.filter { it.isNotBlank() }.distinct() }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Chip("All", model.category == null && !model.favoritesOnly && !model.recentOnly && model.customGroup == null) { model.show() } }
        item { Chip("Favorites", model.favoritesOnly) { model.show(favorites = true) } }
        item { Chip("Recent", model.recentOnly) { model.show(recent = true) } }
        items(model.config.customGroups) { g -> Chip(g.name, model.customGroup == g.id, { model.customGroupMenu(g) }) { model.show(custom = g.id) } }
        items(categories) { c -> Chip(c, model.category == c) { model.show(group = c) } }
    }
}

/** Switches the guide to one list of channels. */
private fun AppModel.show(favorites: Boolean = false, recent: Boolean = false, custom: String? = null, group: String? = null) {
    favoritesOnly = favorites
    recentOnly = recent
    customGroup = custom
    category = group
}

@Composable
fun Chip(text: String, on: Boolean, hold: (() -> Unit)? = null, click: () -> Unit) =
    Tap(click, Modifier.height(44.dp), if (on) Ink.Text else Ink.Card, if (on) Ink.OnFocus else Ink.Text, RoundedCornerShape(22.dp), onHold = hold) {
        Label(text, 15 to 17, Modifier.padding(horizontal = 16.dp), FontWeight.Medium, lines = 1)
    }

@Composable
private fun SearchField(model: AppModel, modifier: Modifier = Modifier) =
    Field(model.query, { model.query = it }, "Channel or ZIP code", modifier)

@Composable
private fun GroupsButton(model: AppModel) =
    Tap({ model.screen = Screen.GROUPS }, Modifier.height(48.dp), Ink.Raised) {
        Label("Groups", 15 to 17, Modifier.padding(horizontal = 16.dp), FontWeight.SemiBold, lines = 1)
    }

/** A channel's logo, or nothing if logos are off or it has none. */
@Composable
fun Logo(model: AppModel, c: Channel, size: Dp) {
    if (!model.settings.showLogos) return
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        if (c.logo.isNotBlank()) AsyncImage(c.logo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}

// TV

private val NAMES = 280.dp

@Composable
fun TvLive(model: AppModel) {
    val s = model.settings
    val list = model.visibleChannels()
    val window = s.guideHours * 3_600_000L
    val rowHeight = when (s.rowSize) { Size.SMALL -> 46.dp; Size.MEDIUM -> 56.dp; Size.LARGE -> 72.dp }
    var offset by remember { mutableIntStateOf(0) }
    val placed = remember { mutableStateOf(false) }
    var target by remember { mutableStateOf(model.player.channel?.key) }
    var focused by remember { mutableStateOf<Pair<Channel, Programme?>?>(null) }
    val start = GuideLayout.windowStart(model.now, offset)
    val state = rememberLazyListState((list.indexOfFirst { it.key == target } - 2).coerceAtLeast(0))
    val closeGroups = { placed.value = false; model.groupsOpen = false }

    // A different group starts at its first channel.
    val view = listOf(model.category, model.favoritesOnly, model.recentOnly, model.customGroup)
    var lastView by remember { mutableStateOf(view) }
    LaunchedEffect(view) {
        if (view != lastView) { lastView = view; target = null; focused = null; state.scrollToItem(0); placed.value = false }
    }
    val goal = list.firstOrNull { it.key == target }?.key ?: list.firstOrNull()?.key

    Row(Modifier.fillMaxSize()) {
        if (model.groupsOpen) GroupColumn(model, closeGroups)
        Column(Modifier.weight(1f).padding(start = 28.dp, end = 40.dp, top = 28.dp), Arrangement.spacedBy(12.dp)) {
            GuideHeader(model, focused)
            Row(Modifier.height(32.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.width(NAMES), Arrangement.spacedBy(12.dp)) {
                    Label(clock(model.now), 15 to 18, weight = FontWeight.SemiBold)
                    Label(viewName(model), 15 to 18, color = Ink.Muted, lines = 1)
                }
                repeat(s.guideHours * 2) { i ->
                    Label(clock(start + i * GuideLayout.HALF_HOUR), 15 to 16, Modifier.weight(1f), color = Ink.Muted, lines = 1)
                }
            }
            if (list.isEmpty()) {
                Label(emptyMessage(model), 16 to 20, color = Ink.Muted)
                if (!model.groupsOpen) Action("Choose a group", Modifier.autoFocus()) { model.groupsOpen = true }
            }
            val line = Ink.Focus
            LazyColumn(
                Modifier.weight(1f).drawWithContent {
                    drawContent()
                    if (offset == 0 && list.isNotEmpty()) {
                        val left = NAMES.toPx()
                        val x = left + (size.width - left) * (model.now - start) / window
                        drawRect(line, Offset(x, 0f), GeoSize(2.dp.toPx(), size.height), alpha = 0.7f)
                    }
                },
                state, verticalArrangement = Arrangement.spacedBy(5.dp), contentPadding = PaddingValues(bottom = 28.dp),
            ) {
                items(list, key = { it.key }) { c ->
                    LoadEpg(model, c)
                    Row(Modifier.fillMaxWidth().height(rowHeight), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.width(NAMES).padding(end = 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                            if (s.showNumbers) Label(c.number.toString(), 15 to 16, Modifier.width(46.dp), color = Ink.Muted, lines = 1)
                            Logo(model, c, rowHeight - 14.dp)
                            Label(c.name, 15 to 17, Modifier.weight(1f), FontWeight.Medium, if (c.key == model.player.channel?.key) Ink.Focus else Ink.Text, if (s.rowSize == Size.LARGE) 2 else 1)
                            if (model.isLocked(c)) Glyph(R.drawable.ic_lock, "Locked", 18.dp)
                            if (c.catchupDays > 0) Glyph(R.drawable.ic_catchup, "Has catch-up", 18.dp)
                        }
                        val cells = GuideLayout.row(model.epg[c.key].orEmpty(), start, start + window)
                        cells.forEachIndexed { i, cell ->
                            GuideBlock(
                                cell, c, model,
                                Modifier.weight((cell.stop - cell.start).toFloat()).fillMaxHeight().padding(end = 5.dp)
                                    .onPreviewKeyEvent { e ->
                                        val down = e.type == KeyEventType.KeyDown
                                        when {
                                            e.key == Key.DirectionLeft && i == 0 -> {
                                                if (down) { if (offset > 0) offset-- else if (e.nativeKeyEvent.repeatCount == 0) model.groupsOpen = true }
                                                true
                                            }
                                            e.key == Key.DirectionRight && i == cells.lastIndex -> { if (down && offset < 72) offset++; true }
                                            else -> false
                                        }
                                    }
                                    .then(if (c.key == goal && i == 0) Modifier.autoFocus(placed) else Modifier),
                            ) { focused = c to cell.programme; target = c.key }
                        }
                    }
                }
            }
        }
    }
}

private fun viewName(model: AppModel) = when {
    model.recentOnly -> "Recent"
    model.favoritesOnly -> "Favorites"
    model.customGroup != null -> model.config.customGroups.firstOrNull { it.id == model.customGroup }?.name.orEmpty()
    else -> model.category ?: "All channels"
}

@Composable
private fun GuideHeader(model: AppModel, focused: Pair<Channel, Programme?>?) {
    val playing = model.player.channel
    val preview = model.settings.showPreview && playing != null
    Row(Modifier.height(if (preview) 190.dp else 120.dp), Arrangement.spacedBy(28.dp)) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
            val c = focused?.first ?: playing
            val p = focused?.second ?: c?.let { ch -> model.epg[ch.key]?.let { GuideLayout.current(it, model.now) } }
            (model.player.notice ?: model.problem)?.let { NoticeBar(it) }
            Label(p?.title ?: c?.name ?: "TV guide", 22 to 32, weight = FontWeight.SemiBold, lines = 1)
            if (c != null && p != null) {
                val left = if (model.now in p.start until p.stop) ", ${minutesLeft(p, model.now)}" else ""
                Label("${c.name}, ${clock(p.start)} to ${clock(p.stop)}$left", 15 to 18, color = Ink.Muted, lines = 1)
                if (p.description.isNotBlank()) Label(p.description, 15 to 17, lines = if (preview) 3 else 1)
            }
        }
        if (preview) VideoSurface(model, Modifier.width(338.dp).fillMaxHeight().clip(RoundedCornerShape(12.dp)))
    }
}

@Composable
private fun GroupColumn(model: AppModel, close: () -> Unit) {
    BackHandler(onBack = close)
    val groups = remember(model.shown) { Groups.of(model.shown).filter { it.name.isNotBlank() }.distinctBy { it.name } }
    val placed = remember { mutableStateOf(false) }
    val mine = model.config.customGroups
    val at = when {
        model.recentOnly -> 2
        model.favoritesOnly -> 1
        model.customGroup != null -> mine.indexOfFirst { it.id == model.customGroup } + 3
        model.category == null -> 0
        else -> groups.indexOfFirst { it.name == model.category } + 3 + mine.size
    }
    fun show(favorites: Boolean = false, recent: Boolean = false, custom: String? = null, group: String? = null) {
        model.show(favorites, recent, custom, group)
        close()
    }
    LazyColumn(
        Modifier.width(290.dp).fillMaxHeight().background(Ink.Bar).padding(horizontal = 12.dp)
            .onPreviewKeyEvent { e ->
                if (e.key != Key.DirectionRight) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown) close()
                true
            },
        rememberLazyListState((at - 3).coerceAtLeast(0)), PaddingValues(vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        fun focusAt(i: Int): @Composable () -> Modifier = { if (i == at) Modifier.autoFocus(placed) else Modifier }
        item { GroupRow("All channels", model.shown.size, at == 0, focusAt(0)()) { show() } }
        item { GroupRow("Favorites", model.config.favorites.size, at == 1, focusAt(1)()) { show(favorites = true) } }
        item { GroupRow("Recent", model.config.history.size, at == 2, focusAt(2)()) { show(recent = true) } }
        itemsIndexed(mine, key = { _, g -> g.id }) { i, g ->
            GroupRow(g.name, g.channels.size, at == i + 3, focusAt(i + 3)(), hold = { model.customGroupMenu(g) }) { show(custom = g.id) }
        }
        itemsIndexed(groups, key = { _, g -> g.key }) { n, g ->
            val i = n + mine.size
            GroupRow(g.name, g.count, at == i + 3, focusAt(i + 3)(), g.key in model.config.lockedGroups, { model.groupMenu(g.key, g.name) }) { show(group = g.name) }
        }
        item { GroupRow("New group", null, false, Modifier) { model.newGroup() } }
        item { GroupRow("Manage groups", null, false, Modifier) { model.groupsOpen = false; model.screen = Screen.GROUPS } }
    }
}

@Composable
private fun GroupRow(
    name: String, count: Int?, on: Boolean, modifier: Modifier, locked: Boolean = false, hold: (() -> Unit)? = null, click: () -> Unit,
) = Tap(click, modifier.fillMaxWidth().height(50.dp), if (on) Ink.Raised else Ink.Bar, align = Alignment.CenterStart, shape = RoundedCornerShape(10.dp), onHold = hold) {
    Row(Modifier.padding(horizontal = 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Label(name, 16 to 18, Modifier.weight(1f), if (on) FontWeight.SemiBold else FontWeight.Medium, lines = 1)
        if (locked) Glyph(R.drawable.ic_lock, "Locked", 16.dp)
        if (count != null) Label(count.toString(), 14 to 15)
    }
}

@Composable
private fun GuideBlock(cell: GuideCell, c: Channel, model: AppModel, modifier: Modifier, onFocus: () -> Unit) {
    val p = cell.programme
    val live = model.now in cell.start until cell.stop
    Tap(
        { if (p != null && p.start > model.now) model.channelMenu(c, p) else model.open(c) },
        modifier, if (live) Ink.Raised else Ink.Card, if (live) Ink.Text else Ink.Muted,
        RoundedCornerShape(8.dp), Alignment.CenterStart, "Play ${c.name}", onFocus, { model.channelMenu(c, p) },
    ) {
        val recording = Recordings.list.any { it.channelKey == c.key && it.start < cell.stop && it.stop > cell.start && (it.state == RecordingState.RECORDING || it.waiting(model.now)) }
        Row(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (recording) Glyph(R.drawable.ic_record, "Set to record", 18.dp)
            Label(p?.title ?: "No guide", 15 to 17, weight = FontWeight.Medium, lines = 1)
        }
    }
}

// Phone

@Composable
fun PhoneLive(model: AppModel) {
    val list = model.visibleChannels()
    val playing = model.player.channel
    Column(Modifier.fillMaxSize()) {
        if (playing != null) {
            VideoSurface(model, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
            val p = model.epg[playing.key]?.let { GuideLayout.current(it, model.now) }
            Row(Modifier.padding(20.dp, 14.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Label(p?.title ?: playing.name, 20 to 20, weight = FontWeight.SemiBold, lines = 1)
                    Label(if (p != null) "${playing.name}, ${minutesLeft(p, model.now)}" else "Live", 15 to 15, color = Ink.Muted, lines = 1)
                }
                Tap({ model.toggleFavorite(playing) }, Modifier.size(48.dp), Ink.Raised) {
                    val on = playing.key in model.config.favorites
                    Glyph(if (on) R.drawable.ic_star_filled else R.drawable.ic_star, if (on) "Remove favorite" else "Add favorite")
                }
                Tap({ model.screen = Screen.PLAYER }, Modifier.size(48.dp), Ink.Raised) { Glyph(R.drawable.ic_full, "Full screen") }
                PlayButton(model.player)
            }
        }
        (model.player.notice ?: model.problem)?.let { NoticeBar(it, Modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp).fillMaxWidth()) }
        Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                SearchField(model, Modifier.weight(1f))
                GroupsButton(model)
            }
            Filters(model)
        }
        val near = nearZip(model, model.query)
        when {
            near != null && (list.isEmpty() || near.all.isNotEmpty()) -> Label(near.note, modifier = Modifier.padding(20.dp, 10.dp), color = Ink.Muted)
            list.isEmpty() -> Label(emptyMessage(model), modifier = Modifier.padding(20.dp), color = Ink.Muted)
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) {
            if (near != null) nearChannels(model, near, 12.dp) { if (model.settings.externalPlayer) model.playOutside(it) else model.play(it) }
            items(list, key = { it.key }) { c ->
                LoadEpg(model, c)
                PhoneRow(model, c, c.key == playing?.key)
            }
        }
    }
}

@Composable
fun PhoneRow(model: AppModel, c: Channel, on: Boolean, modifier: Modifier = Modifier, open: () -> Unit = { model.play(c) }) {
    val guide = model.epg[c.key].orEmpty()
    val now = GuideLayout.current(guide, model.now)
    val next = GuideLayout.next(guide, model.now)
    Tap({ if (model.settings.externalPlayer) model.playOutside(c) else open() }, modifier.fillMaxWidth().heightIn(min = 76.dp), if (on) Ink.Card else Ink.Ground, align = Alignment.CenterStart, onHold = { model.channelMenu(c, now) }) {
        Row(Modifier.padding(12.dp, 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            if (model.settings.showNumbers) Label(c.number.toString(), 15 to 17, Modifier.width(48.dp), color = LocalContentColor.current.copy(alpha = 0.75f), lines = 1)
            Logo(model, c, 40.dp)
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Label(now?.title ?: c.name, 17 to 19, weight = FontWeight.SemiBold, lines = 1)
                if (now != null) {
                    Label(c.name + (next?.let { ". Next: ${it.title}" } ?: ""), 14 to 16, lines = 1)
                    val part = ((model.now - now.start).toFloat() / (now.stop - now.start)).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth().height(3.dp).background(Ink.Raised, RoundedCornerShape(2.dp))) {
                        Box(Modifier.fillMaxWidth(part).height(3.dp).background(Ink.Muted, RoundedCornerShape(2.dp)))
                    }
                }
            }
        }
    }
}
