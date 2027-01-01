package app.steadycast.player.core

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
        Source("s", "Home", kind, "user", "pa ss", "", back, endpoints = e.toList())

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
                "get_live_streams" in url -> """[{"num":1,"name":"Alpha","stream_id":$id,"category_id":"3","epg_channel_id":null,"tv_archive":1,"tv_archive_duration":"3","stream_icon":"http://l/x.png","extra":{"a":[1]}},{"num":"2","name":"Beta","stream_id":"8","category_id":9}]"""
                "get_short_epg" in url -> """{"epg_listings":[{"title":"TmV3cw==","description":"","start_timestamp":"100","stop_timestamp":200}]}"""
                host in refuse -> """{"user_info":{"auth":0}}"""
                else -> """{"user_info":{"auth":1,"status":"Active","active_cons":"1","max_connections":"2","allowed_output_formats":["m3u8","ts"]},"server_info":{"timezone":"America/Chicago"}}"""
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

    private fun guide(body: String, head: String = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>") = "$head<tv>$body</tv>"
    private fun programme(title: String, hour: Int = 1) = """<programme start="202612280${hour}0000" stop="202612280${hour + 1}0000" channel="a"><title>$title</title></programme>"""
    private fun titles(x: ByteArray, onCut: () -> Unit = { fail("Should have read all of it") }): List<String> {
        val from = XmltvParser.time("20261228000000 +0000")
        return XmltvParser.parse(x.inputStream(), from, from + 86_400_000, onCut)["a"].orEmpty().map { it.title }
    }

    @Test fun guideWithMistakesIsStillRead() {
        fun one(title: String) = titles(guide(programme(title) + programme("After", 2)).toByteArray()).also { assertEquals("After", it[1]) }[0]
        assertEquals("Rail & Sea", one("Rail & Sea"))
        assertEquals("R&B; A&E", one("R&B; A&E"))
        assertEquals("Caf&eacute;", one("Caf&eacute;"))
        assertEquals("Tom < Jerry", one("Tom < Jerry"))
        assertEquals("Bell", one("Be\u0007l\u0000l&#7;&#x0;"))
        assertEquals("\uD83D\uDE00 \u00E9\u00E9 <&>\"'", one("\uD83D\uDE00 &#233;&#xE9; &lt;&amp;&gt;&quot;&apos;"))
        assertEquals("a & b &amp; < c ]] d & e", one("<![CDATA[a & b &amp; < c ]] d]]> & e"))
        // Long enough for a mistake to fall across every edge of the reader's buffer.
        val long = (0 until 9_000).joinToString("") { "a&b &amp; <" + " " }
        assertEquals((0 until 9_000).joinToString("") { "a&b & < " }.trim(), one(long))
    }

    @Test fun guideInOtherEncodings() {
        assertEquals(listOf("Caf\u00E9"), titles(guide(programme("Caf\u00E9"), "<?xml version='1.0' encoding='ISO-8859-1'?>").toByteArray(Charsets.ISO_8859_1)))
        assertEquals(listOf("Caf\uFFFD!"), titles(guide(programme("Caf\u00E9!")).toByteArray(Charsets.ISO_8859_1)))
        assertEquals(listOf("Caf\u00E9"), titles(guide(programme("Caf\u00E9"), "<?xml version=\"1.0\" encoding=\"UTF-16\"?>").toByteArray(Charsets.UTF_16)))
        assertEquals(listOf("A"), titles("\uFEFF\n ${guide(programme("A"))}".toByteArray()))
    }

    @Test fun damagedGuideKeepsWhatCameBefore() {
        var cuts = 0
        assertEquals(listOf("A"), titles(guide(programme("A") + "</oops>" + programme("B", 2)).toByteArray()) { cuts++ })
        assertEquals(listOf("A"), titles(guide(programme("A") + programme("B", 2)).substringBefore("B").toByteArray()) { cuts++ })
        val zipped = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(guide(programme("A") + (0..4_000).joinToString("") { programme("${it * 7919}", 2) }).toByteArray()) } }.toByteArray()
        val from = XmltvParser.time("20261228000000 +0000")
        val half = XmltvParser.parse(maybeGunzip(zipped.copyOf(zipped.size / 2).inputStream()), from, from + 86_400_000) { cuts++ }
        assertEquals("A", half["a"]!!.first().title)
        assertEquals(3, cuts)
        assertThrows(IOException::class.java) { titles("Not found".toByteArray()) }
        assertThrows(IOException::class.java) { titles("<html><p>Not found</html>".toByteArray()) }
    }

    @Test fun subscriptionEnds() {
        val day = 86_400_000L
        assertEquals(1_800_000_000_000L, Expiry.parse("1800000000")); assertEquals(1_800_000_000_000L, Expiry.parse("1800000000000"))
        for (none in listOf(null, "", "0", "null", "Unlimited")) assertNull(Expiry.parse(none))
        assertEquals(listOf("has expired", "expires in less than a day", "expires in 1 day", "expires in 7 days", null), listOf(-1L, 0L, day, 7 * day, 8 * day).map { Expiry.warning(50 * day + it, 50 * day) })

        // "a" and "b" share a login, "c" has its own, which has run out.
        val asked = ArrayList<String>()
        val s = SourceSession(src(ep("a"), ep("b"), ep("c", "other", "x")), { url ->
            if ("action" !in url) asked += url
            when {
                "action" in url -> "[]"
                "username=other" in url -> """{"user_info":{"auth":1,"status":"Expired","exp_date":"1000"}}"""
                else -> """{"user_info":{"auth":1,"status":"Active","exp_date":"1800000000"}}"""
            }.byteInputStream()
        }) { 1_700_000_000_000 }
        s.loadChannels(); s.checkExpiry()
        assertEquals(listOf(1_800_000_000_000, 1_800_000_000_000, 1_000_000), s.source.endpoints.map { s.expires(it) })
        assertEquals(listOf(false, false, true), s.source.endpoints.map { s.pool.status(it.id).expired })
        assertEquals("Only what wasn't known is asked", 2, asked.size)
        s.pool.markDown("a"); assertNotNull(s.expires(s.source.endpoints[0]))

        assertEquals(Triple("http://h:80", "me", "a b"), SourceSession.loginIn("http://h:80/get.php?username=me&password=a%20b&type=m3u_plus"))
        for (no in listOf("http://h/list.m3u", "http://h/get.php?username=me", "file:/get.php?username=a&password=b")) assertNull(SourceSession.loginIn(no))
        val link = Source("s", "Home", SourceKind.M3U, endpoints = listOf(Endpoint("a", "a", "http://h/get.php?username=me&password=x")))
        val m = SourceSession(link, { url -> (if ("player_api" in url) """{"user_info":{"auth":1,"status":"Active","exp_date":1800000000}}""" else "#EXTM3U\n#EXTINF:-1,A\nhttp://h/a").byteInputStream() })
        m.loadChannels(); m.checkExpiry()
        assertEquals(1_800_000_000_000, m.expires(link.endpoints[0]))
    }

    @Test fun groupsInAnOrderOfYourOwn() {
        assertEquals("What's hidden stays put", listOf("c", "HIDDEN", "a", "b"), Lineup.moveAmong(listOf("a", "HIDDEN", "b", "c"), listOf("a", "b", "c"), "c", 0))
        assertEquals(listOf("a", "b", "HIDDEN", "c"), Lineup.moveAmong(listOf("b", "a", "HIDDEN", "c"), listOf("b", "a", "c"), "a", 0))
        fun c(g: String, n: String) = Channel(sourceId = "s", category = g, name = n)
        val all = listOf(c("News", "1"), c("Kids", "2"), c("New", "3"), c("News", "4"))
        assertEquals("Groups nobody placed go last", listOf("2", "1", "4", "3"), Lineup.ordered(all, listOf("Kids", "Gone", "News")) { it.category }.map { it.name })
        assertEquals(all, Lineup.ordered(all, emptyList()) { it.category })
    }

    @Test fun whenBackupsAreDue() {
        val day = BackupPlan.DAY
        val p = BackupPlan(every = 3, password = "secret")
        assertTrue(p.due(10 * day))
        assertFalse(p.copy(every = 0).due(10 * day)); assertFalse(p.copy(password = "").due(10 * day))
        assertFalse(p.copy(madeAt = 8 * day).due(10 * day)); assertTrue(p.copy(madeAt = 7 * day).due(10 * day))
        val failed = p.copy(problem = "No", triedAt = 10 * day)
        assertFalse("Waits an hour", failed.due(10 * day + 60_000)); assertTrue(failed.due(10 * day + BackupPlan.HOUR))
        assertTrue("The clock was wrong", p.copy(madeAt = 99 * day).due(10 * day))
    }

    @Test fun savedCopies() {
        val dir = java.nio.file.Files.createTempDirectory("copies").toFile()
        val main = java.io.File(dir, "config")
        var broken = false
        val copies = SavedCopies(main)
        fun load() = copies.load(main.readBytes(), { b -> if (broken) throw IOException() else String(b).also { require(it.startsWith("v")) } }, { it == "v" })?.let { it.value to it.fromCopy }
        main.writeText("v one"); assertEquals("v one" to false, load())
        main.writeText("damaged"); assertEquals("The last good one", "v one" to true, load())
        // Nothing can be read, and something gets saved before it can be again.
        main.writeText("v two"); assertEquals("v two" to false, load())
        broken = true; assertNull(load())
        copies.setAside(); main.writeText("v")
        assertNull(load()); copies.setAside(); main.writeText("v")
        broken = false
        assertEquals("Comes back instead of the blank one", "v two" to true, load())
        // Adding servers again means the old ones aren't wanted.
        main.writeText("v three"); assertEquals("v three" to false, load())
        main.writeText("v"); assertEquals("Removing them all doesn't bring old ones back", "v" to false, load())
        dir.deleteRecursively()
    }

    @Test fun guideRowFillsWindow() {
        val r = GuideLayout.row(listOf(Programme(0, 15, "a"), Programme(20, 40, "b"), Programme(35, 90, "c")), 10, 60)
        assertEquals(listOf("a", null, "b", "c"), r.map { it.programme?.title })
        assertEquals(10L, r.first().start); assertEquals(60L, r.last().stop)
        r.zipWithNext { x, y -> assertEquals(x.stop, y.start) }
    }

    @Test fun theCurrentProgramComesFirst() {
        val guide = listOf(Programme(0, 15, "over"), Programme(15, 40, "on now"), Programme(40, 90, "next"))
        assertEquals(listOf("on now", "next"), GuideLayout.currentRow(guide, 0, 60, 20).map { it.programme?.title })
        assertEquals(0L to 40L, GuideLayout.currentRow(guide, 0, 60, 20)[0].let { it.start to it.stop })
        assertEquals(listOf("over", "on now", "next"), GuideLayout.currentRow(guide, 0, 60, 10).map { it.programme?.title })
        assertEquals(listOf(null, "next"), GuideLayout.currentRow(listOf(guide[0], guide[2]), 0, 60, 20).map { it.programme?.title })
        assertEquals(1, GuideLayout.currentRow(emptyList(), 0, 60, 20).size)
    }

    @Test fun hidingAGroupLeavesOtherSourcesAlone() {
        fun c(s: String, g: String, n: String) = Channel(sourceId = s, category = g, name = n)
        val all = listOf(c("a", "News", "1"), c("a", "Kids", "2"), c("b", "News", "3"), c("a", "News", "4"), c("a", "", "5"))
        assertEquals(listOf("News" to 2, "Kids" to 1, "News" to 1, "" to 1), Groups.of(all).map { it.name to it.count })
        assertEquals(listOf("2", "3", "5"), Groups.visible(all, setOf("a|News")).map { it.name })
        assertEquals(all, Groups.visible(all, emptySet()))
    }

    @Test fun xtreamCatchUpUsesServerTimeAndFailsOver() {
        val s = SourceSession(src(ep("a"), ep("b")), Fake())
        val ch = s.loadChannels()[0]
        assertEquals(3, ch.catchupDays)
        assertEquals("http://l/x.png", ch.logo)
        val start = XmltvParser.time("20261228020000 +0000")
        val span = Span(start, start + 90 * 60_000)
        val tried = mutableSetOf<String>()
        assertEquals("http://a/timeshift/user/pa%20ss/90/2026-12-27:20-00/7.m3u8", s.nextTarget(ch, tried, span)!!.url)
        assertTrue(s.nextTarget(ch, tried, span)!!.url.startsWith("http://b/timeshift/"))
    }

    @Test fun formatCanBeForced() {
        val s = SourceSession(src(ep("a")).copy(output = StreamFormat.TS), Fake())
        assertTrue(s.nextTarget(s.loadChannels()[0], mutableSetOf())!!.url.endsWith("/7.ts"))
    }

    @Test fun m3uCatchUp() {
        val c = M3uParser.parse("""#EXTM3U catchup="append" catchup-source="?s={utc}&d={duration}" catchup-days="2"
#EXTINF:-1 tvg-logo="http://l/a.png",A
http://h/a
#EXTINF:-1 catchup="default" catchup-source="http://h/b-${'$'}{start}-{Y}{m}{d}-{x}.ts",B
http://h/b
#EXTINF:-1 catchup="shift",C
http://h/c?t=1
""".byteInputStream(), "s").channels
        val span = Span(1_000_000, 1_060_000)
        assertEquals("http://h/a?s=1000&d=60", Archive.m3uUrl(c[0], span, 2_000_000))
        assertEquals("http://h/b-1000-19700101-{x}.ts", Archive.m3uUrl(c[1], span, 2_000_000))
        assertEquals("http://h/c?t=1&utc=1000&lutc=2000", Archive.m3uUrl(c[2], span, 2_000_000))
        assertEquals("http://l/a.png", c[0].logo)
        val now = 10 * 86_400_000L
        assertTrue(Archive.available(c[0], Programme(now - 86_400_000, now, "x"), now))
        assertFalse(Archive.available(c[0], Programme(now - 3 * 86_400_000L, now, "x"), now))
        assertFalse(Archive.available(c[0], Programme(now + 1, now + 2, "x"), now))
    }

    @Test fun lineup() {
        fun c(k: String, n: Int, g: String = "G") = Channel(key = "s|$k", sourceId = "s", number = n, name = k, category = g)
        val all = listOf(c("b", 3), c("A", 2), c("c", 1, "H"))
        assertEquals(listOf("A", "b", "c"), Lineup.build(all, emptySet(), emptySet(), SortBy.NAME).map { it.name })
        assertEquals(listOf("c", "A"), Lineup.build(all, emptySet(), setOf("s|b"), SortBy.NUMBER).map { it.name })
        assertEquals(listOf("b", "A"), Lineup.build(all, setOf("s|H"), emptySet(), SortBy.PLAYLIST).map { it.name })
        assertEquals(listOf("b", "Mine", "c"), Lineup.rename(all, mapOf("s|A" to "Mine")).map { it.name })
        assertEquals(emptySet<String>(), Lineup.newGroups(setOf("s|G"), setOf("t|G"), "s"))
        assertEquals(setOf("s|H"), Lineup.newGroups(setOf("s|G", "s|H"), setOf("s|G"), "s"))
    }

    @Test fun frameRates() {
        val tv = listOf(23.976f, 24f, 50f, 59.94f, 60f)
        assertEquals(50f, FrameRate.best(25f, tv)); assertEquals(24f, FrameRate.best(24f, tv))
        assertEquals(59.94f, FrameRate.best(29.97f, tv)); assertNull(FrameRate.best(-1f, tv)); assertNull(FrameRate.best(25f, listOf(60f)))
    }

    @Test fun backupNeedsItsPassword() {
        val sealed = Backup.seal("secret login".toByteArray(), "right")
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("login"))
        assertEquals("secret login", String(Backup.open(sealed, "right")!!))
        assertNull(Backup.open(sealed, "wrong")); assertNull(Backup.open("junk".toByteArray(), "right"))
    }

    @Test fun settingsSurviveSavingAndUpgrades() {
        val g = com.google.gson.Gson()
        val s = Settings(remote = mapOf(RemoteButton.LEFT to PlayerAction.GUIDE), theme = ThemeName.NAVY)
        assertEquals(s, g.fromJson(g.toJson(s), Settings::class.java))
        val old = g.fromJson("{\"guideHours\":3}", Settings::class.java)
        assertEquals(Settings(guideHours = 3), old)
        assertEquals(PlayerAction.CHANNELS, old.action(RemoteButton.LEFT)); assertEquals(PlayerAction.GUIDE, s.action(RemoteButton.LEFT))
        assertEquals(GuideAction.GROUPS, old.guideAction(RemoteButton.LEFT))
        val keys = Settings(keys = mapOf(183 to PlayerAction.RECORD), guideKeys = mapOf(183 to GuideAction.NOW), prefixes = listOf("US:"))
        assertEquals(keys, g.fromJson(g.toJson(keys), Settings::class.java))
    }

    @Test fun channelNamesLoseTheirClutter() {
        fun clean(name: String, front: String, back: String = "") =
            ChannelNames.clean(listOf(Channel(key = "s|k", name = name)), ChannelNames.parse(front), ChannelNames.parse(back)).single().name
        assertEquals("CNN", clean("US: CNN HD", "US:", "HD"))
        assertEquals("FOX 32 Chicago", clean("US| FOX 32 Chicago", "UK:, US|"))
        assertEquals("CNN", clean("us : CNN", "US"))
        assertEquals("A word isn't a prefix", "USA Network", clean("USA Network", "US"))
        assertEquals("ESPN 2", clean("US: VIP: ESPN 2 FHD [HD]", "VIP:, US:", "[HD], FHD"))
        assertEquals("WHD", clean("WHD", "", "HD"))
        assertEquals("Never blank", "US: HD", clean("US: HD", "US:", "HD"))
        val same = listOf(Channel(key = "s|a", name = "US: CNN"))
        assertEquals("s|a", ChannelNames.clean(same, listOf("US:"), emptyList()).single().key)
        assertSame(same, ChannelNames.clean(same, emptyList(), emptyList()))

        val list = listOf("US: CNN HD", "US: ESPN FHD", "US| FOX", "[UK] BBC One HD", "|CA| CTV", "Harbor 5", "UK - Sky \u1D34\u1D30", "Northline News")
        assertEquals(listOf("US:" to 2, "US|" to 1, "[UK]" to 1, "|CA|" to 1, "UK -" to 1), ChannelNames.prefixesIn(list))
        assertEquals(listOf("HD" to 2, "FHD" to 1, "\u1D34\u1D30" to 1), ChannelNames.suffixesIn(list))
        assertEquals(listOf("CTV", "Sky"), ChannelNames.clean(listOf(list[4], list[6]).map { Channel(name = it) }, listOf("|CA|", "UK -"), listOf("\u1D34\u1D30")).map { it.name })
    }

    /** The defaults are TiviMate's, so check them all against its own list. */
    @Test fun usualButtons() {
        val s = Settings()
        val expected = mapOf(
            RemoteButton.OK to (GuideAction.WATCH to PlayerAction.INFO), RemoteButton.HOLD_OK to (GuideAction.MENU to PlayerAction.MENU),
            RemoteButton.LEFT to (GuideAction.GROUPS to PlayerAction.CHANNELS), RemoteButton.HOLD_LEFT to (GuideAction.PAST to PlayerAction.CHANNELS_SMALL),
            RemoteButton.RIGHT to (GuideAction.LATER to PlayerAction.LAST_CHANNEL), RemoteButton.HOLD_RIGHT to (GuideAction.LATER_BY_DAY to PlayerAction.DESCRIPTION),
            RemoteButton.UP to (GuideAction.ROW_UP to PlayerAction.NEXT_CHANNEL), RemoteButton.DOWN to (GuideAction.ROW_DOWN to PlayerAction.PREVIOUS_CHANNEL),
            RemoteButton.HOLD_UP to (GuideAction.ROW_UP to PlayerAction.HISTORY), RemoteButton.HOLD_DOWN to (GuideAction.ROW_DOWN to PlayerAction.SEARCH),
            RemoteButton.CHANNEL_UP to (GuideAction.PAGE_UP to PlayerAction.NEXT_INFO), RemoteButton.CHANNEL_DOWN to (GuideAction.PAGE_DOWN to PlayerAction.PREVIOUS_INFO),
            RemoteButton.PLAY to (GuideAction.DESCRIPTION to PlayerAction.PAUSE), RemoteButton.HOLD_BACK to (GuideAction.FULL_SCREEN to PlayerAction.STOP),
        )
        expected.forEach { (b, want) -> assertEquals(b.label, want, s.guideAction(b) to s.action(b)) }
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
