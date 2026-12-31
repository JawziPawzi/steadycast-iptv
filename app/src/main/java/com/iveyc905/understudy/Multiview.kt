package com.iveyc905.understudy

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import com.iveyc905.understudy.core.Channel
import com.iveyc905.understudy.core.Fetcher
import com.iveyc905.understudy.core.Settings
import com.iveyc905.understudy.core.Size
import com.iveyc905.understudy.core.SourceSession
import kotlinx.coroutines.CoroutineScope

/** Up to four channels side by side. Each has its own player and changes server on its own. */
class Multiview(private val context: Context, private val scope: CoroutineScope, private val fetcher: Fetcher, private val onStatusChanged: () -> Unit) {
    val tiles = mutableStateListOf<PlayerController>()
    /** The one you can hear. */
    var active by mutableIntStateOf(0)
        private set

    fun add(c: Channel, s: SourceSession, settings: Settings) {
        if (tiles.size >= MOST) return
        // Several decoders at once leave no room for extras.
        val p = PlayerController(context, scope, fetcher, alone = false, onStatusChanged = onStatusChanged)
        p.configure(settings.copy(tunneling = false, buffer = Size.SMALL, pauseMinutes = 0))
        tiles += p
        p.play(c, s)
        listenTo(tiles.lastIndex)
    }

    fun change(i: Int, c: Channel, s: SourceSession) {
        tiles.getOrNull(i)?.play(c, s)
        listenTo(i)
    }

    fun listenTo(i: Int) {
        active = i
        tiles.forEachIndexed { n, p -> p.mute(n != i) }
    }

    fun remove(i: Int) {
        tiles.removeAt(i).release()
        if (tiles.isNotEmpty()) listenTo(active.coerceAtMost(tiles.lastIndex)) else active = 0
    }

    fun close() {
        tiles.forEach { it.release() }
        tiles.clear()
        active = 0
    }

    fun stop() = tiles.forEach { it.stop() }
    fun resume() {
        tiles.forEach { it.resume() }
        if (tiles.isNotEmpty()) listenTo(active)
    }

    companion object { const val MOST = 4 }
}
