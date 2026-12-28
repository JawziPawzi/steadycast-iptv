package com.iveyc905.understudy.ui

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
import com.iveyc905.understudy.Screen
import com.iveyc905.understudy.core.Channel
import com.iveyc905.understudy.core.GuideCell
import com.iveyc905.understudy.core.GuideLayout
import com.iveyc905.understudy.core.Programme
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay

private const val WINDOW = 2 * 3_600_000L

fun clock(t: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(t))
fun minutesLeft(p: Programme, now: Long) = "${((p.stop - now + 59_999) / 60_000).coerceAtLeast(0)} min left"

@Composable
private fun LoadEpg(model: AppModel, c: Channel) = LaunchedEffect(c.key, model.guideVersion, model.now / 600_000) {
    delay(250) // Skip rows that are only scrolling past.
    model.ensureEpg(c)
}

@Composable
private fun emptyMessage(model: AppModel) = when {
    model.loading > 0 -> "Loading channels"
    model.query.isNotBlank() -> "No channels match that search."
    model.shown.isEmpty() && model.channels.isNotEmpty() && !model.favoritesOnly -> "All groups are hidden. Choose Groups to show some."
    model.favoritesOnly -> "No favorites yet. Play a channel, then choose Add favorite."
    else -> model.problem ?: "This server has no live channels."
}

@Composable
private fun Filters(model: AppModel) {
    val from = if (model.favoritesOnly) model.channels else model.shown
    val categories = remember(from) { from.map { it.category }.filter { it.isNotBlank() }.distinct() }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Chip("All", model.category == null) { model.category = null } }
        items(categories) { c -> Chip(c, model.category == c) { model.category = c } }
    }
}

@Composable
private fun Chip(text: String, on: Boolean, click: () -> Unit) =
    Tap(click, Modifier.height(44.dp), if (on) Ink.Text else Ink.Card, if (on) Ink.OnFocus else Ink.Text, RoundedCornerShape(22.dp)) {
        Label(text, 15 to 17, Modifier.padding(horizontal = 16.dp), FontWeight.Medium, lines = 1)
    }

@Composable
private fun Search(model: AppModel, modifier: Modifier = Modifier) =
    Field(model.query, { model.query = it }, "Search channels", modifier)

@Composable
private fun GroupsButton(model: AppModel) =
    Tap({ model.screen = Screen.GROUPS }, Modifier.height(48.dp), Ink.Raised) {
        Label("Groups", 15 to 17, Modifier.padding(horizontal = 16.dp), FontWeight.SemiBold, lines = 1)
    }

@Composable
private fun FavoriteButton(model: AppModel, c: Channel) {
    val on = c.key in model.config.favorites
    Tap({ model.toggleFavorite(c) }, Modifier.height(48.dp), Ink.Raised) {
        Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Glyph(if (on) R.drawable.ic_star_filled else R.drawable.ic_star, null, 20.dp)
            Label(if (on) "Remove favorite" else "Add favorite", 15 to 17, weight = FontWeight.Medium)
        }
    }
}

// TV

@Composable
fun TvLive(model: AppModel) {
    val list = model.visibleChannels()
    var offset by remember { mutableIntStateOf(0) }
    val placed = remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf<Pair<Channel, Programme?>?>(null) }
    val start = GuideLayout.windowStart(model.now, offset)
    val playing = model.player.channel
    Column(Modifier.fillMaxSize().padding(start = 32.dp, end = 48.dp, top = 32.dp), Arrangement.spacedBy(14.dp)) {
        Row(Modifier.height(226.dp), Arrangement.spacedBy(32.dp)) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                val c = focused?.first ?: playing
                val p = focused?.second ?: c?.let { ch -> model.epg[ch.key]?.let { GuideLayout.current(it, model.now) } }
                (model.player.notice ?: model.problem)?.let { NoticeBar(it) }
                Label(p?.title ?: c?.name ?: "Live TV", 22 to 38, weight = FontWeight.SemiBold, lines = 1)
                if (c != null && p != null) {
                    val left = if (model.now in p.start until p.stop) ", ${minutesLeft(p, model.now)}" else ""
                    Label("${c.name}, ${clock(p.start)} to ${clock(p.stop)}$left", 15 to 19, color = Ink.Muted, lines = 1)
                    if (p.description.isNotBlank()) Label(p.description, 15 to 18, lines = 2)
                }
                if (playing != null) FavoriteButton(model, playing)
            }
            if (playing != null) VideoSurface(model.player, Modifier.width(402.dp).fillMaxHeight().clip(RoundedCornerShape(14.dp)))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Search(model, Modifier.width(260.dp))
            GroupsButton(model)
            Box(Modifier.weight(1f)) { Filters(model) }
        }
        Row(Modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.width(210.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Label(clock(model.now), 15 to 17, weight = FontWeight.SemiBold)
                Tap({ if (offset > 0) offset -= 2 }, Modifier.size(40.dp), Ink.Card) { Label("\u2039", 18 to 22) }
                Tap({ if (offset < 44) offset += 2 }, Modifier.size(40.dp), Ink.Card) { Label("\u203A", 18 to 22) }
            }
            repeat(4) { i -> Label(clock(start + i * GuideLayout.HALF_HOUR), 15 to 17, Modifier.weight(1f), color = Ink.Muted) }
        }
        if (list.isEmpty()) Label(emptyMessage(model), 16 to 20, color = Ink.Muted)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
            itemsIndexed(list, key = { _, c -> c.key }) { index, c ->
                LoadEpg(model, c)
                Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.width(210.dp).padding(end = 8.dp), Arrangement.spacedBy(12.dp)) {
                        Label(c.number.toString(), 15 to 17, Modifier.width(44.dp), color = Ink.Muted, lines = 1)
                        Label(c.name, 15 to 17, weight = FontWeight.Medium, lines = 1)
                    }
                    GuideLayout.row(model.epg[c.key].orEmpty(), start, start + WINDOW).forEachIndexed { i, cell ->
                        GuideBlock(
                            cell, c, model,
                            Modifier.weight((cell.stop - cell.start).toFloat()).fillMaxHeight().padding(end = 6.dp)
                                .then(if (index == 0 && i == 0) Modifier.autoFocus(placed) else Modifier),
                        ) { focused = c to cell.programme }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuideBlock(cell: GuideCell, c: Channel, model: AppModel, modifier: Modifier, onFocus: () -> Unit) {
    val live = model.now in cell.start until cell.stop
    Tap(
        // First press previews the channel, second press goes full screen.
        { if (model.player.channel?.key == c.key) model.screen = Screen.PLAYER else model.play(c) },
        modifier, if (live) Ink.Raised else Ink.Card, if (live) Ink.Text else Ink.Muted,
        RoundedCornerShape(10.dp), Alignment.CenterStart, "Play ${c.name}", onFocus,
    ) { Label(cell.programme?.title ?: "No guide", 15 to 17, Modifier.padding(horizontal = 14.dp), FontWeight.Medium, lines = 1) }
}

// Phone

@Composable
fun PhoneLive(model: AppModel) {
    val list = model.visibleChannels()
    val playing = model.player.channel
    Column(Modifier.fillMaxSize()) {
        if (playing != null) {
            VideoSurface(model.player, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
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
                Search(model, Modifier.weight(1f))
                GroupsButton(model)
            }
            Filters(model)
        }
        if (list.isEmpty()) Label(emptyMessage(model), modifier = Modifier.padding(20.dp), color = Ink.Muted)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) {
            items(list, key = { it.key }) { c ->
                LoadEpg(model, c)
                PhoneRow(model, c, c.key == playing?.key)
            }
        }
    }
}

@Composable
private fun PhoneRow(model: AppModel, c: Channel, on: Boolean) {
    val guide = model.epg[c.key].orEmpty()
    val now = GuideLayout.current(guide, model.now)
    val next = GuideLayout.next(guide, model.now)
    Tap({ model.play(c) }, Modifier.fillMaxWidth().heightIn(min = 76.dp), if (on) Ink.Card else Ink.Ground, align = Alignment.CenterStart) {
        Row(Modifier.padding(12.dp, 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Label(c.number.toString(), 15 to 15, Modifier.width(44.dp), color = Ink.Muted, lines = 1)
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Label(now?.title ?: c.name, 17 to 17, weight = FontWeight.SemiBold, lines = 1)
                if (now != null) {
                    Label(c.name + (next?.let { ". Next: ${it.title}" } ?: ""), 14 to 14, color = Ink.Muted, lines = 1)
                    val part = ((model.now - now.start).toFloat() / (now.stop - now.start)).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth().height(3.dp).background(Ink.Raised, RoundedCornerShape(2.dp))) {
                        Box(Modifier.fillMaxWidth(part).height(3.dp).background(Ink.Muted, RoundedCornerShape(2.dp)))
                    }
                }
            }
        }
    }
}
