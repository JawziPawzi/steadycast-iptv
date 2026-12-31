package com.iveyc905.understudy.core

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.zip.GZIPInputStream

fun interface Fetcher {
    @Throws(IOException::class)
    fun open(url: String): InputStream

    /** Like [open], and also says where redirects led. Links inside a playlist are relative to that. */
    @Throws(IOException::class)
    fun openAt(url: String): Opened = Opened(open(url), url)
}

class Opened(val stream: InputStream, val url: String)

/** Also reads playlists imported from a file. Everything else goes to [http]. */
class AppFetcher(private val http: Fetcher = HttpFetcher()) : Fetcher {
    override fun open(url: String): InputStream = openAt(url).stream

    override fun openAt(url: String): Opened =
        if (url.startsWith("file:")) Opened(File(URI(url)).inputStream(), url) else http.openAt(url)
}

/** Error messages never include the URL, because Xtream URLs carry the password. */
class HttpFetcher(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 20_000,
) : Fetcher {
    override fun open(url: String): InputStream = openAt(url).stream

    override fun openAt(url: String): Opened {
        var target = URL(url)
        repeat(6) {
            val c = target.openConnection() as HttpURLConnection
            c.connectTimeout = connectTimeoutMs
            c.readTimeout = readTimeoutMs
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", USER_AGENT)
            c.setRequestProperty("Accept-Encoding", "gzip")
            val code = c.responseCode
            if (code in 300..399) {
                val next = c.getHeaderField("Location")
                c.disconnect()
                if (next == null) throw IOException("Server sent a redirect without an address")
                val resolved = URL(target, next)
                // Never carry a login from an encrypted address to an unencrypted one.
                if (target.protocol == "https" && resolved.protocol != "https") {
                    throw IOException("Server redirected to an insecure address")
                }
                target = resolved
                return@repeat
            }
            if (code == 401 || code == 403) {
                c.disconnect()
                throw LoginRejectedException("Server refused access (HTTP $code)")
            }
            if (code !in 200..299) {
                c.disconnect()
                throw IOException("Server answered HTTP $code")
            }
            return Opened(maybeGunzip(c.inputStream), target.toString())
        }
        throw IOException("Too many redirects")
    }

    companion object {
        const val USER_AGENT = "Steadycast/3.0"
    }
}

/** Looks at the first bytes, since guide files are often gzipped without saying so. */
fun maybeGunzip(raw: InputStream): InputStream {
    val s = raw.buffered()
    s.mark(2)
    val a = s.read()
    val b = s.read()
    s.reset()
    return if (a == 0x1f && b == 0x8b) GZIPInputStream(s).buffered() else s
}
