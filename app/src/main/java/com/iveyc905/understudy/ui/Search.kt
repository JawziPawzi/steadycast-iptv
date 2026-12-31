package com.iveyc905.understudy.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.iveyc905.understudy.AppModel
import com.iveyc905.understudy.R
import com.iveyc905.understudy.Screen
import com.iveyc905.understudy.core.Channel
import com.iveyc905.understudy.core.FilmKind
import com.iveyc905.understudy.core.GuideLayout
import com.iveyc905.understudy.core.LocalChannels
import com.iveyc905.understudy.core.TvArea

private val ZIP = Regex("\\d{5}")

/** The result for one ZIP code. [found] is null if there's no such ZIP code. */
class Near(val zip: String, val found: Pair<TvArea, LocalChannels>?) {
    private val place get() = found?.first?.let { a -> listOf(a.city, a.state).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { zip } } ?: zip
    val all get() = found?.second?.let { it.local + it.cable }.orEmpty()
    val group get() = "Near $place"
    val note get() = when {
        found == null -> "$zip isn't a US ZIP code."
        all.isEmpty() -> "None of your channels look like ones from around $place."
        else -> "Around $place. Matched by channel name, so some may be missing."
    }
}

/** The channels near [text] if it's a ZIP code, or null if it isn't or they're still being found. */
@Composable
fun nearZip(model: AppModel, text: String): Near? {
    val zip = text.trim().takeIf { isZip(it) }
    var near by remember { mutableStateOf<Near?>(null) }
    LaunchedEffect(zip, model.shown) { near = zip?.let { Near(it, model.nearZip(it)) } }
    return near?.takeIf { it.zip == zip }
}

fun isZip(text: String) = ZIP.matches(text.trim())

fun LazyListScope.nearChannels(model: AppModel, near: Near, inset: Dp = 0.dp, open: (Channel) -> Unit) {
    val (_, found) = near.found ?: return
    if (near.all.isNotEmpty()) item {
        Row(Modifier.padding(start = inset, bottom = 6.dp)) { Action("Save as a group") { model.saveGroup(near.group, near.all) } }
    }
    channels(model, "Local stations", found.local, "near|", inset, open)
    channels(model, "On most cable plans", found.cable, "near|", inset, open)
}

private fun LazyListScope.channels(model: AppModel, title: String?, list: List<Channel>, prefix: String, inset: Dp = 0.dp, open: (Channel) -> Unit) {
    if (list.isEmpty()) return
    if (title != null) item { Label("$title (${list.size})", 16 to 20, Modifier.padding(start = inset, top = 14.dp, bottom = 6.dp), FontWeight.SemiBold) }
    items(list, key = { prefix + it.key }) { c ->
        LoadEpg(model, c)
        PhoneRow(model, c, c.key == model.player.channel?.key) { open(c) }
    }
}

@Composable
fun SearchScreen(model: AppModel) {
    var text by remember { mutableStateOf("") }
    val q = text.trim()
    val list = remember(q, model.shown, model.now / 60_000) {
        if (q.isEmpty()) emptyList()
        else model.shown.filter { c ->
            c.name.contains(q, true) || model.epg[c.key]?.let { GuideLayout.current(it, model.now) }?.title?.contains(q, true) == true
        }.take(200)
    }
    LaunchedEffect(Unit) { FilmKind.entries.forEach { model.library.open(it) } }
    val films = remember(q, model.library.items(FilmKind.MOVIE), model.library.items(FilmKind.SERIES), model.config, model.unlocked) {
        if (q.isEmpty()) emptyList() else FilmKind.entries.flatMap { k -> model.allowedFilms(k).filter { it.title.contains(q, true) }.take(60) }
    }
    val near = nearZip(model, q)
    val play = { c: Channel -> model.play(c) { model.screen = Screen.PLAYER } }
    val count = list.size + films.size
    Column(Modifier.fillMaxSize().padding(start = 40.dp, end = 48.dp, top = 36.dp), Arrangement.spacedBy(14.dp)) {
        Label("Search", 32 to 40, weight = FontWeight.SemiBold)
        Field(text, { text = it }, "Channel, program, movie, series or ZIP code", Modifier.fillMaxWidth().autoFocus())
        Label(
            when {
                q.isEmpty() -> "Finds channels, movies and series by name, and programs on now for channels whose guide has loaded. A US ZIP code finds the channels you'd get there with an antenna or cable."
                near != null && (count == 0 || near.all.isNotEmpty()) -> near.note
                isZip(q) && near == null -> "Looking for channels near $q."
                count == 0 -> if (FilmKind.entries.any { model.library.loading(it) }) "Still loading movies and series." else "Nothing matches that."
                else -> if (count == 1) "1 match" else "$count matches"
            }, 15 to 18, color = Ink.Muted,
        )
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 28.dp)) {
            if (near != null) nearChannels(model, near, open = play)
            channels(model, if (near?.all?.isNotEmpty() == true) "Other matches" else null, list, "found|", open = play)
            items(films, key = { it.key }) { f ->
                Tap({ model.showDetails(f) }, Modifier.fillMaxWidth().heightIn(min = 64.dp), Ink.Ground, align = Alignment.CenterStart) {
                    Row(Modifier.padding(12.dp, 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                        Glyph(if (f.kind == FilmKind.MOVIE) R.drawable.ic_movie else R.drawable.ic_series, null)
                        Column(Modifier.weight(1f)) {
                            Label(f.title, 17 to 19, weight = FontWeight.SemiBold, lines = 1)
                            Label(listOf(f.kind.label, f.category).filter { it.isNotBlank() }.joinToString(", "), 14 to 16, lines = 1)
                        }
                    }
                }
            }
        }
    }
}
