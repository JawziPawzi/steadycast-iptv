package com.iveyc905.understudy.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.net.URI

/** A published version of the app. [sha256] is blank if GitHub didn't say. */
data class Release(val version: String, val url: String, val size: Long, val sha256: String) {
    companion object {
        /** Reads GitHub's answer about the latest release. */
        fun parse(json: String): Release {
            val o = runCatching { JsonParser.parseString(json) as JsonObject }.getOrNull() ?: throw IOException("Not a release")
            fun JsonObject.text(k: String) = get(k)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
            val apk = o.getAsJsonArray("assets")?.filterIsInstance<JsonObject>()?.firstOrNull { it.text("name").endsWith(".apk") } ?: throw IOException("The release has no APK")
            val url = apk.text("browser_download_url")
            val at = runCatching { URI(url) }.getOrNull()
            if (at?.scheme != "https" || at.host != "github.com") throw IOException("Unexpected address")
            return Release(o.text("tag_name").removePrefix("v"), url, apk.text("size").toLongOrNull() ?: 0, apk.text("digest").substringAfter("sha256:", ""))
        }

        /** Compares by number, so 3.10 is newer than 3.9, and 3.0 is the same as 3.0.0. */
        fun isNewer(version: String, than: String): Boolean {
            fun parts(v: String) = v.split('.', '-').map { it.toIntOrNull() ?: 0 }
            val a = parts(version)
            val b = parts(than)
            for (i in 0 until maxOf(a.size, b.size)) (a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }).let { if (it != 0) return it > 0 }
            return false
        }
    }
}
