package com.iveyc905.understudy.core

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
        read(api(base, user, pass, "")) { r ->
            r.obj { name ->
                if (name == "user_info" && r.peek() == JsonToken.BEGIN_OBJECT) r.obj { f ->
                    when (f) {
                        "auth" -> auth = r.text()
                        "status" -> status = r.text().orEmpty()
                        "active_cons" -> active = r.text()?.toIntOrNull()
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
        return AccountInfo(ok, status, active, max, formats, zone)
    }

    fun liveChannels(base: String, user: String, pass: String, sourceId: String): List<Channel> {
        val categories = HashMap<String, String>()
        read(api(base, user, pass, "get_live_categories")) { r ->
            r.arr {
                var id = ""
                var name = ""
                r.obj { f ->
                    when (f) {
                        "category_id" -> id = r.text().orEmpty()
                        "category_name" -> name = r.text().orEmpty()
                        else -> r.skipValue()
                    }
                }
                categories[id] = name
            }
        }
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
