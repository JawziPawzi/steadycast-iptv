package app.steadycast.player.core

import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

object XmltvParser {
    /**
     * Keeps only programmes that overlap [from, to), so week-long guides stay small in memory.
     * If the file is damaged or cut off, calls [onCut] and returns what came before that. Throws if that's nothing.
     */
    fun parse(input: InputStream, from: Long, to: Long, onCut: () -> Unit = {}): Map<String, List<Programme>> {
        val out = HashMap<String, MutableList<Programme>>()
        val names = HashMap<String, MutableList<String>>()
        val handler = object : DefaultHandler() {
            var channel = ""
            var start = 0L
            var stop = 0L
            var keep = false
            var title = ""
            var desc = ""
            var declaring = ""
            val text = StringBuilder()

            // Guides point at an external DTD; never fetch it.
            override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))

            override fun startElement(uri: String?, local: String?, qName: String, a: Attributes) {
                text.setLength(0)
                when (qName) {
                    "channel" -> declaring = a.getValue("id").orEmpty().lowercase(Locale.ROOT)
                    "programme" -> {
                        channel = a.getValue("channel").orEmpty().lowercase(Locale.ROOT)
                        start = time(a.getValue("start"))
                        stop = time(a.getValue("stop"))
                        title = ""
                        desc = ""
                        keep = start > 0 && stop > start && stop > from && start < to
                    }
                }
            }

            override fun characters(ch: CharArray, s: Int, len: Int) { text.append(ch, s, len) }

            override fun endElement(uri: String?, local: String?, qName: String) {
                when (qName) {
                    "display-name" -> if (declaring.isNotEmpty()) {
                        names.getOrPut(declaring) { ArrayList() } += text.toString().trim().lowercase(Locale.ROOT)
                    }
                    "channel" -> declaring = ""
                    "title" -> if (title.isEmpty()) title = text.toString().trim()
                    "desc" -> if (desc.isEmpty()) desc = text.toString().trim()
                    "programme" -> if (keep) {
                        out.getOrPut(channel) { ArrayList() } += Programme(start, stop, title, desc)
                    }
                }
                text.setLength(0)
            }
        }
        try {
            SAXParserFactory.newInstance().newSAXParser().parse(InputSource(XmlRepair.open(input)), handler)
        } catch (e: SAXException) {
            if (out.isEmpty()) throw IOException("The guide can't be read")
            onCut()
        } catch (e: IOException) {
            if (out.isEmpty()) throw e
            onCut()
        }
        val sorted = HashMap<String, List<Programme>>()
        out.forEach { (id, list) -> sorted[id] = list.sortedBy { it.start } }
        // Let playlists that carry no guide id match on the channel name instead.
        names.forEach { (id, all) -> sorted[id]?.let { p -> all.forEach { n -> if (n !in sorted) sorted[n] = p } } }
        return sorted
    }

    /** "20261227200000 -0600"; a missing offset means UTC. Returns 0 if unreadable. */
    fun time(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.length < 12) return 0
        val digits = s.takeWhile { it.isDigit() }.padEnd(14, '0').take(14)
        val zone = s.dropWhile { it.isDigit() }.trim().ifEmpty { "+0000" }
        return try {
            SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse("$digits $zone")?.time ?: 0
        } catch (e: ParseException) {
            0
        }
    }
}
