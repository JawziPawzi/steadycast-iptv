package com.iveyc905.multiservertv.core

import java.io.InputStream

data class Playlist(val channels: List<Channel>, val epgUrl: String)

object M3uParser {
    private val attr = Regex("([A-Za-z0-9_-]+)=\"([^\"]*)\"")

    fun parse(input: InputStream, sourceId: String): Playlist {
        val out = ArrayList<Channel>()
        var epg = ""
        var info: String? = null
        var group = ""
        var sawContent = false
        input.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (rawLine in lines) {
                val line = rawLine.trim().removePrefix("\uFEFF")
                if (line.isEmpty()) continue
                when {
                    line.startsWith("#EXTM3U", true) -> {
                        sawContent = true
                        val a = attrs(line)
                        epg = (a["url-tvg"] ?: a["x-tvg-url"] ?: "").substringBefore(',').trim()
                    }
                    line.startsWith("#EXTINF", true) -> { sawContent = true; info = line }
                    line.startsWith("#EXTGRP:", true) -> group = line.substringAfter(':').trim()
                    line.startsWith("#") -> Unit
                    else -> {
                        val i = info
                        if (i != null) {
                            val a = attrs(i)
                            val name = displayName(i).ifEmpty { a["tvg-name"].orEmpty() }
                            if (name.isNotEmpty()) {
                                out += Channel(
                                    sourceId = sourceId,
                                    number = a["tvg-chno"]?.toIntOrNull() ?: (out.size + 1),
                                    name = name,
                                    category = a["group-title"]?.takeIf { it.isNotBlank() } ?: group,
                                    directUrl = line,
                                    epgId = a["tvg-id"].orEmpty().ifEmpty { a["tvg-name"].orEmpty() },
                                )
                            }
                        }
                        info = null
                        group = ""
                    }
                }
            }
        }
        if (!sawContent) throw java.io.IOException("That isn't an M3U playlist")
        return Playlist(assignKeys(out), epg)
    }

    private fun attrs(line: String): Map<String, String> =
        attr.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2].trim() }

    /** The name follows the first comma that is outside quotes; names may contain commas. */
    private fun displayName(line: String): String {
        var quoted = false
        line.forEachIndexed { i, c ->
            if (c == '"') quoted = !quoted
            if (c == ',' && !quoted) return line.substring(i + 1).trim()
        }
        return ""
    }
}
