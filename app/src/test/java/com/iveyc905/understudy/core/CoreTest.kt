package com.iveyc905.understudy.core

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class CoreTest {
    private fun ep(id: String, u: String = "", p: String = "") = Endpoint(id, id, "http://$id", u, p)
    private fun src(vararg e: Endpoint, back: Boolean = true, kind: SourceKind = SourceKind.XTREAM) =
        Source("s", "Home", kind, "user", "pa ss", "", back, e.toList())

    /** Pretend servers: hosts in [down] fail, [refuse] rejects the login, [ids] sets a channel id per host. */
    private class Fake(
        val down: MutableSet<String> = mutableSetOf(), val refuse: MutableSet<String> = mutableSetOf(),
        val ids: Map<String, String> = emptyMap(),
    ) : Fetcher {
        val log = ArrayList<String>()
        override fun open(url: String): InputStream {
            log += url
            val host = url.substringAfter("//").substringBefore("/")
            if (host in down) throw IOException("down")
            val id = ids[host] ?: "7"
            val body = when {
                "get_live_categories" in url -> """[{"category_id":3,"category_name":"News"}]"""
                "get_live_streams" in url -> """[{"num":1,"name":"Alpha","stream_id":$id,"category_id":"3","epg_channel_id":null,"extra":{"a":[1]}},{"num":"2","name":"Beta","stream_id":"8","category_id":9}]"""
                "get_short_epg" in url -> """{"epg_listings":[{"title":"TmV3cw==","description":"","start_timestamp":"100","stop_timestamp":200}]}"""
                host in refuse -> """{"user_info":{"auth":0}}"""
                else -> """{"user_info":{"auth":1,"status":"Active","active_cons":"1","max_connections":"2","allowed_output_formats":["m3u8","ts"]},"server_info":{}}"""
            }
            return body.byteInputStream()
        }
    }

    @Test fun loadsFromBackupWhenPrimaryIsDown() {
        val f = Fake(down = mutableSetOf("a"))
        val s = SourceSession(src(ep("a"), ep("b")), f)
        val list = s.loadChannels()
        assertEquals(listOf("Alpha", "Beta"), list.map { it.name })
        assertEquals("News", list[0].category)
        assertEquals("b", s.pool.activeId())
        assertEquals(Health.DOWN, s.pool.status("a").health)
        assertEquals(2, s.pool.status("b").maxConnections)
    }

    @Test fun rejectedLoginMovesOnAndIsReported() {
        val s = SourceSession(src(ep("a"), ep("b")), Fake(refuse = mutableSetOf("a")))
        s.loadChannels()
        assertEquals(Health.REJECTED, s.pool.status("a").health)
        assertEquals("b", s.pool.activeId())
    }

    @Test fun allDownThrows() {
        assertThrows(IOException::class.java) { SourceSession(src(ep("a"), ep("b")), Fake(mutableSetOf("a", "b"))).loadChannels() }
    }

    @Test fun playbackWalksServersInOrderThenStops() {
        val s = SourceSession(src(ep("a"), ep("b"), ep("c")), Fake())
        val ch = s.loadChannels()[0]
        val tried = mutableSetOf<String>()
        assertEquals("http://a/live/user/pa%20ss/7.m3u8", s.nextTarget(ch, tried)!!.url)
        assertEquals("b", s.nextTarget(ch, tried)!!.endpoint.id)
        assertEquals("c", s.nextTarget(ch, tried)!!.endpoint.id)
        assertNull(s.nextTarget(ch, tried))
    }

    @Test fun backupWithItsOwnLoginMatchesByName() {
        val s = SourceSession(src(ep("a"), ep("b", "other", "pw")), Fake(ids = mapOf("b" to "99")))
        val ch = s.loadChannels()[0]
        val tried = mutableSetOf("a")
        assertTrue(s.nextTarget(ch, tried)!!.url.startsWith("http://b/live/other/pw/99."))
    }

    @Test fun returnsToPrimaryAfterCooldownOnlyWhenAsked() {
        var t = 0L
        for (back in listOf(true, false)) {
            t = 0
            val p = ServerPool(src(ep("a"), ep("b"), back = back), { t }, 60_000)
            p.markDown("a"); p.use("b")
            assertEquals("b", p.candidates()[0].id)
            t = 61_000
            assertEquals(if (back) "a" else "b", p.candidates()[0].id)
        }
    }

    @Test fun budgetStopsLoops() {
        var t = 0L
        val b = FailureBudget(2, 1000) { t }
        assertTrue(b.spend()); assertTrue(b.spend()); assertFalse(b.spend())
        t = 5000
        assertTrue(b.spend())
    }

    @Test fun m3uFailoverMatchesByName() {
        val f = Fetcher { url ->
            val h = url.substringAfter("//")
            "#EXTM3U url-tvg=\"http://g/x.xml\"\n#EXTINF:-1 tvg-id=\"al\" group-title=\"News, Local\",Alpha, HD\nhttp://$h/1\n#EXTINF:-1,Alpha, HD\nhttp://$h/2\n".byteInputStream()
        }
        val s = SourceSession(src(ep("a"), ep("b"), kind = SourceKind.M3U), f)
        val list = s.loadChannels()
        assertEquals("Alpha, HD", list[0].name)
        assertEquals("News, Local", list[0].category)
        assertNotEquals(list[0].key, list[1].key)
        assertEquals("http://b/2", s.nextTarget(list[1], mutableSetOf("a"))!!.url)
    }

    @Test fun rejectsNonPlaylist() {
        assertThrows(IOException::class.java) { M3uParser.parse("<html>".byteInputStream(), "s") }
    }

    @Test fun xmltv() {
        val x = """<?xml version="1.0"?><!DOCTYPE tv SYSTEM "http://nope.invalid/xmltv.dtd"><tv><channel id="A.x"><display-name>Alpha</display-name></channel>
<programme start="20261227200000 -0600" stop="20261227210000 -0600" channel="A.x"><title>Rail &amp; Sea</title><desc>d</desc></programme>
<programme start="20250101000000" stop="20250101010000" channel="A.x"><title>Old</title></programme></tv>"""
        val from = XmltvParser.time("20261228000000 +0000")
        val g = XmltvParser.parse(x.byteInputStream(), from, from + 86_400_000)
        assertEquals("Rail & Sea", g["a.x"]!!.single().title)
        assertEquals(g["a.x"], g["alpha"])
        assertEquals(XmltvParser.time("20261228020000"), g["a.x"]!![0].start)
    }

    @Test fun guideRowFillsWindow() {
        val r = GuideLayout.row(listOf(Programme(0, 15, "a"), Programme(20, 40, "b"), Programme(35, 90, "c")), 10, 60)
        assertEquals(listOf("a", null, "b", "c"), r.map { it.programme?.title })
        assertEquals(10L, r.first().start); assertEquals(60L, r.last().stop)
        r.zipWithNext { x, y -> assertEquals(x.stop, y.start) }
    }

    @Test fun hidingAGroupLeavesOtherSourcesAlone() {
        fun c(s: String, g: String, n: String) = Channel(sourceId = s, category = g, name = n)
        val all = listOf(c("a", "News", "1"), c("a", "Kids", "2"), c("b", "News", "3"), c("a", "News", "4"), c("a", "", "5"))
        assertEquals(listOf("News" to 2, "Kids" to 1, "News" to 1, "" to 1), Groups.of(all).map { it.name to it.count })
        assertEquals(listOf("2", "3", "5"), Groups.visible(all, setOf("a|News")).map { it.name })
        assertEquals(all, Groups.visible(all, emptySet()))
    }

    @Test fun urls() {
        assertEquals(UrlCheck.Ok("http://h.example:8080"), checkServerUrl(" http://h.example:8080/player_api.php?username=x ", SourceKind.XTREAM))
        assertTrue(checkServerUrl("h.example", SourceKind.XTREAM) is UrlCheck.Bad)
        assertTrue(checkServerUrl("http://bad host", SourceKind.XTREAM) is UrlCheck.Bad)
    }

    @Test fun guideTextDecoding() {
        assertEquals("News", XtreamClient.decode("TmV3cw=="))
        assertEquals("Plain text here", XtreamClient.decode("Plain text here"))
        assertEquals("Caf\u00e9", XtreamClient.decode("Q2Fmw6k="))
    }

    @Test fun shortEpg() {
        val s = SourceSession(src(ep("a")), Fake())
        assertEquals(Programme(100_000, 200_000, "News"), s.programmes(s.loadChannels()[0]).single())
    }

    @Test fun realHttp() {
        val zipped = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write("hi".toByteArray()) } }.toByteArray()
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                while (!server.isClosed) runCatching {
                    server.accept().use { c ->
                        val lines = c.getInputStream().bufferedReader()
                        val path = lines.readLine().split(" ")[1]
                        while (lines.readLine().isNotEmpty()) Unit
                        val (head, body) = when (path) {
                            "/go" -> "302 Found\r\nLocation: /ok" to ByteArray(0)
                            "/ok" -> "200 OK" to zipped
                            else -> "403 Forbidden" to ByteArray(0)
                        }
                        c.getOutputStream().run {
                            write("HTTP/1.1 $head\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(body)
                            flush()
                        }
                    }
                }
            }
            val base = "http://127.0.0.1:${server.localPort}"
            assertEquals("hi", HttpFetcher().open("$base/go").reader().readText())
            assertThrows(LoginRejectedException::class.java) { HttpFetcher().open("$base/no") }
        }
    }
}
