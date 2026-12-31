package app.steadycast.player.core

/** A block in a guide row. [programme] is null for a stretch with no guide data. */
data class GuideCell(val start: Long, val stop: Long, val programme: Programme?)

object GuideLayout {
    const val HALF_HOUR = 1_800_000L

    fun windowStart(now: Long, offsetHalfHours: Int) = now - now.mod(HALF_HOUR) + offsetHalfHours * HALF_HOUR

    /**
     * Like [row], but leaves out what has already ended and starts the row with what's on [now].
     * So the first block is always the current one, in every row.
     */
    fun currentRow(programmes: List<Programme>, start: Long, stop: Long, now: Long): List<GuideCell> {
        val cells = row(programmes, start, stop)
        val at = cells.indexOfFirst { now < it.stop }
        return if (at <= 0) cells else listOf(cells[at].copy(start = start)) + cells.drop(at + 1)
    }

    /** Fills [start, stop) exactly: clips programmes to the window and covers gaps and overlaps. */
    fun row(programmes: List<Programme>, start: Long, stop: Long): List<GuideCell> {
        val out = ArrayList<GuideCell>()
        var at = start
        for (p in programmes) {
            if (p.stop <= at) continue
            if (p.start >= stop) break
            if (p.start > at) { out += GuideCell(at, p.start, null); at = p.start }
            val end = minOf(p.stop, stop)
            out += GuideCell(at, end, p)
            at = end
            if (at >= stop) break
        }
        if (at < stop) out += GuideCell(at, stop, null)
        return out
    }

    fun current(programmes: List<Programme>, now: Long) = programmes.firstOrNull { now >= it.start && now < it.stop }
    fun next(programmes: List<Programme>, now: Long) = programmes.firstOrNull { it.start > now }
}
