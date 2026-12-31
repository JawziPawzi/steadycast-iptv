package com.iveyc905.understudy.core

import java.io.IOException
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
    private val zones = ConcurrentHashMap<String, String>()
    @Volatile private var xmltv: Map<String, List<Programme>>? = null

    /** Loads the channel list from the first address that works. */
    fun loadChannels(): List<Channel> = withFailover { e ->
        if (source.kind == SourceKind.XTREAM) {
            val account = check(e)
            if (account.health == Health.REJECTED) throw LoginRejectedException("Login not accepted")
            if (account.health == Health.DOWN) throw IOException("Not responding")
        }
        catalog(e, refresh = true).also { catalogOwner = e }
    }

    /** Tests one address and records the result. Never throws for network trouble. */
    fun check(e: Endpoint): EndpointStatus {
        val started = now()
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
                )
            } else {
                fetcher.open(e.url).use { if (it.read() < 0) throw IOException("Empty playlist") }
                EndpointStatus(Health.READY, now() - started)
            }
        } catch (x: LoginRejectedException) {
            EndpointStatus(Health.REJECTED)
        } catch (x: IOException) {
            EndpointStatus(Health.DOWN)
        }
        pool.report(e.id, result)
        return pool.status(e.id)
    }

    /**
     * The next address to play [channel] from, skipping ids in [tried]; adds each one it looks at.
     * With [span], plays that stretch of the past instead of live.
     */
    fun nextTarget(channel: Channel, tried: MutableSet<String>, span: Span? = null): PlayTarget? {
        for (e in pool.candidates()) {
            if (!tried.add(e.id)) continue
            try {
                val url = streamUrl(channel, e, span)
                if (url != null) return PlayTarget(e, url)
            } catch (x: LoginRejectedException) {
                pool.markRejected(e.id)
            } catch (x: IOException) {
                pool.markDown(e.id)
            }
        }
        return null
    }

    fun programmes(channel: Channel): List<Programme> {
        if (source.kind == SourceKind.XTREAM && source.epgUrl.isBlank()) return withFailover { e ->
            val id = idOn(channel, e) ?: return@withFailover emptyList()
            xtream.shortEpg(e.url, source.userFor(e), source.passFor(e), id)
        }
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
        return table.ifEmpty { programmes(channel) }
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
        xmltv = fetcher.open(url).use { XmltvParser.parse(maybeGunzip(it), now() - past, now() + 36 * HOUR) }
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
        val owner = catalogOwner
        val sameAccount = if (owner == null) !e.hasOwnLogin else owner.id == e.id ||
            (source.userFor(owner) == source.userFor(e) && source.passFor(owner) == source.passFor(e))
        return if (sameAccount) channel.streamId else match(channel, e)?.streamId
    }

    private fun match(channel: Channel, e: Endpoint) = catalog(e).firstOrNull { it.key == channel.key }

    private fun catalog(e: Endpoint, refresh: Boolean = false): List<Channel> {
        if (!refresh) catalogs[e.id]?.let { return it }
        val list = if (source.kind == SourceKind.XTREAM) {
            xtream.liveChannels(e.url, source.userFor(e), source.passFor(e), source.id)
        } else {
            val p = fetcher.open(e.url).use { M3uParser.parse(it, source.id) }
            if (p.epgUrl.isNotBlank()) playlistEpg = p.epgUrl
            p.channels
        }
        catalogs[e.id] = list
        return list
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

    companion object { const val HOUR = 3_600_000L }
}
