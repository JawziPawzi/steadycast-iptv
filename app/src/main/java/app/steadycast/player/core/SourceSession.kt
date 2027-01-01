package app.steadycast.player.core

import java.io.IOException
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class PlayTarget(val endpoint: Endpoint, val url: String)

/** Everything the app does with one source. Calls block, so run them off the main thread. */
class SourceSession(
    val source: Source,
    private val fetcher: Fetcher,
    private val now: () -> Long = System::currentTimeMillis,
) {
    val pool = ServerPool(source, now)
    private val xtream = XtreamClient(fetcher)
    private val catalogs = ConcurrentHashMap<String, List<Channel>>()
    @Volatile private var catalogOwner: Endpoint? = null
    @Volatile private var playlistEpg = ""
    private val playlists = ConcurrentHashMap<String, Playlist>()
    private val films = ConcurrentHashMap<Pair<String, FilmKind>, List<FilmItem>>()
    private val filmOwners = ConcurrentHashMap<FilmKind, Endpoint>()
    private val details = ConcurrentHashMap<Pair<String, String>, FilmDetails>()
    private val zones = ConcurrentHashMap<String, String>()
    /** Whether only the first part of the guide could be read. */
    @Volatile var guideCut = false
        private set
    @Volatile private var xmltv: Map<String, List<Programme>>? = null
    /** Without one guide for everything, what has been looked up so far, by channel key. */
    private val listings = ConcurrentHashMap<String, List<Programme>>()
    /** Whether the server is asked about each channel separately. */
    val guidePerChannel = source.kind == SourceKind.XTREAM && source.epgUrl.isBlank()
    /** Whether there are [listings] that haven't been saved. */
    @Volatile var unsaved = false
    @Volatile private var channelsAt = 0L

    /** Loads the channel list from the first address that works. */
    fun loadChannels(): List<Channel> = withFailover { e ->
        if (source.kind == SourceKind.XTREAM) {
            val account = check(e)
            if (account.health == Health.REJECTED) throw LoginRejectedException("Login not accepted")
            if (account.health == Health.DOWN) throw IOException("Not responding")
        }
        catalog(e, refresh = true).also { catalogOwner = e; channelsAt = now() }
    }

    // What's kept from one run, or one refresh, to the next

    private fun loginOf(e: Endpoint) = listOf(source.kind.name, e.id, e.url, source.userFor(e), source.passFor(e)).joinToString("\n")

    /** Null until channels have loaded. */
    fun savedChannels(): SavedChannels? {
        val owner = catalogOwner ?: return null
        val list = catalogs[owner.id]?.takeIf { it.isNotEmpty() } ?: return null
        return SavedChannels(channelsAt, loginOf(owner), playlistEpg, list, source.endpoints.map { it.id }.filterTo(HashSet()) { pool.status(it).hls }, HashMap(zones))
    }

    /** Starts from an earlier list. Returns false, changing nothing, if the server it came from has been edited or removed. */
    fun restore(c: SavedChannels): Boolean {
        val owner = source.endpoints.firstOrNull { loginOf(it) == c.owner } ?: return false
        catalogs[owner.id] = c.channels
        catalogOwner = owner
        channelsAt = c.at
        playlistEpg = c.guideUrl
        for (e in source.endpoints) {
            c.zones[e.id]?.let { zones[e.id] = it }
            if (e.id in c.hls) pool.report(e.id, pool.status(e.id).copy(hls = true))
        }
        return true
    }

    private fun guideFrom() = if (guidePerChannel) catalogOwner?.let { loginOf(it) }.orEmpty() else source.epgUrl.ifBlank { playlistEpg }

    fun savedGuide(): SavedGuide? = (if (guidePerChannel) HashMap(listings) else xmltv)?.takeIf { it.isNotEmpty() }?.let { SavedGuide(guideFrom(), it) }

    /** Goes after [restore]. Anything that has loaded since stays. */
    fun restoreGuide(g: SavedGuide): Boolean {
        if (g.from.isEmpty() || g.from != guideFrom()) return false
        if (guidePerChannel) g.programmes.forEach { (k, v) -> listings.putIfAbsent(k, v) } else if (xmltv == null) xmltv = g.programmes
        return true
    }

    /** What's known about a channel without asking a server. */
    fun known(channel: Channel): List<Programme> = if (guidePerChannel) listings[channel.key].orEmpty() else fromGuide(channel)

    /** Keys of the channels that have been looked up one at a time. */
    fun lookedUp(): Set<String> = HashSet(listings.keys)

    private fun note(channel: Channel, list: List<Programme>) = list.also { if (guidePerChannel && it.isNotEmpty()) { listings[channel.key] = it; unsaved = true } }

    /** Tests one address and records the result. Never throws for network trouble. */
    fun check(e: Endpoint): EndpointStatus {
        val started = now()
        val known = pool.status(e.id).expires
        val result = try {
            if (source.kind == SourceKind.XTREAM) {
                val a = xtream.account(e.url, source.userFor(e), source.passFor(e))
                zones[e.id] = a.timeZone
                EndpointStatus(
                    health = if (a.accepted) Health.READY else Health.REJECTED,
                    latencyMs = now() - started,
                    activeConnections = a.activeConnections,
                    maxConnections = a.maxConnections,
                    hls = "m3u8" in a.formats,
                    expires = a.expires,
                    expired = !a.accepted && (a.status.equals("Expired", true) || (a.expires ?: Long.MAX_VALUE) <= now()),
                )
            } else {
                fetcher.open(e.url).use { if (it.read() < 0) throw IOException("Empty playlist") }
                EndpointStatus(Health.READY, now() - started, expires = known)
            }
        } catch (x: LoginRejectedException) {
            EndpointStatus(Health.REJECTED, expires = known)
        } catch (x: IOException) {
            EndpointStatus(Health.DOWN, expires = known)
        }
        pool.report(e.id, result)
        return pool.status(e.id)
    }

    /**
     * Finds out when logins end where loading the channels didn't: backups with their own login, which
     * may not be needed until the day they've already expired, and playlist links that hold an Xtream login.
     */
    fun checkExpiry() {
        for (e in source.endpoints) {
            val before = pool.status(e.id)
            if (before.expires != null) continue
            if (source.kind == SourceKind.XTREAM) {
                if (e.hasOwnLogin && before.health == Health.UNKNOWN) check(e)
                continue
            }
            val (base, user, pass) = loginIn(e.url) ?: continue
            val a = try { xtream.account(base, user, pass) } catch (x: IOException) { continue } catch (x: LoginRejectedException) { continue }
            if (a.expires != null) pool.report(e.id, pool.status(e.id).copy(expires = a.expires))
        }
    }

    /** When the login [e] uses ends. Servers that share a login share the answer. */
    fun expires(e: Endpoint): Long? = pool.status(e.id).expires
        ?: source.endpoints.firstNotNullOfOrNull { o -> pool.status(o.id).expires?.takeIf { source.kind == SourceKind.XTREAM && sameAccount(o, e) } }

    /**
     * The next address to play [channel] from, skipping ids in [tried]; adds each one it looks at.
     * With [span], plays that stretch of the past instead of live.
     */
    fun nextTarget(channel: Channel, tried: MutableSet<String>, span: Span? = null): PlayTarget? = pick(tried) { e -> streamUrl(channel, e, span) }

    private fun pick(tried: MutableSet<String>, address: (Endpoint) -> String?): PlayTarget? {
        for (e in pool.candidates()) {
            if (!tried.add(e.id)) continue
            try {
                val url = address(e)
                if (url != null) return PlayTarget(e, url)
            } catch (x: LoginRejectedException) {
                pool.markRejected(e.id)
            } catch (x: IOException) {
                pool.markDown(e.id)
            }
        }
        return null
    }

    // Movies and series

    fun films(kind: FilmKind, refresh: Boolean = false): List<FilmItem> = withFailover { e ->
        filmList(e, kind, refresh).also { filmOwners[kind] = e }
    }

    fun details(item: FilmItem): FilmDetails = withFailover { e -> detailsOn(item, e) ?: FilmDetails() }

    /** Like [nextTarget], for a movie or episode. */
    fun nextTarget(film: Film, tried: MutableSet<String>): PlayTarget? = pick(tried) { e -> filmUrl(film, e) }

    private fun filmUrl(film: Film, e: Endpoint): String? {
        val item = film.item ?: return null
        val same = sameAccount(filmOwners[item.kind], e)
        val here = if (same) item else filmList(e, item.kind).firstOrNull { it.key == item.key } ?: return null
        val wanted = film.episode
        // Another account numbers its episodes differently, so look this one up there.
        val episode = if (wanted == null || same) wanted else detailsOn(item, e)?.episodes?.firstOrNull { it.season == wanted.season && it.number == wanted.number } ?: return null
        if (source.kind == SourceKind.M3U) return (episode?.directUrl ?: here.directUrl).ifBlank { null }
        return xtream.filmUrl(e.url, source.userFor(e), source.passFor(e), item.kind, episode?.id ?: here.id, episode?.container ?: here.container)
    }

    private fun detailsOn(item: FilmItem, e: Endpoint): FilmDetails? {
        details[e.id to item.key]?.let { return it }
        val found = if (source.kind == SourceKind.M3U) {
            FilmDetails(episodes = playlist(e).episodes[item.key].orEmpty().sortedWith(compareBy({ it.season }, { it.number })))
        } else {
            val id = if (sameAccount(filmOwners[item.kind], e)) item.id else filmList(e, item.kind).firstOrNull { it.key == item.key }?.id ?: return null
            if (item.kind == FilmKind.MOVIE) xtream.movieDetails(e.url, source.userFor(e), source.passFor(e), id)
            else xtream.seriesDetails(e.url, source.userFor(e), source.passFor(e), id)
        }
        details[e.id to item.key] = found
        return found
    }

    private fun filmList(e: Endpoint, kind: FilmKind, refresh: Boolean = false): List<FilmItem> {
        if (source.kind == SourceKind.M3U) return playlist(e).let { if (kind == FilmKind.MOVIE) it.movies else it.series }
        if (refresh) details.clear() else films[e.id to kind]?.let { return it }
        return xtream.films(e.url, source.userFor(e), source.passFor(e), source.id, kind).also { films[e.id to kind] = it }
    }

    fun programmes(channel: Channel): List<Programme> {
        if (guidePerChannel) return note(channel, withFailover { e ->
            val id = idOn(channel, e) ?: return@withFailover emptyList()
            xtream.shortEpg(e.url, source.userFor(e), source.passFor(e), id)
        })
        return fromGuide(channel)
    }

    /** Everything known for one channel, including the past where the server keeps it. */
    fun allProgrammes(channel: Channel): List<Programme> {
        if (source.kind == SourceKind.M3U) return fromGuide(channel)
        val table = runCatching {
            withFailover { e ->
                val id = idOn(channel, e) ?: return@withFailover emptyList()
                xtream.fullEpg(e.url, source.userFor(e), source.passFor(e), id)
            }
        }.getOrDefault(emptyList())
        return if (table.isEmpty()) programmes(channel) else note(channel, table)
    }

    private fun fromGuide(channel: Channel): List<Programme> {
        val guide = xmltv ?: return emptyList()
        // The key holds the provider's own name, which still matches after someone renames the channel.
        val name = channel.key.substringAfter('|').substringBefore('#')
        return guide[channel.epgId.lowercase(Locale.ROOT)] ?: guide[name] ?: emptyList()
    }

    /** Loads the XMLTV guide if this source has one. Returns whether a guide is available. */
    fun loadGuide(): Boolean {
        val url = source.epgUrl.ifBlank { playlistEpg }
        if (url.isBlank()) return source.kind == SourceKind.XTREAM
        val days = catalogs.values.maxOfOrNull { list -> list.maxOfOrNull { it.catchupDays } ?: 0 } ?: 0
        val past = maxOf(6 * HOUR, minOf(days, 3) * 24 * HOUR)
        var cut = false
        xmltv = fetcher.open(url).use { XmltvParser.parse(maybeGunzip(it), now() - past, now() + 36 * HOUR) { cut = true } }
        guideCut = cut
        return true
    }

    private fun streamUrl(channel: Channel, e: Endpoint, span: Span?): String? {
        if (source.kind == SourceKind.M3U) {
            val c = match(channel, e) ?: return null
            return if (span == null) c.directUrl else Archive.m3uUrl(c, span, now())
        }
        val id = idOn(channel, e) ?: return null
        val hls = when (source.output) {
            StreamFormat.AUTO -> pool.status(e.id).hls
            StreamFormat.TS -> false
            StreamFormat.HLS -> true
        }
        if (span == null) return xtream.liveUrl(e.url, source.userFor(e), source.passFor(e), id, hls)
        if (zones[e.id] == null && check(e).health != Health.READY) return null
        return xtream.archiveUrl(e.url, source.userFor(e), source.passFor(e), id, span, zones[e.id].orEmpty(), hls)
    }

    /** Addresses with the same login share channel ids. Others are matched by channel name. */
    private fun idOn(channel: Channel, e: Endpoint): String? {
        return if (sameAccount(catalogOwner, e)) channel.streamId else match(channel, e)?.streamId
    }

    /** Whether [e] uses the login that [owner]'s list came from. Playlists have no login, so each stands alone. */
    private fun sameAccount(owner: Endpoint?, e: Endpoint) = when {
        owner?.id == e.id -> true
        source.kind == SourceKind.M3U -> false
        owner == null -> !e.hasOwnLogin
        else -> source.userFor(owner) == source.userFor(e) && source.passFor(owner) == source.passFor(e)
    }

    private fun match(channel: Channel, e: Endpoint) = catalog(e).firstOrNull { it.key == channel.key }

    private fun catalog(e: Endpoint, refresh: Boolean = false): List<Channel> {
        if (!refresh) catalogs[e.id]?.let { return it }
        val list = if (source.kind == SourceKind.XTREAM) {
            xtream.liveChannels(e.url, source.userFor(e), source.passFor(e), source.id)
        } else {
            playlist(e, refresh).channels
        }
        catalogs[e.id] = list
        return list
    }

    private fun playlist(e: Endpoint, refresh: Boolean = false): Playlist {
        if (!refresh) playlists[e.id]?.let { return it }
        val p = fetcher.open(e.url).use { M3uParser.parse(it, source.id) }
        if (p.epgUrl.isNotBlank()) playlistEpg = p.epgUrl
        playlists[e.id] = p
        return p
    }

    private fun <T> withFailover(block: (Endpoint) -> T): T {
        var last: Exception? = null
        for (e in pool.candidates()) {
            try {
                val result = block(e)
                if (pool.status(e.id).health != Health.READY) {
                    pool.report(e.id, pool.status(e.id).copy(health = Health.READY))
                }
                if (pool.activeId() == null) pool.use(e.id)
                return result
            } catch (x: LoginRejectedException) {
                pool.markRejected(e.id)
                last = x
            } catch (x: IOException) {
                pool.markDown(e.id)
                last = x
            }
        }
        throw last ?: IOException("No servers set up")
    }

    companion object {
        const val HOUR = 3_600_000L

        /** The address, username and password in a link like http://host/get.php?username=a&password=b, or null. */
        fun loginIn(url: String): Triple<String, String, String>? {
            val at = url.indexOf("/get.php?").takeIf { it > 0 && url.startsWith("http") } ?: return null
            val q = url.substring(at + 9).substringBefore('#').split('&').associate { it.substringBefore('=') to runCatching { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrDefault("") }
            return Triple(url.substring(0, at), q["username"].orEmpty().ifEmpty { return null }, q["password"].orEmpty().ifEmpty { return null })
        }
    }
}
