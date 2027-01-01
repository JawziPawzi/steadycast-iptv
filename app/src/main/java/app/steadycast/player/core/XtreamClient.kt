package app.steadycast.player.core

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.net.URLEncoder

/** Panels disagree about types (ids as text or numbers), so every scalar is read as text. */
class XtreamClient(private val fetcher: Fetcher) {

    fun account(base: String, user: String, pass: String): AccountInfo {
        var auth: String? = null
        var status = ""
        var active: Int? = null
        var max: Int? = null
        val formats = ArrayList<String>()
        var zone = ""
        var expires: Long? = null
        read(api(base, user, pass, "")) { r ->
            r.obj { name ->
                if (name == "user_info" && r.peek() == JsonToken.BEGIN_OBJECT) r.obj { f ->
                    when (f) {
                        "auth" -> auth = r.text()
                        "status" -> status = r.text().orEmpty()
                        "active_cons" -> active = r.text()?.toIntOrNull()
                        "exp_date" -> expires = Expiry.parse(r.text())
                        "max_connections" -> max = r.text()?.toIntOrNull()
                        "allowed_output_formats" ->
                            if (r.peek() == JsonToken.BEGIN_ARRAY) r.arr { r.text()?.let { formats += it } } else r.skipValue()
                        else -> r.skipValue()
                    }
                } else if (name == "server_info" && r.peek() == JsonToken.BEGIN_OBJECT) r.obj { f ->
                    if (f == "timezone") zone = r.text().orEmpty() else r.skipValue()
                } else r.skipValue()
            }
        }
        if (auth == null && status.isEmpty()) throw IOException("Server didn't answer like an Xtream server")
        val ok = auth != "0" && auth != "false" && (status.isEmpty() || status.equals("Active", true))
        return AccountInfo(ok, status, active, max, formats, zone, expires)
    }

    fun liveChannels(base: String, user: String, pass: String, sourceId: String): List<Channel> {
        val categories = categories(base, user, pass, "get_live_categories")
        val out = ArrayList<Channel>()
        read(api(base, user, pass, "get_live_streams")) { r ->
            r.arr {
                var num = ""
                var name = ""
                var id = ""
                var cat = ""
                var epg = ""
                var logo = ""
                var archive = false
                var days = 0
                r.obj { f ->
                    when (f) {
                        "num" -> num = r.text().orEmpty()
                        "name" -> name = r.text().orEmpty().trim()
                        "stream_id" -> id = r.text().orEmpty()
                        "category_id" -> cat = r.text().orEmpty()
                        "epg_channel_id" -> epg = r.text().orEmpty()
                        "stream_icon" -> logo = r.text().orEmpty()
                        "tv_archive" -> archive = r.text() == "1"
                        "tv_archive_duration" -> days = r.text()?.toIntOrNull() ?: 0
                        else -> r.skipValue()
                    }
                }
                if (id.isNotEmpty() && name.isNotEmpty()) {
                    out += Channel(
                        sourceId = sourceId, number = num.toIntOrNull() ?: (out.size + 1), name = name,
                        category = categories[cat].orEmpty(), streamId = id, epgId = epg,
                        logo = logo, catchupDays = if (archive) maxOf(days, 1) else 0,
                    )
                }
            }
        }
        return assignKeys(out)
    }

    private fun categories(base: String, user: String, pass: String, action: String): Map<String, String> {
        val out = HashMap<String, String>()
        read(api(base, user, pass, action)) { r ->
            r.arrOrSkip {
                var id = ""
                var name = ""
                r.objOrSkip { f ->
                    when (f) {
                        "category_id" -> id = r.text().orEmpty()
                        "category_name" -> name = r.text().orEmpty()
                        else -> r.skipValue()
                    }
                }
                out[id] = name
            }
        }
        return out
    }

    /** Every movie or series. Empty when the provider has none. */
    fun films(base: String, user: String, pass: String, sourceId: String, kind: FilmKind): List<FilmItem> {
        val movie = kind == FilmKind.MOVIE
        val categories = categories(base, user, pass, if (movie) "get_vod_categories" else "get_series_categories")
        val out = ArrayList<FilmItem>()
        read(api(base, user, pass, if (movie) "get_vod_streams" else "get_series")) { r ->
            r.arrOrSkip {
                var f = FilmItem(sourceId = sourceId, kind = kind)
                r.objOrSkip { name ->
                    when (name) {
                        "name" -> f = f.copy(title = r.text().orEmpty().trim())
                        "stream_id", "series_id" -> f = f.copy(id = r.text().orEmpty())
                        "stream_icon", "cover" -> f = f.copy(poster = r.text().orEmpty())
                        "category_id" -> f = f.copy(category = categories[r.text().orEmpty()].orEmpty())
                        "rating" -> f = f.copy(rating = r.text()?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f)
                        "added", "last_modified" -> f = f.copy(added = (r.text()?.toLongOrNull() ?: 0) * 1000)
                        "container_extension" -> f = f.copy(container = r.text().orEmpty())
                        "genre" -> f = f.copy(genre = r.text().orEmpty().trim())
                        "year", "releaseDate", "release_date" -> r.text()?.take(4)?.toIntOrNull()?.takeIf { it in 1900..2100 }?.let { f = f.copy(year = it) }
                        else -> r.skipValue()
                    }
                }
                if (f.id.isNotEmpty() && f.title.isNotEmpty()) out += f
            }
        }
        return Films.assignKeys(out)
    }

    fun movieDetails(base: String, user: String, pass: String, id: String): FilmDetails {
        var d = FilmDetails()
        read(api(base, user, pass, "get_vod_info") + "&vod_id=${enc(id)}") { r ->
            r.objOrSkip { name ->
                when (name) {
                    "info" -> d = r.info(d)
                    "movie_data" -> r.objOrSkip { f -> if (f == "container_extension") d = d.copy(container = r.text().orEmpty()) else r.skipValue() }
                    else -> r.skipValue()
                }
            }
        }
        return d
    }

    fun seriesDetails(base: String, user: String, pass: String, id: String): FilmDetails {
        var d = FilmDetails()
        val episodes = ArrayList<Episode>()
        read(api(base, user, pass, "get_series_info") + "&series_id=${enc(id)}") { r ->
            r.objOrSkip { name ->
                when (name) {
                    "info" -> d = r.info(d)
                    // Seasons come as an object keyed by number, or on some panels as a list of lists.
                    "episodes" -> when (r.peek()) {
                        JsonToken.BEGIN_OBJECT -> r.obj { season -> r.arrOrSkip { r.episode(season.toIntOrNull() ?: 0)?.let { episodes += it } } }
                        JsonToken.BEGIN_ARRAY -> r.arr { r.arrOrSkip { r.episode(0)?.let { episodes += it } } }
                        else -> r.skipValue()
                    }
                    else -> r.skipValue()
                }
            }
        }
        return d.copy(episodes = episodes.sortedWith(compareBy({ it.season }, { it.number })))
    }

    private fun JsonReader.info(from: FilmDetails): FilmDetails {
        var d = from
        objOrSkip { f ->
            when (f) {
                "plot", "description" -> text()?.takeIf { it.isNotBlank() }?.let { d = d.copy(plot = it.trim()) }
                "cast", "actors" -> text()?.takeIf { it.isNotBlank() }?.let { d = d.copy(cast = it.trim()) }
                "director" -> d = d.copy(director = text().orEmpty().trim())
                "genre" -> d = d.copy(genre = text().orEmpty().trim())
                "releasedate", "releaseDate", "release_date" -> text()?.takeIf { it.isNotBlank() }?.let { d = d.copy(released = it.trim()) }
                "duration_secs" -> d = d.copy(seconds = text()?.toDoubleOrNull()?.toInt() ?: 0)
                "backdrop_path" -> if (peek() == JsonToken.BEGIN_ARRAY) arr { text()?.let { if (d.backdrop.isEmpty()) d = d.copy(backdrop = it) } } else d = d.copy(backdrop = text().orEmpty())
                else -> skipValue()
            }
        }
        return d
    }

    private fun JsonReader.episode(season: Int): Episode? {
        var e = Episode(season = season)
        objOrSkip { f ->
            when (f) {
                "id" -> e = e.copy(id = text().orEmpty())
                "episode_num" -> e = e.copy(number = text()?.toIntOrNull() ?: 0)
                "season" -> text()?.toIntOrNull()?.let { e = e.copy(season = it) }
                "title" -> e = e.copy(title = text().orEmpty().trim())
                "container_extension" -> e = e.copy(container = text().orEmpty())
                "info" -> objOrSkip { i ->
                    when (i) {
                        "plot" -> e = e.copy(plot = text().orEmpty().trim())
                        "duration_secs" -> e = e.copy(seconds = text()?.toDoubleOrNull()?.toInt() ?: 0)
                        "movie_image" -> e = e.copy(poster = text().orEmpty())
                        else -> skipValue()
                    }
                }
                else -> skipValue()
            }
        }
        // Many panels repeat the show and code in the title: "Harbor Lights - S01E02 - The Storm".
        Films.episodeIn(e.title)?.let { e = e.copy(title = it.second.title) }
        return e.takeIf { it.id.isNotEmpty() }
    }

    fun filmUrl(base: String, user: String, pass: String, kind: FilmKind, id: String, container: String) =
        "$base/${if (kind == FilmKind.MOVIE) "movie" else "series"}/${enc(user)}/${enc(pass)}/${enc(id)}.${enc(container.ifBlank { "mp4" })}"

    fun shortEpg(base: String, user: String, pass: String, streamId: String, limit: Int = 24) =
        listings(api(base, user, pass, "get_short_epg") + "&stream_id=${enc(streamId)}&limit=$limit")

    /** Past and upcoming programmes for one channel. */
    fun fullEpg(base: String, user: String, pass: String, streamId: String) =
        listings(api(base, user, pass, "get_simple_data_table") + "&stream_id=${enc(streamId)}")

    fun archiveUrl(base: String, user: String, pass: String, streamId: String, span: Span, zone: String, hls: Boolean) =
        "$base/timeshift/${enc(user)}/${enc(pass)}/${span.minutes}/${Archive.xtreamStart(span.start, zone)}/${enc(streamId)}.${if (hls) "m3u8" else "ts"}"

    private fun listings(url: String): List<Programme> {
        val out = ArrayList<Programme>()
        read(url) { r ->
            r.obj { name ->
                if (name == "epg_listings" && r.peek() == JsonToken.BEGIN_ARRAY) r.arr {
                    var title = ""
                    var desc = ""
                    var start = 0L
                    var stop = 0L
                    r.obj { f ->
                        when (f) {
                            "title" -> title = decode(r.text())
                            "description" -> desc = decode(r.text())
                            "start_timestamp" -> start = (r.text()?.toLongOrNull() ?: 0) * 1000
                            "stop_timestamp" -> stop = (r.text()?.toLongOrNull() ?: 0) * 1000
                            else -> r.skipValue()
                        }
                    }
                    if (start > 0 && stop > start) out += Programme(start, stop, title, desc)
                } else r.skipValue()
            }
        }
        return out.sortedBy { it.start }
    }

    fun liveUrl(base: String, user: String, pass: String, streamId: String, hls: Boolean): String =
        "$base/live/${enc(user)}/${enc(pass)}/${enc(streamId)}.${if (hls) "m3u8" else "ts"}"

    private fun api(base: String, user: String, pass: String, action: String) =
        "$base/player_api.php?username=${enc(user)}&password=${enc(pass)}" +
            if (action.isEmpty()) "" else "&action=$action"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun read(url: String, block: (JsonReader) -> Unit) {
        fetcher.open(url).bufferedReader(Charsets.UTF_8).use { text ->
            try {
                block(JsonReader(text))
            } catch (e: IllegalStateException) {
                throw IOException("Server sent data the app can't read")
            } catch (e: com.google.gson.stream.MalformedJsonException) {
                throw IOException("Server sent data the app can't read")
            }
        }
    }

    private inline fun JsonReader.obj(field: (String) -> Unit) {
        beginObject()
        while (hasNext()) field(nextName())
        endObject()
    }

    private inline fun JsonReader.arr(item: () -> Unit) {
        beginArray()
        while (hasNext()) item()
        endArray()
    }

    // Panels send [], false or null where there's nothing, whatever the type should be.
    private inline fun JsonReader.objOrSkip(field: (String) -> Unit) { if (peek() == JsonToken.BEGIN_OBJECT) obj(field) else skipValue() }
    private inline fun JsonReader.arrOrSkip(item: () -> Unit) { if (peek() == JsonToken.BEGIN_ARRAY) arr(item) else skipValue() }

    private fun JsonReader.text(): String? = when (peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> nextString()
        JsonToken.BOOLEAN -> nextBoolean().toString()
        else -> { skipValue(); null }
    }

    companion object {
        /** Guide text is normally Base64, but some panels send it plain. */
        fun decode(s: String?): String {
            val t = s?.trim().orEmpty()
            if (t.isEmpty() || t.length % 4 != 0 || !t.matches(Regex("[A-Za-z0-9+/]+={0,2}"))) return t
            val text = String(Base64Compat.decode(t), Charsets.UTF_8)
            return if (text.any { it == '\uFFFD' || (it < ' ' && it !in "\n\r\t") }) t else text.trim()
        }
    }
}

/** java.util.Base64 needs Android 8; this keeps older Fire TV devices working. */
internal object Base64Compat {
    private const val ABC = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    fun decode(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream(s.length * 3 / 4)
        var buffer = 0
        var bits = 0
        for (c in s) {
            if (c == '=') break
            buffer = (buffer shl 6) or ABC.indexOf(c)
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }
}
