package app.steadycast.player.core

import java.util.Locale

enum class SourceKind { XTREAM, M3U }

/** One address. A blank login means "use the login of the source it belongs to". */
data class Endpoint(
    val id: String = "",
    val name: String = "",
    val url: String = "",
    val username: String = "",
    val password: String = "",
) {
    val hasOwnLogin: Boolean get() = username.isNotBlank()
}

/** One provider account or playlist, reachable through one or more addresses tried in order. */
data class Source(
    val id: String = "",
    val name: String = "",
    val kind: SourceKind = SourceKind.XTREAM,
    val username: String = "",
    val password: String = "",
    val epgUrl: String = "",
    val returnToPrimary: Boolean = true,
    val output: StreamFormat = StreamFormat.AUTO,
    val guideShiftMinutes: Int = 0,
    val endpoints: List<Endpoint> = emptyList(),
) {
    fun userFor(e: Endpoint) = if (e.hasOwnLogin) e.username else username
    fun passFor(e: Endpoint) = if (e.hasOwnLogin) e.password else password
}

/**
 * [key] is built from the source and channel name, not the server's numeric id, so favorites
 * survive a switch to another server.
 */
data class Channel(
    val key: String = "",
    val sourceId: String = "",
    val number: Int = 0,
    val name: String = "",
    val category: String = "",
    val streamId: String = "",
    val directUrl: String = "",
    val epgId: String = "",
    val logo: String = "",
    val catchup: String = "",
    val catchupSource: String = "",
    val catchupDays: Int = 0,
)

data class Programme(val start: Long, val stop: Long, val title: String, val description: String = "")

data class AccountInfo(
    val accepted: Boolean,
    val status: String,
    val activeConnections: Int?,
    val maxConnections: Int?,
    val formats: List<String>,
    val timeZone: String = "",
    /** When the subscription ends, or null if the server doesn't say or it never does. */
    val expires: Long? = null,
)

enum class Health { UNKNOWN, READY, DOWN, REJECTED }

data class EndpointStatus(
    val health: Health = Health.UNKNOWN,
    val latencyMs: Long? = null,
    val checkedAt: Long = 0,
    val activeConnections: Int? = null,
    val maxConnections: Int? = null,
    val hls: Boolean = false,
    /** When the login's subscription ends, if the server says. */
    val expires: Long? = null,
    /** Whether the server refuses the login because it has ended. */
    val expired: Boolean = false,
)

object Expiry {
    private const val DAY = 86_400_000L

    /** Panels send seconds as text, and null or 0 for never. A few send milliseconds. */
    fun parse(raw: String?): Long? = raw?.trim()?.toLongOrNull()?.takeIf { it > 0 }?.let { if (it < 100_000_000_000) it * 1_000 else it }

    /** A warning in the last week and afterwards, to go after a name. Otherwise null. */
    fun warning(expires: Long, now: Long): String? = when (val days = Math.floorDiv(expires - now, DAY)) {
        in Long.MIN_VALUE..-1 -> "has expired"
        0L -> "expires in less than a day"
        1L -> "expires in 1 day"
        in 2L..7L -> "expires in $days days"
        else -> null
    }
}

/** A group someone made themselves. Channels are in the order they chose. */
data class CustomGroup(val id: String = "", val name: String = "", val channels: List<String> = emptyList())

/** Thrown when the server answered but refused the login. */
class LoginRejectedException(message: String) : Exception(message)

/** A provider's channel group. Keys include the source, so hiding "News" in one leaves the other alone. */
data class Group(val key: String, val sourceId: String, val name: String, val count: Int)

object Groups {
    fun key(c: Channel) = c.sourceId + "|" + c.category

    /** Every group in the order the provider lists them. */
    fun of(channels: List<Channel>): List<Group> =
        channels.groupBy { key(it) }.map { (k, list) -> Group(k, list[0].sourceId, list[0].category, list.size) }

    fun visible(channels: List<Channel>, hidden: Set<String>) =
        if (hidden.isEmpty()) channels else channels.filter { key(it) !in hidden }
}

/** Assigns stable, unique keys. Repeated names get #2, #3 and so on, in list order. */
fun assignKeys(channels: List<Channel>): List<Channel> {
    val seen = HashMap<String, Int>()
    return channels.map { c ->
        val base = c.name.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
        val n = (seen[base] ?: 0) + 1
        seen[base] = n
        c.copy(key = c.sourceId + "|" + base + if (n > 1) "#$n" else "")
    }
}

sealed interface UrlCheck {
    data class Ok(val url: String) : UrlCheck
    data class Bad(val message: String) : UrlCheck
}

/** Validates an address typed by the user. For Xtream, keeps only the server part. */
fun checkServerUrl(raw: String, kind: SourceKind): UrlCheck {
    val s = raw.trim()
    if (s.isEmpty()) return UrlCheck.Bad("Enter the server address.")
    if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) {
        return UrlCheck.Bad("Start the address with http:// or https://.")
    }
    val uri = try {
        java.net.URI(s)
    } catch (e: java.net.URISyntaxException) {
        return UrlCheck.Bad("That address isn't valid. Check it for spaces or typos.")
    }
    if (uri.host.isNullOrBlank()) return UrlCheck.Bad("That address has no server name.")
    if (kind == SourceKind.M3U) return UrlCheck.Ok(s)
    val path = (uri.rawPath ?: "").replace(Regex("/(player_api|get|xmltv)\\.php$"), "").trimEnd('/')
    val port = if (uri.port > 0) ":${uri.port}" else ""
    return UrlCheck.Ok("${uri.scheme.lowercase(Locale.ROOT)}://${uri.host}$port$path")
}
