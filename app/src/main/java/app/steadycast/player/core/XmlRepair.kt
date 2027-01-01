package app.steadycast.player.core

import java.io.InputStream
import java.io.Reader
import java.nio.charset.Charset

/**
 * Fixes mistakes that guides often have, and that would make an XML parser give up on the whole file:
 * characters XML doesn't allow, a bare & or <, unknown entities, and text before the first tag.
 */
class XmlRepair(private val from: Reader) : Reader() {
    private var buf = CharArray(1 shl 15)
    private var at = 0
    private var end = 0
    private var finished = false
    private var started = false
    private var cdata = false
    /** Goes out before anything else is read. */
    private var extra = ""
    private var extraAt = 0

    override fun read(out: CharArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        var n = 0
        while (n < len) {
            val c = next()
            if (c < 0) break
            out[off + n++] = c.toChar()
        }
        return if (n == 0) -1 else n
    }

    override fun close() = from.close()

    private fun next(): Int {
        if (extraAt < extra.length) return extra[extraAt++].code
        while (true) {
            val c = peek(0)
            if (c < 0) return -1
            if (!started) { if (c == '<'.code) started = true else { at++; continue } }
            when {
                !allowed(c) -> { at++; continue }
                cdata -> if (c == ']'.code && follows("]]>")) cdata = false
                c == '&'.code -> when (val length = reference()) {
                    0 -> { at++; return say("&amp;") }
                    -1 -> { while (peek(0) != ';'.code) at++; at++; continue }
                    else -> { val whole = String(buf, at, length); at += length; return say(whole) }
                }
                c == '<'.code -> if (follows("<![CDATA[")) cdata = true else {
                    val then = peek(1)
                    if (then >= 0 && !then.toChar().isLetter() && then.toChar() !in "/!?_:") { at++; return say("&lt;") }
                }
            }
            at++
            return c
        }
    }

    private fun say(s: String): Int { extra = s; extraAt = 1; return s[0].code }

    /** How long the reference at the & is, 0 if it isn't one, or -1 if it's to a character XML doesn't allow. */
    private fun reference(): Int {
        var n = 1
        while (n < 12) { val c = peek(n); if (c == ';'.code) break; if (c < 0 || c >= 128 || !(c.toChar().isLetterOrDigit() || c == '#'.code)) return 0; n++ }
        if (n == 12) return 0
        val name = String(buf, at + 1, n - 1)
        if (name in NAMES) return n + 1
        if (!name.startsWith("#")) return 0
        val code = (if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()) ?: return 0
        return if (code in 0x10000..0x10FFFF || (code !in 0xD800..0xDFFF && code < 0x10000 && allowed(code))) n + 1 else -1
    }

    private fun follows(s: String) = s.indices.all { peek(it) == s[it].code }

    /** Halves of a pair pass, as the decoder only produces whole ones. */
    private fun allowed(c: Int) = c >= 0x20 && c < 0xFFFE || c == 0x9 || c == 0xA || c == 0xD

    /** The character [ahead] of this one, or -1 at the end. */
    private fun peek(ahead: Int): Int {
        while (at + ahead >= end) {
            if (finished) return -1
            if (at > 0) { buf.copyInto(buf, 0, at, end); end -= at; at = 0 }
            val n = from.read(buf, end, buf.size - end)
            if (n < 0) finished = true else end += n
        }
        return buf[at + ahead].code
    }

    companion object {
        private val NAMES = setOf("amp", "lt", "gt", "quot", "apos")
        private val ENCODING = Regex("<\\?xml[^>]*encoding=[\"']([A-Za-z0-9._-]+)[\"']")

        /** Decodes [input] as its first line says. Bytes that don't fit become a placeholder character. */
        fun open(input: InputStream): Reader {
            val s = input.buffered()
            s.mark(512)
            val head = ByteArray(256)
            var n = 0
            while (n < head.size) { val got = s.read(head, n, head.size - n); if (got < 0) break; n += got }
            s.reset()
            val wide = n >= 2 && (head[0].toInt() and 0xFF to (head[1].toInt() and 0xFF)).let { it == (0xFE to 0xFF) || it == (0xFF to 0xFE) }
            val named = ENCODING.find(String(head, 0, n, Charsets.ISO_8859_1))?.groupValues?.get(1)
            val charset = when {
                wide -> Charsets.UTF_16
                // Having read the name a byte at a time, it can't be one of the wide ones.
                named == null || named.startsWith("UTF", true) -> Charsets.UTF_8
                else -> runCatching { Charset.forName(named) }.getOrDefault(Charsets.UTF_8)
            }
            return XmlRepair(s.reader(charset))
        }
    }
}
