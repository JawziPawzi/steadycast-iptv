package app.steadycast.player.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class FilmsAndRecordingTest {
    private fun ep(id: String, u: String = "", p: String = "") = Endpoint(id, id, "http://$id", u, p)
    private fun src(vararg e: Endpoint, kind: SourceKind = SourceKind.XTREAM) = Source("s", "Home", kind, "user", "pw", endpoints = e.toList())

    /** [ids] offsets every id on a host, the way a second account would number things differently. */
    private class Fake(val down: Set<String> = emptySet(), val ids: Map<String, Int> = emptyMap()) : Fetcher {
        override fun open(url: String): InputStream {
            val host = url.substringAfter("//").substringBefore("/")
            if (host in down) throw IOException("down")
            val n = ids[host] ?: 0
            return when {
                "get_vod_categories" in url -> """[{"category_id":"1","category_name":"Drama"}]"""
                "get_series_categories" in url -> "[]"
                "get_vod_streams" in url -> """[{"name":"The Long Platform (2021)","stream_id":${10 + n},"stream_icon":"http://l/p.jpg","rating":"7.5","added":"1700000000","category_id":"1","container_extension":"mkv"},{"name":"No Extras","stream_id":"${11 + n}","rating":null,"category_id":null}]"""
                "get_vod_info" in url && "vod_id=11" in url -> """{"info":[],"movie_data":{"container_extension":"mp4"}}"""
                "get_vod_info" in url -> """{"info":{"plot":"A train is late.","cast":"A, B","genre":"Drama","releasedate":"2021-03-04","duration_secs":5400,"backdrop_path":["http://l/b.jpg"]},"movie_data":{"container_extension":"mkv"}}"""
                "get_series_info" in url -> """{"seasons":[],"info":{"plot":"Boats.","releaseDate":"2019"},"episodes":{"2":[{"id":"${31 + n}","episode_num":1,"title":"Harbor Lights - S02E01 - Return","container_extension":"mp4","season":2,"info":[]}],"1":[{"id":"${22 + n}","episode_num":"2","title":"Two","container_extension":"mkv","info":{"duration_secs":1500}},{"id":${21 + n},"episode_num":1,"title":"One","container_extension":"mkv"}]}}"""
                "get_series" in url -> """[{"name":"Harbor Lights","series_id":${5 + n},"cover":"","category_id":"9","last_modified":"1"}]"""
                else -> """{"user_info":{"auth":1,"status":"Active"}}"""
            }.byteInputStream()
        }
    }

    @Test fun moviesLoadAndFailOver() {
        val s = SourceSession(src(ep("a"), ep("b")), Fake(down = setOf("a")))
        val all = s.films(FilmKind.MOVIE)
        assertEquals("Drama", all[0].category); assertEquals("", all[1].category)
        assertEquals(7.5f, all[0].rating); assertEquals(1_700_000_000_000, all[0].added)
        assertEquals("s|movie:Drama", all[0].groupKey)
        val d = s.details(all[0])
        assertEquals("A train is late.", d.plot); assertEquals(5400, d.seconds); assertEquals("http://l/b.jpg", d.backdrop)
        assertEquals("Empty info comes as a list", "", s.details(all[1]).plot)
        assertEquals("http://b/movie/user/pw/10.mkv", s.nextTarget(Film.movie(all[0]), mutableSetOf("a"))!!.url)
        assertEquals("http://b/movie/user/pw/11.mp4", s.nextTarget(Film.movie(all[1]), mutableSetOf("a"))!!.url)
    }

    @Test fun episodesOnAnotherAccountAreFoundByNumber() {
        val s = SourceSession(src(ep("a"), ep("b", "other", "x")), Fake(ids = mapOf("b" to 100)))
        val show = s.films(FilmKind.SERIES).single()
        val d = s.details(show)
        assertEquals(listOf(1, 2), d.seasons)
        assertEquals(listOf("One", "Two", "Return"), d.episodes.map { it.title })
        val film = Film.episode(show, d.episodes[1])
        val tried = mutableSetOf<String>()
        assertEquals("http://a/series/user/pw/22.mkv", s.nextTarget(film, tried)!!.url)
        assertEquals("http://b/series/other/x/122.mkv", s.nextTarget(film, tried)!!.url)
        assertNull(s.nextTarget(film, tried))
    }

    @Test fun aServerWithoutFilmsStaysHealthy() {
        val s = SourceSession(src(ep("a")), Fetcher { """{"user_info":{"auth":1}}""".byteInputStream() })
        assertEquals(emptyList<FilmItem>(), s.films(FilmKind.MOVIE))
        assertEquals(Health.READY, s.pool.status("a").health)
    }

    @Test fun playlistsAreSplitIntoChannelsAndFilms() {
        val f = Fetcher { url -> """#EXTM3U
#EXTINF:-1 group-title="News",Alpha
$url/live/1.ts
#EXTINF:-1 group-title="Films" tvg-logo="p.jpg",Rail
$url/m/1.mp4?t=1
#EXTINF:-1 group-title="Shows",Harbor Lights S01 E02 The Storm
$url/series/2
#EXTINF:-1 group-title="Shows",Harbor Lights S01E01
$url/s/1.mkv
#EXTINF:-1,Beta
$url/2.m3u8
""".byteInputStream() }
        val s = SourceSession(src(ep("a"), ep("b"), kind = SourceKind.M3U), f)
        assertEquals(listOf("Alpha" to 1, "Beta" to 2), s.loadChannels().map { it.name to it.number })
        val movie = s.films(FilmKind.MOVIE).single()
        assertEquals("Films", movie.category)
        val tried = mutableSetOf("a")
        assertEquals("http://b/m/1.mp4?t=1", s.nextTarget(Film.movie(movie), tried)!!.url)
        val show = s.films(FilmKind.SERIES).single()
        val list = s.details(show).episodes
        assertEquals(listOf("" to 1, "The Storm" to 2), list.map { it.title to it.number })
        assertEquals("http://b/series/2", s.nextTarget(Film.episode(show, list[1]), mutableSetOf("a"))!!.url)
    }

    @Test fun episodeNames() {
        assertEquals("Show" to 12, Films.episodeIn("Show.S02E12.mkv")!!.let { it.first to it.second.number })
        assertNull(Films.episodeIn("Apollo S5 Launch")); assertNull(Films.episodeIn("S01E01"))
    }

    @Test fun pickingUpASeries() {
        val show = FilmItem(key = "k", kind = FilmKind.SERIES)
        val all = listOf(Episode(season = 0, number = 1), Episode(season = 1, number = 1), Episode(season = 1, number = 2), Episode(season = 2, number = 1))
        assertEquals(all[1], Films.upNext(show, all, emptyMap()))
        val part = mapOf("k|1x2" to Progress(60_000, 1_000_000, 5), "k|1x1" to Progress(999_000, 1_000_000, 2))
        assertEquals(all[2], Films.upNext(show, all, part))
        assertEquals(all[3], Films.upNext(show, all, part + ("k|1x2" to Progress(990_000, 1_000_000, 6))))
        assertNull(Films.after(all, all[3]))
        assertTrue(part.getValue("k|1x2").started); assertFalse(part.getValue("k|1x1").started)
    }

    @Test fun channelOrder() {
        fun c(k: String, g: String) = Channel(key = k, sourceId = "s", name = k, category = g)
        val all = listOf(c("a", "N"), c("x", "K"), c("b", "N"), c("y", "K"), c("c", "N"))
        assertEquals(listOf("c", "x", "a", "y", "b"), Lineup.arrange(all, mapOf("s|N" to listOf("c", "a", "gone"))).map { it.key })
        assertEquals(all, Lineup.arrange(all, emptyMap()))
        assertEquals(listOf("b", "a", "c"), Lineup.move(listOf("a", "b", "c"), "a", 1))
        assertEquals(listOf("b", "c", "a"), Lineup.move(listOf("a", "b", "c"), "a", 99))
    }

    @Test fun hlsPlaylists() {
        val m = HlsPlaylist.parse("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100,CODECS=\"a,b\"\nlow/x.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=900\n/hi.m3u8?t=1\n", "http://h/live/a.m3u8")
        assertEquals(listOf("http://h/live/low/x.m3u8", "http://h/hi.m3u8?t=1"), m.variants.map { it.url })
        val p = HlsPlaylist.parse("#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXT-X-MEDIA-SEQUENCE:7\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\",IV=0x01\n#EXTINF:4,\n1.ts\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:4,\n2.ts\n#EXT-X-ENDLIST", "http://h/a/b.m3u8")
        assertEquals(listOf(7L, 8L), p.segments.map { it.number })
        assertEquals(1.toByte(), p.segments[0].key!!.iv!![15]); assertNull(p.segments[1].key); assertTrue(p.ended && p.simple)
        assertFalse(HlsPlaylist.parse("#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",URI=\"a.m3u8\"", "http://h/").simple)
    }

    private fun packets(n: Int, fill: Int) = ByteArray(188 * n) { if (it % 188 == 0) 0x47 else fill.toByte() }

    @Test fun joinsHlsPiecesAndDecryptsThem() {
        val key = ByteArray(16) { it.toByte() }
        val sealed = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(ByteArray(16).also { it[15] = 4 })); doFinal(packets(2, 4))
        }
        var loads = 0
        val f = object : Fetcher {
            override fun open(url: String): InputStream = openAt(url).stream
            override fun openAt(url: String): Opened = when (url) {
                "http://a/live.m3u8" -> openAt("http://cdn/x/live.m3u8")
                "http://cdn/x/live.m3u8" -> Opened(
                    (if (loads++ == 0) "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:1\n1.ts\n2.ts\n3.ts\n"
                    else "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:2\n2.ts\n3.ts\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n4.ts\n#EXT-X-ENDLIST\n").byteInputStream(), url)
                "http://cdn/x/key" -> Opened(key.inputStream(), url)
                "http://cdn/x/4.ts" -> Opened(sealed.inputStream(), url)
                else -> Opened(packets(2, url.substringAfterLast('/').first() - '0').inputStream(), url)
            }
        }
        val out = ByteArrayOutputStream()
        val feed = LiveFeed.open(f, "http://a/live.m3u8")!!
        assertTrue(feed.isTs && feed.oneQuality)
        feed.pump(out::write)
        assertArrayEquals(packets(2, 1) + packets(2, 2) + packets(2, 3) + packets(2, 4), out.toByteArray())
    }

    @Test fun appFetcherKeepsRedirectsAndReadsFiles() {
        val http = object : Fetcher {
            override fun open(url: String): InputStream = openAt(url).stream
            override fun openAt(url: String) = Opened("x".byteInputStream(), "http://cdn/after")
        }
        assertEquals("http://cdn/after", AppFetcher(http).openAt("http://a").url)
        val f = File.createTempFile("my list", ".m3u").apply { writeText("#EXTM3U"); deleteOnExit() }
        assertEquals("#EXTM3U", AppFetcher(http).open(f.toURI().toString()).reader().readText())
        assertEquals("", HlsPlaylist.parse("#EXTM3U\n#EXTINF:1,\nfile:///data/secret\n", "http://h/a").segments.single().url)
    }

    @Test fun feedTellsStreamsApart() {
        val ts = ByteArray(50) + packets(10, 1)
        assertNotNull("Joined partway through a packet", LiveFeed.open({ ts.inputStream() }, "http://a"))
        assertNull("Not a format that can be cut", LiveFeed.open({ ByteArray(5000).inputStream() }, "http://a"))
        assertThrows(IOException::class.java) { LiveFeed.open({ ByteArray(0).inputStream() }, "http://a") }
    }

    private fun <T> inFolder(use: (File) -> T): T = Files.createTempDirectory("t").toFile().let { d -> try { use(File(d, "live")) } finally { d.deleteRecursively() } }

    @Test fun bufferRewindsAndForgets() = inFolder { dir ->
        var t = 0L
        val b = LiveBuffer(dir, limitMs = 10_000, limitBytes = 1_000_000, pieceSize = 1880) { t }
        for (i in 1..30) { t = i * 1_000L; packets(5, i).let { b.write(it, 0, it.size) } }
        assertTrue("Old parts are dropped", dir.listFiles()!!.size in 5..7)
        assertTrue(b.range()!!.first in 18_000L..20_000L); assertEquals(30_000L, b.range()!!.last)
        val got = ByteArray(188)
        val r = b.readerAt(25_500)
        assertEquals(25_000L, r.time)
        assertEquals(188, r.read(got, 0, 188)); assertEquals(0x47.toByte(), got[0]); assertEquals(25.toByte(), got[1])
        // Asking for something already gone gives the oldest part that's left.
        b.readerAt(1_000).read(got, 0, 188)
        assertTrue(got[1] in 18..20)
        b.finish()
        var n = 0
        while (true) { val k = r.read(got, 0, 188); if (k < 0) break; n += k }
        assertEquals(188 * (5 * 6 - 1), n)
        b.close()
        assertFalse(dir.exists()); assertEquals(-1, r.read(got, 0, 188))
    }

    @Test fun bufferReaderWaitsForMore() = inFolder { dir ->
        val b = LiveBuffer(dir, 60_000, 1_000_000)
        val r = b.readerAt(0)
        thread { Thread.sleep(150); b.write(byteArrayOf(1, 2, 3), 0, 3) }
        assertEquals(3, r.read(ByteArray(10), 0, 10))
        b.close()
    }

    @Test fun recordingMovesToTheNextServerAndStopsOnTime() {
        var t = 0L
        val f = Fetcher { url ->
            when {
                "get_live_streams" in url -> """[{"num":1,"name":"Alpha","stream_id":7}]""".byteInputStream()
                "get_live_categories" in url -> "[]".byteInputStream()
                "player_api" in url -> """{"user_info":{"auth":1,"status":"Active"}}""".byteInputStream()
                // The first server drops after a moment. The second goes on for ever.
                url.startsWith("http://a/") -> packets(20, 1).inputStream()
                else -> object : InputStream() {
                    var i = 0
                    override fun read() = if (i++ % 188 == 0) 0x47 else 2
                    override fun read(b: ByteArray, off: Int, len: Int): Int { t += 1_000; for (k in 0 until len) b[off + k] = read().toByte(); return len }
                }
            }
        }
        val s = SourceSession(src(ep("a"), ep("b")), f) { t }
        val c = s.loadChannels()[0]
        val parts = ArrayList<ByteArrayOutputStream>()
        var bytes = 0L
        RecordJob(s, f, c, { 60_000 }, { t }, { t += it }).run({ ext -> assertEquals("ts", ext); ByteArrayOutputStream().also { parts += it } }) { bytes += it }
        assertEquals(2, parts.size)
        assertArrayEquals(packets(20, 1), parts[0].toByteArray()); assertEquals(2.toByte(), parts[1].toByteArray()[1])
        assertEquals(bytes, parts.sumOf { it.size() }.toLong()); assertTrue(t in 60_000..70_000)
    }

    @Test fun recordingGivesUpAtItsEndAndOnAFullDisk() {
        var t = 0L
        val down = Fetcher { throw IOException("down") }
        val s = SourceSession(src(ep("a")), down) { t }
        RecordJob(s, down, Channel(key = "s|x", streamId = "1"), { 100_000 }, { t }, { t += it }).run({ fail(); throw IOException() }) {}
        assertTrue(t in 100_000..101_000)
        val good = Fetcher { packets(20, 1).inputStream() }
        t = 0
        assertThrows(StorageException::class.java) { RecordJob(SourceSession(src(ep("a")), good) { t }, good, Channel(streamId = "1"), { 100_000 }, { t }, { t += it }).run({ throw IOException("full") }) {} }
    }

    @Test fun scheduleAfterARestart() {
        fun r(id: String, a: Long, b: Long, s: RecordingState, vararg f: String) = Recording(id, "s", start = a, stop = b, state = s, files = f.toList())
        val all = listOf(
            r("on", 0, 100, RecordingState.RECORDING, "f"), r("cut", 0, 10, RecordingState.RECORDING, "f"),
            r("missed", 0, 10, RecordingState.SCHEDULED), r("later", 80, 200, RecordingState.SCHEDULED), r("done", 0, 5, RecordingState.DONE, "f"),
        )
        val now = Schedule.recover(all, 50)
        assertEquals(listOf("SCHEDULED", "DONE", "FAILED", "SCHEDULED", "DONE"), now.map { it.state.name })
        assertEquals(listOf("on"), Schedule.due(now, 50).map { it.id })
        assertEquals("Only what never started is missed", listOf("RECORDING", "RECORDING", "FAILED", "SCHEDULED", "DONE"), Schedule.expire(all, 50).map { it.state.name })
        assertEquals(80L, Schedule.nextStart(now.drop(1), 50))
        assertEquals("Checked every minute while recording", 60_050L, Schedule.nextCheck(all.take(1), 50))
        assertEquals("And until it has started", 60_050L, Schedule.nextCheck(now.take(1), 50))
        assertNull("Nothing should be recording", Schedule.nextCheck(all.drop(1), 50))
        assertEquals(listOf("on"), Schedule.overlapping(now, now[3]).map { it.id })
        assertEquals("Rail Sea 12 on-2.ts", Schedule.fileName(now[0].copy(title = "Rail/Sea: 12?"), 1, "ts").replace("RailSea", "Rail Sea"))
    }
}
