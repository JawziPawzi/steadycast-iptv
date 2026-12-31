package com.iveyc905.understudy

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import com.iveyc905.understudy.core.LiveBuffer
import com.iveyc905.understudy.core.LiveFeed
import java.io.File
import kotlin.concurrent.thread

/** Downloads a live channel to a rolling buffer on disk, which the player then reads from. */
class Timeshift(context: Context, private val feed: LiveFeed, minutes: Int) {
    private val buffer = folder(context).let { dir ->
        dir.parentFile?.mkdirs()
        LiveBuffer(File(dir, System.nanoTime().toString()), minutes * 60_000L, room(context) / 3)
    }
    val range: LongRange? get() = buffer.range()

    init {
        thread(name = "live-buffer") {
            // Whatever ends the feed, the player plays out what's left and then changes server.
            runCatching { feed.pump(buffer) }
            buffer.finish()
        }
    }

    fun readerAt(time: Long) = buffer.readerAt(time)

    /** Closing a connection can block, so it's done away from the main thread. */
    fun close() {
        thread { feed.close(); buffer.close() }
    }

    companion object {
        private const val LEAST = 600L * 1024 * 1024
        private fun folder(context: Context) = File(context.cacheDir, "live")
        private fun room(context: Context) = context.cacheDir.usableSpace

        /** Leaves the device alone when it's short on space. */
        fun hasRoom(context: Context) = room(context) > LEAST

        /** Removes what a crash left behind. Only call this before anything plays. */
        fun clean(context: Context) { folder(context).deleteRecursively() }
    }
}

@OptIn(UnstableApi::class)
class BufferSource(private val reader: LiveBuffer.Reader) : BaseDataSource(false) {
    private var spec: DataSpec? = null

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        transferInitializing(dataSpec)
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val n = reader.read(buffer, offset, length)
        if (n < 0) return C.RESULT_END_OF_INPUT
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = spec?.uri

    override fun close() {
        if (spec != null) { spec = null; transferEnded() }
    }
}
