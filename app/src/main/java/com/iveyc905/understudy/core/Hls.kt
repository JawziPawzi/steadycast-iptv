package com.iveyc905.understudy.core

import java.net.URI

class HlsKey(val url: String, val iv: ByteArray?)
class HlsSegment(val number: Long, val url: String, val key: HlsKey?)
class HlsVariant(val bandwidth: Long, val url: String)

/** The parts of an HLS playlist needed to save a live stream. */
class HlsPlaylist(
    val variants: List<HlsVariant>,
    val segments: List<HlsSegment>,
    val targetSeconds: Int,
    val ended: Boolean,
    /** Start of an fMP4 stream. Null for MPEG-TS. */
    val header: String?,
    /** False for streams that can't be joined into one file: separate audio, byte ranges or other encryption. */
    val simple: Boolean,
) {
    companion object {
        private val ATTR = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")

        fun parse(text: String, base: String): HlsPlaylist {
            val variants = ArrayList<HlsVariant>()
            val segments = ArrayList<HlsSegment>()
            var target = 6
            var number = 0L
            var ended = false
            var header: String? = null
            var simple = true
            var key: HlsKey? = null
            var bandwidth: Long? = null
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                when {
                    line.startsWith("#EXT-X-STREAM-INF:") -> bandwidth = attrs(line)["BANDWIDTH"]?.toLongOrNull() ?: 0
                    line.startsWith("#EXT-X-MEDIA:") -> attrs(line).let { if (it["TYPE"] == "AUDIO" && "URI" in it) simple = false }
                    line.startsWith("#EXT-X-TARGETDURATION:") -> target = line.substringAfter(':').trim().toDoubleOrNull()?.toInt() ?: target
                    line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> number = line.substringAfter(':').trim().toLongOrNull() ?: 0
                    line.startsWith("#EXT-X-BYTERANGE") -> simple = false
                    line.startsWith("#EXT-X-ENDLIST") -> ended = true
                    line.startsWith("#EXT-X-MAP:") -> attrs(line).let { a ->
                        header = a["URI"]?.let { resolve(base, it) }
                        if ("BYTERANGE" in a) simple = false
                    }
                    line.startsWith("#EXT-X-KEY:") -> {
                        val a = attrs(line)
                        key = when (a["METHOD"]) {
                            "NONE" -> null
                            "AES-128" -> a["URI"]?.let { HlsKey(resolve(base, it), a["IV"]?.let(::hex)) }
                            else -> { simple = false; null }
                        }
                    }
                    line.isEmpty() || line.startsWith("#") -> Unit
                    bandwidth != null -> { variants += HlsVariant(bandwidth, resolve(base, line)); bandwidth = null }
                    else -> segments += HlsSegment(number++, resolve(base, line), key)
                }
            }
            return HlsPlaylist(variants, segments, target.coerceIn(1, 60), ended, header, simple)
        }

        private fun attrs(line: String) = ATTR.findAll(line.substringAfter(':')).associate { it.groupValues[1] to it.groupValues[2].trim('"') }

        private fun hex(s: String): ByteArray {
            val h = s.removePrefix("0x").removePrefix("0X").padStart(32, '0')
            return ByteArray(16) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }

        private fun resolve(base: String, link: String): String =
            if (isWeb(link)) link
            // A playlist from the internet has no business pointing at this device's own files.
            else try { URI(base).resolve(link.replace(" ", "%20")).toString().takeIf(::isWeb).orEmpty() } catch (e: Exception) { "" }

        private fun isWeb(url: String) = url.startsWith("http://", true) || url.startsWith("https://", true)
    }
}
