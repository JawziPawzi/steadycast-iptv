package app.steadycast.player.core

/** Takes the clutter off channel and group names, such as "US: " in front or " FHD" behind. */
object ChannelNames {
    private const val SEPARATORS = " :|\u2503\u258E-\u2013\u2022"
    private val PREFIX = Regex("""^\s*([|\[(\u2503]\s*[^|\])\u2503]{1,12}[|\])\u2503]|[^\s:|\u2503\u258E][^:|\u2503\u258E]{0,11}[:|\u2503\u258E]|\p{Lu}{2,4} [-\u2013](?= ))""")
    private val SUFFIX = Regex("""\s([\[(|]?(?:FHD|UHD|HD|SD|4K|8K|HEVC|H\.?265|RAW|HQ|LQ|[56]0 ?FPS|HDR)[\])|]?|[\u1D2C-\u1D6A\u02B0-\u02B8]+)\s*$""", RegexOption.IGNORE_CASE)

    /** What someone typed, as a list. */
    fun parse(text: String) = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** Keys stay the same, so favorites, history and failover don't notice. */
    fun clean(channels: List<Channel>, prefixes: List<String>, suffixes: List<String>): List<Channel> {
        if (prefixes.isEmpty() && suffixes.isEmpty()) return channels
        val cleaner = Cleaner(prefixes, suffixes)
        return channels.map { c -> cleaner.clean(c.name).let { if (it == c.name) c else c.copy(name = it) } }
    }

    class Cleaner(prefixes: List<String>, suffixes: List<String>) {
        // Longest first, so "US HD:" goes before "US". By letter, because lists can hold tens of thousands of channels.
        private val front = prefixes.sortedByDescending { it.length }.groupBy { it.first().lowercaseChar() }
        private val back = suffixes.sortedByDescending { it.length }.groupBy { it.last().lowercaseChar() }

        fun clean(name: String) = clean(name, front, back)
    }

    private fun clean(name: String, front: Map<Char, List<String>>, back: Map<Char, List<String>>): String {
        var s = name.trim()
        while (s.isNotEmpty()) {
            val p = front[s[0].lowercaseChar()]?.firstOrNull { s.startsWith(it, true) && ends(it.last(), s.getOrNull(it.length)) } ?: break
            s = s.substring(p.length).trimStart { it in SEPARATORS || it.isWhitespace() }
        }
        while (s.isNotEmpty()) {
            val x = back[s.last().lowercaseChar()]?.firstOrNull { s.endsWith(it, true) && ends(it.first(), s.getOrNull(s.length - it.length - 1)) } ?: break
            s = s.dropLast(x.length).trimEnd { it in SEPARATORS || it.isWhitespace() }
        }
        // A name made only of clutter is still better than a blank one.
        return s.ifEmpty { name }
    }

    /** "US" shouldn't take a bite out of "USA Network". */
    private fun ends(edge: Char, next: Char?) = next == null || !(edge.isLetterOrDigit() && next.isLetterOrDigit())

    /** Prefixes that look like clutter, and how many names have each. The most common come first. */
    fun prefixesIn(names: List<String>) = common(names, PREFIX)
    fun suffixesIn(names: List<String>) = common(names, SUFFIX)

    private fun common(names: List<String>, look: Regex): List<Pair<String, Int>> =
        names.mapNotNull { look.find(it)?.groupValues?.get(1)?.trim()?.takeIf { x -> ',' !in x } }
            .groupingBy { it }.eachCount().toList().sortedByDescending { it.second }.take(40)
}
