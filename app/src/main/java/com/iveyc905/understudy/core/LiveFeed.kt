package com.iveyc905.understudy.core

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

fun interface ByteSink { fun write(bytes: ByteArray, offset: Int, length: Int) }

/**
 * A live channel as one run of bytes, whether the server sends plain MPEG-TS or HLS pieces.
 * Recording and pausing live TV both read channels through this.
 */
class LiveFeed private constructor(
    private val fetcher: Fetcher, private val stream: InputStream?, private val playlistUrl: String, private val first: HlsPlaylist?,
    /** False when the server offers several qualities, which only the player can switch between. */
    val oneQuality: Boolean,
) : Closeable {
    @Volatile private var closed = false
    @Volatile private var reading: InputStream? = stream
    private val keys = HashMap<String, ByteArray>()

    /** MPEG-TS can be joined partway through. fMP4 can't. */
    val isTs: Boolean get() = first?.header == null

    /** Sends everything to [sink] until the stream ends, fails or [close] is called. */
    fun pump(sink: ByteSink) {
        try {
            if (stream != null) copy(stream, sink) else pieces(sink)
        } catch (e: IOException) {
            if (!closed) throw e
        } catch (e: LoginRejectedException) {
            // The login worked when this began, so a refusal now only means the stream's link ran out.
            if (!closed) throw IOException("The server stopped sending the channel")
        } finally {
            close()
        }
    }

    override fun close() {
        closed = true
        runCatching { reading?.close() }
    }

    private fun copy(from: InputStream, sink: ByteSink) {
        val b = ByteArray(64 * 1024)
        while (!closed) {
            val n = from.read(b)
            if (n < 0) return
            sink.write(b, 0, n)
        }
    }

    private fun pieces(sink: ByteSink) {
        var list = first!!
        var next = -1L
        var failures = 0
        var quietSince = System.nanoTime()
        list.header?.let { fetch(it, null, 0, sink) }
        while (!closed) {
            val low = list.segments.firstOrNull()?.number
            if (low != null) {
                val high = list.segments.last().number
                // Start near the live edge, and do so again if the server restarted its numbering.
                if (next < 0 || next > high + 1) next = if (list.ended) low else maxOf(low, high - 2)
                for (s in list.segments) {
                    if (s.number < next || closed) continue
                    try {
                        fetch(s.url, s.key, s.number, sink)
                        failures = 0
                    } catch (e: IOException) {
                        // One missing piece is a glitch. Several mean the server is gone.
                        if (closed || ++failures >= 3) throw e
                    }
                    next = s.number + 1
                    quietSince = System.nanoTime()
                }
            }
            if (list.ended || closed) return
            if (System.nanoTime() - quietSince > (list.targetSeconds * 3 + 10) * 1_000_000_000L) throw IOException("The channel stopped updating")
            pause(list.targetSeconds * 500L)
            if (closed) return
            list = readPlaylist(fetcher, playlistUrl).second
        }
    }

    private fun pause(ms: Long) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!closed && System.nanoTime() < end) Thread.sleep(50)
    }

    private fun fetch(url: String, key: HlsKey?, number: Long, sink: ByteSink) {
        val raw = fetcher.open(url)
        reading = raw
        raw.use { copy(if (key == null) it else decrypt(it, key, number), sink) }
    }

    private fun decrypt(raw: InputStream, key: HlsKey, number: Long): InputStream {
        val secret = keys.getOrPut(key.url) { fetcher.open(key.url).use { it.readBytes() } }
        if (secret.size != 16) throw IOException("The channel's key isn't valid")
        // Without a stated IV, the piece's number is the IV.
        val iv = key.iv ?: ByteArray(16).also { b -> for (i in 0..7) b[15 - i] = (number shr (8 * i)).toByte() }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(secret, "AES"), IvParameterSpec(iv))
        return CipherInputStream(raw, cipher)
    }

    companion object {
        private const val PACKET = 188
        private const val SYNC: Byte = 0x47

        /** Connects to [url]. Returns null if the stream is in a form that can't be saved. */
        fun open(fetcher: Fetcher, url: String): LiveFeed? {
            val got = fetcher.openAt(url)
            var keep = false
            try {
                val s = if (got.stream.markSupported()) got.stream else got.stream.buffered()
                val head = ByteArray(PACKET * 3)
                s.mark(head.size + 1)
                var n = 0
                while (n < head.size) {
                    val r = s.read(head, n, head.size - n)
                    if (r < 0) break
                    n += r
                    if (isPlaylist(head, n)) break
                }
                if (n == 0) throw IOException("The server sent nothing")
                s.reset()
                if (isPlaylist(head, n)) return playlist(fetcher, got.url, HlsPlaylist.parse(s.bufferedReader(Charsets.UTF_8).readText(), got.url))
                val ts = (0 until PACKET).any { i -> i + PACKET * 2 < n && head[i] == SYNC && head[i + PACKET] == SYNC && head[i + PACKET * 2] == SYNC }
                if (!ts) return null
                keep = true
                return LiveFeed(fetcher, s, "", null, true)
            } finally {
                if (!keep) runCatching { got.stream.close() }
            }
        }

        private fun playlist(fetcher: Fetcher, url: String, list: HlsPlaylist): LiveFeed? {
            if (!list.simple) return null
            if (list.variants.isEmpty()) return if (list.segments.isEmpty()) throw IOException("The channel is empty") else LiveFeed(fetcher, null, url, list, true)
            val (at, inner) = readPlaylist(fetcher, list.variants.maxBy { it.bandwidth }.url)
            if (!inner.simple || inner.variants.isNotEmpty()) return null
            return LiveFeed(fetcher, null, at, inner, list.variants.size == 1)
        }

        private fun readPlaylist(fetcher: Fetcher, url: String): Pair<String, HlsPlaylist> {
            val got = fetcher.openAt(url)
            return got.url to HlsPlaylist.parse(got.stream.use { it.bufferedReader(Charsets.UTF_8).readText() }, got.url)
        }

        private fun isPlaylist(b: ByteArray, n: Int) = String(b, 0, minOf(n, 32), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXTM3U")
    }
}
