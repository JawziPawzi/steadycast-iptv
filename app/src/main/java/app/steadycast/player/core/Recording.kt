package app.steadycast.player.core

import java.io.IOException
import java.io.OutputStream
import java.util.Locale

enum class RecordingState { SCHEDULED, RECORDING, DONE, FAILED }

data class Recording(
    val id: String = "",
    val sourceId: String = "",
    val channelKey: String = "",
    val channelName: String = "",
    val title: String = "",
    val start: Long = 0,
    val stop: Long = 0,
    val state: RecordingState = RecordingState.SCHEDULED,
    val files: List<String> = emptyList(),
    val bytes: Long = 0,
    val note: String = "",
) {
    /** Scheduled, and its time hasn't gone by. */
    fun waiting(now: Long) = state == RecordingState.SCHEDULED && stop > now
}

object Schedule {
    /** What should be recording at [now]. */
    fun due(all: List<Recording>, now: Long) = all.filter { it.waiting(now) && it.start <= now }

    fun nextStart(all: List<Recording>, now: Long): Long? = all.filter { it.waiting(now) }.minOfOrNull { it.start }

    /**
     * When to make sure a recording that should be running still is, or null if none should be.
     * Android can end the app partway through one without telling it.
     */
    fun nextCheck(all: List<Recording>, now: Long): Long? =
        if (all.any { it.start <= now && it.stop > now && (it.state == RecordingState.RECORDING || it.state == RecordingState.SCHEDULED) }) now + 60_000 else null

    /**
     * Tidies the list after the app or device restarted. A recording cut off by that carries on if
     * there's time left, and one whose time went by while the device was off is marked as missed.
     */
    fun recover(all: List<Recording>, now: Long) = expire(all, now).map { r ->
        when {
            r.state == RecordingState.RECORDING && r.stop > now -> r.copy(state = RecordingState.SCHEDULED)
            r.state == RecordingState.RECORDING && r.files.isNotEmpty() -> r.copy(state = RecordingState.DONE, note = "Cut short because the app or device stopped.")
            r.state == RecordingState.RECORDING -> missed(r)
            else -> r
        }
    }

    /** Marks anything that never got to start before its time ran out. Safe while others are recording. */
    fun expire(all: List<Recording>, now: Long) = all.map { r -> if (r.state == RecordingState.SCHEDULED && r.stop <= now) missed(r) else r }

    private fun missed(r: Recording) =
        r.copy(state = if (r.files.isEmpty()) RecordingState.FAILED else RecordingState.DONE, note = "The device was off, asleep or too busy.")

    /** Other recordings from the same source at the same time. Each one uses a stream of its own. */
    fun overlapping(all: List<Recording>, r: Recording) = all.filter {
        it.id != r.id && it.sourceId == r.sourceId && it.start < r.stop && r.start < it.stop && (it.state == RecordingState.SCHEDULED || it.state == RecordingState.RECORDING)
    }

    fun fileName(r: Recording, part: Int, extension: String): String {
        val name = r.title.ifBlank { r.channelName }.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim(' ', '.').take(60).ifBlank { "Recording" }
        return "$name ${r.id.take(8).lowercase(Locale.ROOT)}${if (part > 0) "-${part + 1}" else ""}.$extension"
    }
}

/** The disk is full or gone, so trying another server won't help. */
class StorageException(cause: IOException) : RuntimeException(cause)

/** Records one channel, moving to the next server whenever the current one drops. */
class RecordJob(
    private val session: SourceSession,
    private val fetcher: Fetcher,
    private val channel: Channel,
    private val stopAt: () -> Long,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    @Volatile private var stopped = false
    @Volatile private var feed: LiveFeed? = null

    fun stop() {
        stopped = true
        feed?.close()
    }

    private fun over() = stopped || now() >= stopAt()

    /** Blocks until it's time to stop. [open] starts a file, because pieces from two servers can't share one. */
    fun run(open: (extension: String) -> OutputStream, progress: (Long) -> Unit) {
        val tried = mutableSetOf<String>()
        var failures = 0
        while (!over()) {
            val target = session.nextTarget(channel, tried)
            if (target == null) {
                // Every server has had a turn. Wait a little longer each time, then go round again.
                tried.clear()
                failures++
                val until = now() + minOf(5_000L * failures, 30_000L)
                while (!over() && now() < until) sleep(500)
                continue
            }
            var got = 0L
            try {
                val f = LiveFeed.open(fetcher, target.url) ?: continue
                feed = f
                if (over()) { f.close(); break }
                var out: OutputStream? = null
                try {
                    f.pump { b, o, n ->
                        try {
                            val to = out ?: open(if (f.isTs) "ts" else "mp4").also { out = it }
                            to.write(b, o, n)
                        } catch (e: IOException) {
                            throw StorageException(e)
                        }
                        got += n
                        progress(n.toLong())
                        if (over()) f.close()
                    }
                } finally {
                    f.close()
                    out?.let { runCatching { it.close() } }
                }
            } catch (e: LoginRejectedException) {
                // Usually means too many streams at once rather than a bad login, so ask the server.
                session.check(target.endpoint)
            } catch (e: IOException) {
                if (!over()) session.check(target.endpoint)
            }
            if (got > 0) failures = 0
        }
    }
}
