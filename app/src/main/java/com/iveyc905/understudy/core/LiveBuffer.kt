package com.iveyc905.understudy.core

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The last stretch of a live channel, kept on disk so it can be paused and rewound. One thread
 * writes while the player reads. The oldest part is dropped once it passes either limit.
 */
class LiveBuffer(
    private val dir: File,
    private val limitMs: Long,
    private val limitBytes: Long,
    private val pieceSize: Int = 4 * 1024 * 1024,
    private val now: () -> Long = System::currentTimeMillis,
) : Closeable, ByteSink {
    private class Piece(val number: Long, val file: File) {
        val data = RandomAccessFile(file, "rw")
        var last = 0L
        fun drop() { runCatching { data.close() }; file.delete() }
    }

    private val lock = ReentrantLock()
    private val grew = lock.newCondition()
    private val pieces = ArrayDeque<Piece>()
    /** When each position arrived, about once a second. */
    private val marks = ArrayDeque<LongArray>()
    private var end = 0L
    private var over = false
    private var closed = false

    init {
        dir.deleteRecursively()
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("No room to pause live TV")
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) = lock.withLock {
        if (closed) throw IOException("Closed")
        val t = now()
        if (marks.isEmpty() || t - marks.last()[1] >= 1_000) marks.addLast(longArrayOf(end, t))
        var from = offset
        var left = length
        while (left > 0) {
            val number = end / pieceSize
            val at = (end % pieceSize).toInt()
            if (pieces.lastOrNull()?.number != number) pieces.addLast(Piece(number, File(dir, "$number.part")))
            val p = pieces.last()
            val n = minOf(left, pieceSize - at)
            p.data.seek(at.toLong())
            p.data.write(bytes, from, n)
            p.last = t
            end += n
            from += n
            left -= n
        }
        while (pieces.size > 1 && (pieces.first().last < t - limitMs || end - oldest() > limitBytes)) pieces.removeFirst().drop()
        while (marks.size > 1 && marks[1][0] <= oldest()) marks.removeFirst()
        grew.signalAll()
    }

    /** No more is coming. Readers still get what's left. */
    fun finish() = lock.withLock { over = true; grew.signalAll() }

    override fun close() = lock.withLock {
        closed = true
        pieces.forEach { it.drop() }
        pieces.clear()
        dir.deleteRecursively()
        grew.signalAll()
    }

    /** Arrival time of the oldest and newest parts still here. Null before anything arrives. */
    fun range(): LongRange? = lock.withLock { if (marks.isEmpty()) null else marks.first()[1]..pieces.last().last }

    /** Reads from about [time] onwards. */
    fun readerAt(time: Long): Reader = lock.withLock {
        val m = marks.lastOrNull { it[1] <= time } ?: marks.firstOrNull() ?: longArrayOf(0, now())
        // Whole packets from the start of the stream, which saves the player from hunting for one.
        Reader(maxOf(m[0], oldest()) / 188 * 188, m[1])
    }

    private fun oldest() = pieces.firstOrNull()?.let { it.number * pieceSize } ?: 0L

    /** [time] is when the first byte arrived. */
    inner class Reader(private var at: Long, val time: Long) {
        /** Waits for data. Returns -1 once the channel has ended. */
        fun read(into: ByteArray, offset: Int, length: Int): Int = lock.withLock {
            if (length == 0) return 0
            while (at >= end && !closed) {
                if (over) return -1
                try {
                    grew.await(500, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException()
                }
            }
            if (closed) return -1
            // Paused for longer than the limit: carry on from the oldest part that's left.
            if (at < oldest()) at = oldest()
            val p = pieces.first { it.number == at / pieceSize }
            val inPiece = at % pieceSize
            val n = minOf(length.toLong(), pieceSize - inPiece, end - at).toInt()
            p.data.seek(inPiece)
            p.data.readFully(into, offset, n)
            at += n
            n
        }
    }
}
