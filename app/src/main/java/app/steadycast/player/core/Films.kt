package app.steadycast.player.core

import java.util.Locale

enum class FilmKind(val label: String) { MOVIE("Movies"), SERIES("Series") }

/** A movie or a whole series in a provider's library. Like channels, [key] uses the title so it works on every server. */
data class FilmItem(
    val key: String = "",
    val sourceId: String = "",
    val kind: FilmKind = FilmKind.MOVIE,
    val id: String = "",
    val title: String = "",
    val category: String = "",
    val poster: String = "",
    val rating: Float = 0f,
    val added: Long = 0,
    val container: String = "",
    val directUrl: String = "",
    /** These two are blank and 0 on servers that only give them with the details. */
    val genre: String = "",
    val year: Int = 0,
) {
    /** For hiding and locking. The kind is part of it, so a movie group never affects a channel group. */
    val groupKey: String get() = "$sourceId|${kind.name.lowercase(Locale.ROOT)}:$category"
}

data class Episode(
    val id: String = "",
    val season: Int = 0,
    val number: Int = 0,
    val title: String = "",
    val plot: String = "",
    val seconds: Int = 0,
    val poster: String = "",
    val container: String = "",
    val directUrl: String = "",
) {
    val code: String get() = "S$season E$number"
}

data class FilmDetails(
    val plot: String = "",
    val cast: String = "",
    val director: String = "",
    val genre: String = "",
    val released: String = "",
    val seconds: Int = 0,
    val backdrop: String = "",
    val container: String = "",
    val episodes: List<Episode> = emptyList(),
) {
    val seasons: List<Int> get() = episodes.map { it.season }.distinct().sorted()
}

/** Something with a beginning and an end to play: a movie, an episode or a recording. */
data class Film(
    val key: String,
    val title: String,
    val subtitle: String = "",
    val item: FilmItem? = null,
    val episode: Episode? = null,
    /** Set for recordings, which play from this device. More than one when the recording was interrupted. */
    val files: List<String> = emptyList(),
) {
    companion object {
        fun movie(m: FilmItem) = Film(m.key, m.title, item = m)
        fun episode(s: FilmItem, e: Episode) = Film(episodeKey(s, e), s.title, listOf(e.code, e.title).filter { it.isNotBlank() }.joinToString(", "), s, e)
        fun episodeKey(s: FilmItem, e: Episode) = "${s.key}|${e.season}x${e.number}"
    }
}

/** How far someone got. [at] is when, so the newest can be listed first. */
data class Progress(val position: Long = 0, val duration: Long = 0, val at: Long = 0) {
    /** The credits count as finished. */
    val finished: Boolean get() = duration > 0 && position >= duration - minOf(duration / 20, 300_000)
    val part: Float get() = if (duration <= 0) 0f else (position.toFloat() / duration).coerceIn(0f, 1f)
    /** Worth offering to resume: past the first half minute and not over. */
    val started: Boolean get() = position > 30_000 && !finished
}

enum class FilmSort(val label: String) { PROVIDER("Provider's order"), NEWEST("Newest first"), TITLE("Title"), RATING("Rating") }

object Films {
    private val VIDEO = setOf("mp4", "mkv", "avi", "mov", "m4v", "wmv", "flv", "mpg", "mpeg", "webm")
    private val EPISODE = Regex("(?i)^(.*?)[\\s._-]*\\bS(\\d{1,2})\\s*[._-]?\\s*E(\\d{1,4})\\b[\\s._:-]*(.*)$")

    fun extension(url: String) = url.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)

    /** Playlists mix channels and films, and only the address tells them apart. */
    fun isFilm(url: String): Boolean {
        val path = url.substringBefore('?')
        return extension(url) in VIDEO || "/movie/" in path || "/series/" in path
    }

    /** Splits "Harbor Lights S01 E02 The Storm" into its show and episode, or returns null. */
    fun episodeIn(name: String): Pair<String, Episode>? {
        val m = EPISODE.find(name) ?: return null
        val (show, season, number, title) = m.destructured
        if (show.isBlank()) return null
        return show.trim() to Episode(season = season.toInt(), number = number.toInt(), title = title.trim())
    }

    /** Gives every item a unique key. Repeated titles get #2, #3 and so on. */
    fun assignKeys(items: List<FilmItem>): List<FilmItem> {
        val seen = HashMap<String, Int>()
        return items.map { f ->
            val base = keyOf(f.sourceId, f.kind, f.title)
            val n = (seen[base] ?: 0) + 1
            seen[base] = n
            f.copy(key = if (n > 1) "$base#$n" else base)
        }
    }

    fun keyOf(sourceId: String, kind: FilmKind, title: String) =
        "$sourceId|${kind.name.lowercase(Locale.ROOT)}|" + title.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()

    fun sort(items: List<FilmItem>, by: FilmSort) = when (by) {
        FilmSort.PROVIDER -> items
        FilmSort.NEWEST -> items.sortedByDescending { it.added }
        FilmSort.TITLE -> items.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        FilmSort.RATING -> items.sortedByDescending { it.rating }
    }

    /** The episode after [e], going on to the next season. */
    fun after(all: List<Episode>, e: Episode): Episode? =
        all.sortedWith(compareBy({ it.season }, { it.number })).firstOrNull { it.season > e.season || (it.season == e.season && it.number > e.number) }

    /** Where to pick a series up: the last one watched if it isn't over, otherwise the one after it. */
    fun upNext(series: FilmItem, all: List<Episode>, progress: Map<String, Progress>): Episode? {
        val last = all.filter { Film.episodeKey(series, it) in progress }.maxByOrNull { progress.getValue(Film.episodeKey(series, it)).at }
            ?: return all.minWithOrNull(compareBy({ if (it.season == 0) Int.MAX_VALUE else it.season }, { it.number }))
        return if (progress.getValue(Film.episodeKey(series, last)).finished) after(all, last) ?: last else last
    }
}
