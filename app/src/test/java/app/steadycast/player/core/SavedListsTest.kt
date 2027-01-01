package app.steadycast.player.core

import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class SavedListsTest {
    private val dir = File.createTempFile("lists", "").apply { delete() }
    private val lists = SavedLists(dir, "a key")
    @After fun clean() { dir.deleteRecursively() }

    private val channel = Channel("s|alpha", "s", 7, "Alpha \u00e9\u4e2d", "News", "70", "http://h/user/secret/7", "a.id", "data:" + "x".repeat(100_000), "shift", "u", 3)
    private val channels = SavedChannels(5, "owner", "http://g", listOf(channel, channel.copy(key = "s|beta", name = "Beta")), setOf("a"), mapOf("a" to "America/Chicago"))

    @Test fun comesBackTheSame() {
        lists.keep("s", channels)
        val c = lists.channels("s")!!
        assertEquals(channels.channels, c.channels)
        assertEquals(listOf(5L, "owner", "http://g", setOf("a"), mapOf("a" to "America/Chicago")), listOf(c.at, c.owner, c.guideUrl, c.hls, c.zones))
        assertSame("Group names are shared", c.channels[0].category, c.channels[1].category)
        val shows = listOf(Programme(1, 10, "Old"), Programme(10, 20, "New", "About it"))
        lists.keep("s", SavedGuide("http://g", mapOf("a.id" to shows, "alpha" to shows, "gone" to shows.take(1))))
        val g = lists.guide("s", 10)!!
        assertEquals(mapOf("a.id" to shows.drop(1), "alpha" to shows.drop(1)), g.programmes)
        assertSame("One list under two names", g.programmes["a.id"], g.programmes["alpha"])
    }

    @Test fun damageAndOtherKeysAreLikeNothingSaved() {
        assertNull(lists.channels("s"))
        fun only() = dir.listFiles()!!.single()
        lists.keep("s", channels)
        assertFalse("Logins can't be read from it", only().readBytes().toString(Charsets.ISO_8859_1).contains("secret"))
        assertNull(SavedLists(dir, "another key").channels("s"))
        assertEquals("What can't be read is deleted", 0, dir.listFiles()!!.size)
        lists.keep("s", channels)
        only().run { writeBytes(readBytes().dropLast(20).toByteArray()) }
        assertNull("Cut off", lists.channels("s"))
        lists.keep("s", channels)
        only().run { writeBytes(readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }) }
        assertNull("One wrong byte", lists.channels("s"))
        lists.keep("s", channels); lists.keep("../t", channels)
        lists.only(listOf("../t"))
        assertNull(lists.channels("s")); assertNotNull(lists.channels("../t"))
    }

    private class Server(var up: Boolean = true) : Fetcher {
        val asked = ArrayList<String>()
        override fun open(url: String) = url.let {
            asked += it
            if (!up) throw IOException("down")
            when {
                "categories" in it -> "[]"
                "get_live_streams" in it -> """[{"num":1,"name":"Alpha","stream_id":"${if ("own" in it) 9 else 7}"}]"""
                "get_short_epg" in it -> """{"epg_listings":[{"title":"News","start_timestamp":"100","stop_timestamp":200}]}"""
                "guide" in it -> """<tv><programme channel="x" start="20300101000000 +0000" stop="20300101010000 +0000"><title>Late</title></programme></tv>"""
                "list" in it -> "#EXTM3U url-tvg=\"http://guide\"\n#EXTINF:-1 tvg-id=\"x\",Alpha\nhttp://h/alpha.ts"
                else -> """{"user_info":{"auth":1,"status":"Active","allowed_output_formats":["m3u8"]}}"""
            }.byteInputStream()
        }
    }

    private val a = Endpoint("a", "a", "http://a")
    private val b = Endpoint("b", "b", "http://b")
    private val xtream = Source("s", "Home", username = "me", password = "pw", endpoints = listOf(a, b))

    /** Through the files, as if the app had been closed in between. */
    private fun reopened(from: SourceSession, source: Source, server: Server): SourceSession? {
        lists.keep("s", from.savedChannels()!!)
        from.savedGuide()?.let { lists.keep("s", it) }
        val s = SourceSession(source, server)
        if (!s.restore(lists.channels("s")!!)) return null
        lists.guide("s", 0)?.let { s.restoreGuide(it) }
        return s
    }

    @Test fun playsFromASavedListWithEveryApiDown() {
        val server = Server()
        val first = SourceSession(xtream, server)
        assertNull(first.savedChannels())
        val c = first.loadChannels().single()
        first.programmes(c)
        assertTrue(first.unsaved)
        server.up = false
        server.asked.clear()
        val s = reopened(first, xtream.copy(endpoints = listOf(b, a)), server)!!
        assertEquals("News", s.known(c).single().title)
        assertEquals("http://b/live/me/pw/7.ts", s.nextTarget(c, mutableSetOf())!!.url)
        assertEquals("Remembers which server offers HLS", "http://a/live/me/pw/7.m3u8", s.nextTarget(c, mutableSetOf("b"))!!.url)
        assertEquals("No server was asked", emptyList<String>(), server.asked)
        assertThrows(IOException::class.java) { s.loadChannels() }
        assertNotNull("A failed refresh leaves the list", s.savedChannels())
        assertEquals("News", s.known(c).single().title)
    }

    @Test fun anotherLoginStartsAfresh() {
        val server = Server()
        val first = SourceSession(xtream, server).apply { programmes(loadChannels().single()) }
        assertNull(reopened(first, xtream.copy(password = "new"), server))
        assertNull(reopened(first, xtream.copy(endpoints = listOf(a.copy(url = "http://c"), b)), server))
        assertNull(reopened(first, xtream.copy(endpoints = listOf(b)), server))
        assertNotNull(reopened(first, xtream.copy(name = "Renamed", endpoints = listOf(a)), server))
    }

    @Test fun playlistsKeepTheirGuide() {
        val server = Server()
        val playlist = Source("s", "List", SourceKind.M3U, endpoints = listOf(Endpoint("a", "a", "http://list")))
        val first = SourceSession(playlist, server) { XmltvParser.time("20300101000000") }
        val c = first.loadChannels().single()
        assertTrue(first.loadGuide())
        server.up = false
        val s = reopened(first, playlist, server)!!
        assertEquals("Late", s.programmes(c).single().title)
        assertEquals("http://h/alpha.ts", s.nextTarget(c, mutableSetOf())!!.url)
        assertThrows(IOException::class.java) { s.loadGuide() }
        assertEquals("Late", s.known(c).single().title)
        val other = reopened(first, playlist.copy(epgUrl = "http://other"), server)!!
        assertTrue("A guide from elsewhere isn't used", other.known(c).isEmpty())
    }

    @Test fun bigListsAreQuick() {
        val many = SavedChannels(1, "o", "", List(40_000) { Channel("s|channel $it", "s", it, "Channel $it", "Group ${it / 200}", "$it", "", "id$it", "http://logos/$it.png") })
        val t = System.currentTimeMillis()
        lists.keep("s", many)
        assertEquals(40_000, lists.channels("s")!!.channels.size)
        println("40,000 channels: ${dir.listFiles()!!.single().length() / 1024} KB, ${System.currentTimeMillis() - t} ms to write and read")
    }
}
