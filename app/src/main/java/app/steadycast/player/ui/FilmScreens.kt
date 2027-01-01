package app.steadycast.player.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.focusGroup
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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import app.steadycast.player.AppModel
import app.steadycast.player.Library
import app.steadycast.player.Popup
import app.steadycast.player.Popup.Option
import app.steadycast.player.R
import app.steadycast.player.core.Episode
import app.steadycast.player.core.Film
import app.steadycast.player.core.FilmItem
import app.steadycast.player.core.FilmKind
import app.steadycast.player.core.FilmSort
import app.steadycast.player.core.Films
import app.steadycast.player.core.Progress
import app.steadycast.player.core.Showcase
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What someone may see: nothing from hidden groups, and nothing from locked ones until the PIN is entered. */
fun AppModel.allowedFilms(kind: FilmKind): List<FilmItem> {
    val off = if (config.pin.isEmpty() || unlocked) config.hiddenGroups else config.hiddenGroups + config.lockedGroups
    return library.items(kind).let { all -> if (off.isEmpty()) all else all.filter { it.groupKey !in off } }
}

/** The newest progress on a film, or on any episode of a series. */
private fun latest(progress: Map<String, Progress>): Map<String, Progress> {
    val out = HashMap<String, Progress>()
    for ((k, p) in progress) {
        // "source|series|title|1x2" belongs to "source|series|title".
        val key = if (k.contains("|series|")) k.substringBeforeLast('|') else k
        if ((out[key]?.at ?: -1) < p.at) out[key] = p
    }
    return out
}

@Composable
fun FilmsScreen(model: AppModel, kind: FilmKind) {
    val tv = LocalIsTv.current
    val library = model.library
    val view = library.views.getValue(kind)
    LaunchedEffect(kind, model.config.sources) { library.open(kind) }
    val c = model.config
    val all = remember(library.items(kind), c.hiddenGroups, c.lockedGroups, c.pin, model.unlocked) { model.allowedFilms(kind) }
    val seen = remember(c.progress) { latest(c.progress) }
    val groups = remember(library.items(kind), c.hiddenGroups, c.groupOrders) { model.inGroupOrder(kind.name, library.items(kind).filter { it.groupKey !in c.hiddenGroups && it.category.isNotBlank() }.distinctBy { it.groupKey }) { it.category } }
    val list = remember(all, view.group, view.query, c.settings.filmSort, c.favoriteFilms, if (view.group == Library.WATCHING) seen else null) {
        val from = when (view.group) {
            null, Library.HOME -> all
            Library.FAVORITES -> all.filter { it.key in c.favoriteFilms }
            Library.WATCHING -> all.filter { f -> seen[f.key]?.let { kind == FilmKind.SERIES || it.started } == true }.sortedByDescending { seen.getValue(it.key).at }
            else -> all.filter { it.category == view.group }
        }
        val q = view.query.trim()
        val found = if (q.isEmpty()) from else from.filter { it.title.contains(q, true) }
        if (view.group == Library.WATCHING) found else Films.sort(found, c.settings.filmSort)
    }
    val home = view.group == Library.HOME && view.query.isBlank()
    fun pick(group: String?) { view.last = null; view.group = group }
    fun open(f: FilmItem) = if (model.isLocked(f)) model.withPin { pick(f.category) } else pick(f.category)

    if (tv) Row(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.width(270.dp).fillMaxHeight().background(Ink.Bar).padding(horizontal = 12.dp), contentPadding = PaddingValues(vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item { Shelf("For you", view.group == Library.HOME) { pick(Library.HOME) } }
            item { Shelf("All ${kind.label.lowercase()}", view.group == null) { pick(null) } }
            item { Shelf("Continue watching", view.group == Library.WATCHING) { pick(Library.WATCHING) } }
            item { Shelf("Favorites", view.group == Library.FAVORITES) { pick(Library.FAVORITES) } }
            items(groups, key = { it.groupKey }) { f ->
                Shelf(model.groupName(f.category), view.group == f.category, f.groupKey in c.lockedGroups, { model.filmGroupMenu(f) }) { open(f) }
            }
            hiddenShelf(model, kind)
        }
        Column(Modifier.weight(1f).padding(start = 28.dp, end = 40.dp, top = 28.dp), Arrangement.spacedBy(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Field(view.query, { view.query = it }, "Search ${kind.label.lowercase()}", Modifier.weight(1f))
                if (!home) Action(c.settings.filmSort.label) { model.filmSortMenu() }
            }
            if (home) ForYou(model, kind, all, seen, view, ::open) else Posters(model, kind, list, seen, view)
        }
    } else Column(Modifier.fillMaxSize().padding(top = 20.dp), Arrangement.spacedBy(12.dp)) {
        Row(Modifier.padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Field(view.query, { view.query = it }, "Search ${kind.label.lowercase()}", Modifier.weight(1f))
            if (!home) Action("Sort") { model.filmSortMenu() }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Chip("For you", view.group == Library.HOME) { pick(Library.HOME) } }
            item { Chip("All", view.group == null) { pick(null) } }
            item { Chip("Continue watching", view.group == Library.WATCHING) { pick(Library.WATCHING) } }
            item { Chip("Favorites", view.group == Library.FAVORITES) { pick(Library.FAVORITES) } }
            items(groups, key = { it.groupKey }) { f -> Chip(model.groupName(f.category), view.group == f.category, { model.filmGroupMenu(f) }) { open(f) } }
            hiddenShelf(model, kind)
        }
        if (home) ForYou(model, kind, all, seen, view, ::open) else Posters(model, kind, list, seen, view)
    }
}

/** Rows of suggestions, like a streaming service. On a TV, the title the remote is on is described above them. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ForYou(model: AppModel, kind: FilmKind, all: List<FilmItem>, seen: Map<String, Progress>, view: Library.View, more: (FilmItem) -> Unit) {
    val tv = LocalIsTv.current
    val c = model.config
    val allowed = listOf(c.hiddenGroups, c.lockedGroups, c.pin, model.unlocked)
    LaunchedEffect(all, seen, c.favoriteFilms) {
        val made = withContext(Dispatchers.Default) { Showcase.rows(all, seen, c.favoriteFilms, Locale.getDefault().language, System.currentTimeMillis()) }
        view.rowsFor = allowed
        view.rows = made
    }
    val rows = view.rows?.takeIf { view.rowsFor == allowed }
    // Loading, trouble and an empty library look the same here as in the full list.
    if (rows.isNullOrEmpty()) return Posters(model, kind, emptyList(), seen, view)
    val problem = model.library.problem(kind)
    if (problem != null) Row(Modifier.padding(horizontal = if (tv) 0.dp else 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        NoticeBar(problem)
        Action("Try again") { model.library.open(kind) }
    }

    val start = remember { rows.indexOfFirst { it.id == view.row }.coerceAtLeast(0) }
    val state = rememberLazyListState(start)
    val placed = remember { mutableStateOf(false) }
    var on by remember { mutableStateOf<FilmItem?>(null) }
    var line by remember { mutableIntStateOf(start) }
    var moves by remember { mutableIntStateOf(0) }
    if (tv) {
        // Keeps the row's name in view, which scrolling only as far as the posters would cut off.
        // Every move asks again, because moving along the row stops a scroll that's still going.
        LaunchedEffect(line, moves) { state.animateScrollToItem(line.coerceIn(rows.indices)) }
        LaunchedEffect(on?.key) {
            delay(700) // Skip what the remote is only passing.
            on?.let { model.library.loadDetails(it) }
        }
        About(model, on ?: rows[start].items[0])
    }
    val side = if (tv) 0.dp else 20.dp
    LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(if (tv) 16.dp else 20.dp)) {
        itemsIndexed(rows, key = { _, r -> r.id }) { n, r ->
            val spot = (view.spots[r.id] ?: 0).coerceIn(0, r.items.size)
            val along = rememberLazyListState((spot - 1).coerceAtLeast(0))
            val back = remember { FocusRequester() }
            // Up and Down return to where this row was left.
            val enter: (FocusDirection) -> FocusRequester = { way ->
                if ((way == FocusDirection.Up || way == FocusDirection.Down) && along.layoutInfo.visibleItemsInfo.any { it.index == spot }) back else FocusRequester.Default
            }
            fun here(i: Int, f: FilmItem?) { view.spots[r.id] = i; view.row = r.id; line = n; moves++; if (f != null) on = f }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(if (r.group != null) model.groupName(r.title) else r.title, 18 to 21, Modifier.padding(horizontal = side), FontWeight.SemiBold, lines = 1)
                LazyRow(Modifier.focusProperties { this.enter = enter }.focusGroup(), along, PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    fun spotted(i: Int) = (if (i == spot) Modifier.focusRequester(back) else Modifier)
                    itemsIndexed(r.items, key = { _, f -> f.key }) { i, f ->
                        FilmTile(
                            model, f, seen[f.key], Modifier.width(if (tv) 142.dp else 116.dp).then(spotted(i)).then(if (n == start && i == spot) Modifier.autoFocus(placed) else Modifier),
                            { here(i, f) },
                        ) { here(i, f); model.showDetails(f) }
                    }
                    if (r.group != null) item(key = "more") {
                        Tap(
                            { more(r.group) }, Modifier.width(if (tv) 142.dp else 116.dp).aspectRatio(2f / 3f).then(spotted(r.items.size))
                                .then(if (n == start && spot == r.items.size) Modifier.autoFocus(placed) else Modifier),
                            Ink.Card, shape = RoundedCornerShape(10.dp), onFocus = { here(r.items.size, null) },
                        ) { Label("See all", 16 to 18, weight = FontWeight.SemiBold) }
                    }
                }
            }
        }
    }
}

@Composable
private fun About(model: AppModel, f: FilmItem) {
    val d = model.library.details[f.key]
    Row(Modifier.fillMaxWidth().height(176.dp), Arrangement.spacedBy(28.dp)) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(7.dp)) {
            Label(f.title, 24 to 30, weight = FontWeight.SemiBold, lines = 1)
            val facts = listOfNotNull(
                (d?.released?.takeIf { it.length >= 4 }?.take(4) ?: Showcase.year(f).takeIf { it > 0 }?.toString()), d?.seconds?.takeIf { it > 0 }?.let { length(it) },
                f.rating.takeIf { it > 0 }?.let { "Rated %.1f".format(it) }, (d?.genre?.ifBlank { null } ?: f.genre.ifBlank { null }),
            )
            Label(facts.joinToString("  \u00B7  ").ifEmpty { model.groupName(f.category) }, 15 to 17, color = Ink.Muted, lines = 1)
            if (!d?.plot.isNullOrBlank()) Label(d?.plot.orEmpty(), 15 to 17, lines = 3)
        }
        // The space is kept while there's no picture, so the words don't move when it arrives.
        Box(Modifier.width(312.dp).fillMaxHeight().clip(RoundedCornerShape(12.dp))) {
            d?.backdrop?.ifBlank { null }?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.hiddenShelf(model: AppModel, kind: FilmKind) {
    val hidden = model.library.items(kind).mapNotNullTo(LinkedHashSet()) { f -> f.groupKey.takeIf { it in model.config.hiddenGroups } }
    if (hidden.isNotEmpty()) item { Chip("Show ${hidden.size} hidden", false) { model.setHidden(hidden, false) } }
}

@Composable
private fun Shelf(name: String, on: Boolean, locked: Boolean = false, hold: (() -> Unit)? = null, click: () -> Unit) =
    Tap(click, Modifier.fillMaxWidth().height(50.dp), if (on) Ink.Raised else Ink.Bar, align = Alignment.CenterStart, shape = RoundedCornerShape(10.dp), onHold = hold) {
        Row(Modifier.padding(horizontal = 14.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Label(name, 16 to 18, Modifier.weight(1f), if (on) FontWeight.SemiBold else FontWeight.Medium, lines = 1)
            if (locked) Glyph(R.drawable.ic_lock, "Locked", 16.dp)
        }
    }

@Composable
private fun Posters(model: AppModel, kind: FilmKind, list: List<FilmItem>, seen: Map<String, Progress>, view: Library.View) {
    val tv = LocalIsTv.current
    val library = model.library
    val problem = library.problem(kind)
    if (problem != null) Row(Modifier.padding(horizontal = if (tv) 0.dp else 20.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        NoticeBar(problem)
        Action("Try again") { library.open(kind) }
    }
    if (list.isEmpty()) {
        Label(
            when {
                library.loading(kind) -> "Loading ${kind.label.lowercase()}"
                view.query.isNotBlank() -> "Nothing matches that."
                view.group == Library.FAVORITES -> "No favorites yet. Open something and choose Add to favorites."
                view.group == Library.WATCHING -> "Anything you start will appear here."
                problem != null -> ""
                else -> "Your provider has no ${kind.label.lowercase()}."
            }, 16 to 20, Modifier.padding(horizontal = if (tv) 0.dp else 20.dp), color = Ink.Muted,
        )
        return
    }
    val at = remember(view.group) { list.indexOfFirst { it.key == view.last }.coerceAtLeast(0) }
    val placed = remember(view.group) { mutableStateOf(false) }
    val state = androidx.compose.runtime.key(view.group) { rememberLazyGridState(at) }
    LazyVerticalGrid(
        GridCells.Adaptive(if (tv) 150.dp else 108.dp), Modifier.fillMaxSize(), state,
        contentPadding = PaddingValues(start = if (tv) 0.dp else 20.dp, end = if (tv) 0.dp else 20.dp, bottom = 28.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(list, key = { _, f -> f.key }) { i, f ->
            FilmTile(model, f, seen[f.key], (if (i == at) Modifier.autoFocus(placed) else Modifier).fillMaxWidth()) { view.last = f.key; model.showDetails(f) }
        }
    }
}

@Composable
private fun FilmTile(model: AppModel, f: FilmItem, progress: Progress?, modifier: Modifier, onFocus: () -> Unit = {}, click: () -> Unit) = Tap(
    click, modifier, Ink.Card, align = Alignment.TopStart, shape = RoundedCornerShape(10.dp), label = "Open", onFocus = onFocus, onHold = { model.filmMenu(f) },
) {
    Column {
        Poster(f.poster, f.title, Modifier.fillMaxWidth().aspectRatio(2f / 3f))
        val p = progress?.takeIf { it.started }
        Box(Modifier.fillMaxWidth().height(3.dp)) { if (p != null) Box(Modifier.fillMaxWidth(p.part).height(3.dp).background(Ink.Good)) }
        Label(f.title, 14 to 15, Modifier.padding(horizontal = 8.dp, vertical = 6.dp).heightIn(min = if (LocalIsTv.current) 42.dp else 38.dp), FontWeight.Medium, lines = 2)
    }
}

/** The picture, or the title where there isn't one. */
@Composable
private fun Poster(url: String, title: String, modifier: Modifier) = Box(modifier.background(Ink.Raised), Alignment.Center) {
    Label(title, 14 to 16, Modifier.padding(8.dp), FontWeight.SemiBold, Ink.Muted, 4)
    if (url.isNotBlank()) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
}

@Composable
fun FilmDetailsScreen(model: AppModel) {
    val f = model.detail ?: return
    val tv = LocalIsTv.current
    val d = model.library.details[f.key]
    val c = model.config
    val series = f.kind == FilmKind.SERIES
    val next = if (series && d != null) remember(d, c.progress) { Films.upNext(f, d.episodes, c.progress) } else null
    var season by remember(f.key) { mutableStateOf<Int?>(null) }
    val showing = season ?: next?.season ?: d?.seasons?.firstOrNull()
    val side = if (tv) 48.dp else 20.dp
    Box(Modifier.fillMaxSize()) {
        val picture = d?.backdrop?.ifBlank { null }
        if (picture != null) {
            AsyncImage(picture, null, Modifier.fillMaxWidth().height(if (tv) 460.dp else 260.dp), contentScale = ContentScale.Crop, alpha = 0.35f)
            Box(Modifier.fillMaxWidth().height(if (tv) 460.dp else 260.dp).background(Brush.verticalGradient(listOf(Ink.Ground.copy(alpha = 0f), Ink.Ground))))
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = side, end = side, top = if (tv) 44.dp else 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(if (tv) 36.dp else 18.dp)) {
                    Poster(f.poster, f.title, Modifier.width(if (tv) 220.dp else 112.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)))
                    Column(Modifier.weight(1f).widthIn(max = 760.dp), Arrangement.spacedBy(10.dp)) {
                        Label(f.title, 24 to 36, weight = FontWeight.SemiBold)
                        val facts = listOfNotNull(
                            d?.released?.takeIf { it.length >= 4 }?.take(4), d?.seconds?.takeIf { it > 0 }?.let { length(it) },
                            f.rating.takeIf { it > 0 }?.let { "Rated %.1f".format(it) }, d?.genre?.ifBlank { null }, model.groupName(f.category).ifBlank { null },
                        ).distinct()
                        if (facts.isNotEmpty()) Label(facts.joinToString("  ·  "), 14 to 17, color = Ink.Muted)
                        if (tv) Words(d?.plot, d?.cast, d?.director)
                        if (d == null) Label(if (model.detailProblem) "Your servers didn't respond." else "Loading", 15 to 18, color = Ink.Muted)
                        if (tv) Buttons(model, f, d?.episodes.orEmpty(), next)
                    }
                }
            }
            if (!tv) {
                item { Buttons(model, f, d?.episodes.orEmpty(), next) }
                item { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Words(d?.plot, d?.cast, d?.director) } }
            }
            if (series && d != null) {
                if (d.episodes.isEmpty()) item { Label("There are no episodes yet.", 16 to 19, color = Ink.Muted) }
                if (d.seasons.size > 1) item {
                    LazyRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(d.seasons) { n -> Chip(if (n == 0) "Specials" else "Season $n", n == showing) { season = n } }
                    }
                }
                items(d.episodes.filter { it.season == showing }, key = { Film.episodeKey(f, it) + it.id }) { e -> EpisodeRow(model, f, e) }
            }
        }
    }
}

@Composable
private fun Words(plot: String?, cast: String?, director: String?) {
    if (!plot.isNullOrBlank()) Label(plot, 15 to 18, lines = 6)
    if (!cast.isNullOrBlank()) Label("With $cast", 14 to 16, color = Ink.Muted, lines = 2)
    if (!director.isNullOrBlank()) Label("Directed by $director", 14 to 16, color = Ink.Muted, lines = 1)
}

@Composable
private fun Buttons(model: AppModel, f: FilmItem, episodes: List<Episode>, next: Episode?) {
    val film = if (f.kind == FilmKind.MOVIE) Film.movie(f) else next?.let { Film.episode(f, it) }
    val p = film?.let { model.config.progress[it.key] }?.takeIf { it.started }
    val what = next?.let { " ${it.code}" }.orEmpty()
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (film != null) item { Action(if (p != null) "Resume$what at ${time(p.position)}" else "Play$what", Modifier.autoFocus(), main = true) { model.play(film) } }
        if (film != null && p != null) item { Action("Start over") { model.play(film, 0) } }
        item { Action(if (f.key in model.config.favoriteFilms) "Remove from favorites" else "Add to favorites", if (film == null) Modifier.autoFocus() else Modifier) { model.toggleFavorite(f) } }
        if (model.detailProblem) item { Action("Try again") { model.loadDetail() } }
        if (f.kind == FilmKind.SERIES && episodes.isNotEmpty()) item {
            Label("${episodes.size} ${if (episodes.size == 1) "episode" else "episodes"}", 14 to 17, Modifier.padding(start = 6.dp, top = 15.dp), color = Ink.Muted)
        }
    }
}

@Composable
private fun EpisodeRow(model: AppModel, f: FilmItem, e: Episode) {
    val film = Film.episode(f, e)
    val p = model.config.progress[film.key]
    Tap({ model.play(film) }, Modifier.widthIn(max = 1_000.dp).fillMaxWidth().heightIn(min = 72.dp), Ink.Card, align = Alignment.CenterStart) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            Label("${e.number}", 18 to 22, Modifier.width(36.dp), FontWeight.SemiBold)
            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
                Label(e.title.ifBlank { "Episode ${e.number}" }, 16 to 19, weight = FontWeight.SemiBold, lines = 1)
                if (e.plot.isNotBlank()) Label(e.plot, 14 to 16, lines = 2)
                if (p?.started == true) Box(Modifier.width(220.dp).height(4.dp).background(Ink.Raised, RoundedCornerShape(2.dp))) {
                    Box(Modifier.fillMaxWidth(p.part).height(4.dp).background(Ink.Good, RoundedCornerShape(2.dp)))
                }
            }
            val state = if (p?.finished == true) "Watched" else if (e.seconds > 0) length(e.seconds) else ""
            if (state.isNotEmpty()) Label(state, 14 to 16)
        }
    }
}

/** "1 h 35 min" */
fun length(seconds: Int): String = (seconds / 60).coerceAtLeast(1).let { m -> listOfNotNull(if (m >= 60) "${m / 60} h" else null, if (m % 60 > 0 || m < 60) "${m % 60} min" else null).joinToString(" ") }

/** "1:35:07" */
fun time(ms: Long): String = (ms / 1000).let { s -> if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

private fun AppModel.filmSortMenu() {
    popup = Popup.Choose("Sort by", FilmSort.entries.map { s -> Option(s.label, selected = s == settings.filmSort) { change(settings.copy(filmSort = s)) } })
}

private fun AppModel.filmMenu(f: FilmItem) {
    popup = Popup.Choose(
        f.title,
        listOfNotNull(
            Option("Open") { showDetails(f) },
            Option(if (f.key in config.favoriteFilms) "Remove from favorites" else "Add to favorites") { toggleFavorite(f) },
            if (f.category.isNotBlank()) Option("Group options", groupName(f.category)) { filmGroupMenu(f) } else null,
        ),
    )
}

private fun AppModel.filmGroupMenu(f: FilmItem) {
    val locked = f.groupKey in config.lockedGroups
    popup = Popup.Choose(
        groupName(f.category),
        listOf(
            Option("Move group", "Change its place in the list") { popup = Popup.MoveGroup(f.kind.name, f.category, groupName(f.category)) },
            Option("Hide group", "Show hidden, at the end of the list, brings it back") { library.views.getValue(f.kind).group = Library.HOME; setHidden(listOf(f.groupKey), true) },
            Option(if (locked) "Unlock group" else "Lock group", "Keeps everything in it out of sight until you enter your PIN") { lockGroup(f.groupKey, !locked) },
        ),
    )
}
