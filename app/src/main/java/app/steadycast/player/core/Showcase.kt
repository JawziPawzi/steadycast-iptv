package app.steadycast.player.core

import java.util.Calendar
import java.util.Locale
import java.util.Random

/** One row of posters. [group] is set when the row is one of the provider's groups, so there's more to see. */
data class FilmRow(val id: String, val title: String, val items: List<FilmItem>, val group: FilmItem? = null)

/**
 * Picks what to put in front of someone, from what the provider says about each title and what
 * they've watched. Nothing leaves the device.
 */
object Showcase {
    private const val LENGTH = 24
    private const val GROUPS = 40
    private const val DAY = 86_400_000L
    private val ADULT = Regex("(?i)\\b(xxx|adults?|porn\\w*|erotic\\w*|hentai|for adults)\\b|18\\s?\\+|\\+\\s?18")
    private val YEAR = Regex("\\(((?:19|20)\\d{2})\\)|\\s[-\\u2013]\\s((?:19|20)\\d{2})\\s*$")
    private val CODE = Regex("^[^\\p{L}\\p{N}]*([A-Za-z]{2,3})\\s*[|:\\])\\u2503\\u258E\\u2605\\-\\u2013]")
    private val WORD = Regex("[\\p{L}\\p{N}]+")
    private val EXTRA = setOf("4k", "uhd", "fhd", "hd", "sd", "hdr", "hevc", "multi", "1080p", "720p", "2160p", "sub", "subs", "dub", "dubbed")

    /** How providers mark each language, in codes in front and in words anywhere. */
    private val LANGUAGES = mapOf(
        "en" to "en eng us usa uk gb ca au nz ie english", "fr" to "fr fra vf vff french france", "es" to "es esp lat mx spanish latino espa\u00F1ol",
        "de" to "de ger deu at german germany deutsch", "it" to "it ita italian italy", "pt" to "pt por br portuguese brazil brasil portugal",
        "nl" to "nl dut dutch netherlands", "pl" to "pl pol polish poland", "sv" to "se swe swedish sweden", "no" to "no nor norwegian norway",
        "da" to "dk dan danish denmark", "fi" to "fi fin finnish finland", "tr" to "tr tur turkish turkey", "ar" to "ar ara arabic arab",
        "hi" to "in hi hin hindi indian punjabi tamil telugu malayalam bollywood", "ru" to "ru rus russian russia", "el" to "gr gre greek greece",
        "ro" to "ro rom romanian romania", "sq" to "al alb albanian albania", "fa" to "ir per persian farsi iran", "ur" to "pk urdu pakistani",
        "he" to "il heb hebrew israel", "ko" to "kr kor korean korea", "ja" to "jp jpn japanese japan", "zh" to "cn chi chinese china", "vi" to "vn vie vietnamese",
        "th" to "thai", "hu" to "hu hun hungarian hungary", "cs" to "cz cze czech", "bg" to "bg bul bulgarian", "sr" to "rs srb serbian exyu", "uk" to "ua ukr ukrainian",
        "so" to "som somali", "ku" to "kurdish", "tl" to "ph filipino tagalog", "bn" to "bd bangla bengali",
    ).mapValues { it.value.split(' ').toSet() }

    fun adult(group: String) = ADULT.containsMatchIn(group)

    /** The year a title came out, or 0. */
    fun year(f: FilmItem): Int = if (f.year > 0) f.year else YEAR.findAll(f.title).lastOrNull()?.let { m -> m.groupValues.drop(1).first { it.isNotEmpty() }.toInt() } ?: 0

    /** The language a group's name gives away, or null if it doesn't say. */
    fun language(group: String): String? {
        val code = CODE.find(group)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        LANGUAGES.entries.firstOrNull { code != null && code in it.value }?.let { return it.key }
        // Short words mean too many things in the middle of a name, such as "IT" or "NO".
        val words = WORD.findAll(group.lowercase(Locale.ROOT)).map { it.value }.filter { it.length > 3 }.toSet()
        return LANGUAGES.entries.firstOrNull { l -> l.value.any { it in words } }?.key
    }

    /** The same film in 4K, or from another group, is still the same film. */
    private fun sameness(f: FilmItem): String {
        val title = f.title.lowercase(Locale.ROOT).replace(CODE, " ").replace(YEAR, " ")
        return WORD.findAll(title).map { it.value }.filter { it !in EXTRA }.joinToString(" ").ifEmpty { f.title }
    }

    private fun Sequence<FilmItem>.best(n: Int = LENGTH) = distinctBy { sameness(it) }.take(n).toList()

    /** [seen] is the newest progress on each title. [language] is the device's, such as "en". */
    fun rows(all: List<FilmItem>, seen: Map<String, Progress>, favorites: Set<String>, language: String, now: Long): List<FilmRow> {
        if (all.isEmpty()) return emptyList()
        val thisYear = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
        val watched = all.filter { it.key in seen }.sortedByDescending { seen.getValue(it.key).at }
        val groups = all.groupBy { it.groupKey }
        val watchedIn = watched.groupingBy { it.groupKey }.eachCount()

        // Leave out what's clearly in another language, unless they watch it anyway.
        val spoken = watched.mapNotNull { language(it.category) }.toSet() + language
        val fits = groups.filter { (k, list) -> !adult(list[0].category) && (k in watchedIn || language(list[0].category).let { it == null || it in spoken }) }
            .ifEmpty { groups.filterValues { !adult(it[0].category) } }
        val pool = fits.values.flatten()

        fun score(f: FilmItem): Float {
            // A perfect score nearly always means a handful of votes.
            val rating = if (f.rating <= 0f) 5f else if (f.rating > 9.3f) 6.5f else f.rating
            val year = year(f)
            val fresh = if (year == 0) 0f else (2.5f - 0.5f * (thisYear - year)).coerceIn(0f, 2.5f)
            return rating + fresh + (if (now - f.added < 30 * DAY) 0.5f else 0f) - (if (f.poster.isBlank()) 3f else 0f)
        }
        val scores = HashMap<String, Float>(pool.size * 2)
        pool.forEach { scores[it.key] = score(it) }
        val ranked = pool.sortedByDescending { scores.getValue(it.key) }
        val unseen = ranked.filter { it.key !in seen }

        val rows = ArrayList<FilmRow>()
        fun add(id: String, title: String, items: List<FilmItem>, least: Int = 3, group: FilmItem? = null) {
            if (items.size >= least) rows += FilmRow(id, title, items, group)
        }
        // They chose these themselves, so nothing is left out.
        add("watching", "Continue watching", watched.filter { it.kind == FilmKind.SERIES || seen.getValue(it.key).started }.take(LENGTH), 1)
        add("new", "New releases", unseen.asSequence().filter { thisYear - year(it) in -1..1 }.best())
        val liked = watched.filter { it.groupKey in fits }.distinctBy { it.groupKey }.take(2)
        liked.getOrNull(0)?.let { add("like:0", "Because you watched ${it.title}", like(it, unseen, scores)) }
        add("added", "Recently added", unseen.filter { it.added > 0 }.sortedByDescending { it.added }.asSequence().best())
        add("rated", "Highly rated", unseen.filter { it.rating in 7f..9.3f }.sortedByDescending { it.rating }.asSequence().best())
        liked.getOrNull(1)?.let { add("like:1", "Because you watched ${it.title}", like(it, unseen, scores)) }
        // Different every day, but not every time the screen opens.
        add("today", "Today's picks", unseen.take((unseen.size / 4).coerceIn(LENGTH, 2_000)).shuffled(Random(now / DAY)).asSequence().best())
        add("favorites", "Your favorites", all.filter { it.key in favorites }.take(LENGTH), 1)
        fits.entries.filter { it.value[0].category.isNotBlank() }
            .sortedByDescending { watchedIn[it.key] ?: 0 }.take(GROUPS)
            .forEach { (k, list) -> add("group:$k", list[0].category, list.sortedByDescending { scores.getValue(it.key) }.asSequence().best(), 1, list[0]) }
        return rows
    }

    /** Titles like [f]: in the same group or genre, and first of all those that share its name, such as sequels. */
    private fun like(f: FilmItem, from: List<FilmItem>, scores: Map<String, Float>): List<FilmItem> {
        fun words(x: FilmItem) = sameness(x).split(' ').filter { it.length > 3 }.toSet()
        fun genres(x: FilmItem) = x.genre.lowercase(Locale.ROOT).split(',', '/', '|').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val name = words(f)
        val genre = genres(f)
        return from.mapNotNull { x ->
            val shared = if (genre.isEmpty()) 0 else genres(x).count { it in genre }
            val related = if (name.isEmpty()) 0f else words(x).count { it in name } / name.size.toFloat()
            if (shared == 0 && related < 0.5f && x.groupKey != f.groupKey) null
            else x to scores.getValue(x.key) + shared * 1.5f + (if (related >= 0.5f) 6f * related else 0f) + (if (x.groupKey == f.groupKey) 1f else 0f)
        }.sortedByDescending { it.second }.asSequence().map { it.first }.best()
    }
}
