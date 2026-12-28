package com.iveyc905.multiservertv

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.iveyc905.multiservertv.core.Channel
import com.iveyc905.multiservertv.core.FailureBudget
import com.iveyc905.multiservertv.core.Health
import com.iveyc905.multiservertv.core.HttpFetcher
import com.iveyc905.multiservertv.core.PlayTarget
import com.iveyc905.multiservertv.core.SourceSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Plays one live channel and moves to the next server when the current one fails or stalls. */
@OptIn(UnstableApi::class)
class PlayerController(
    context: Context,
    private val scope: CoroutineScope,
    private val onStatusChanged: () -> Unit,
) {
    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(
                DefaultDataSource.Factory(
                    context,
                    DefaultHttpDataSource.Factory()
                        .setUserAgent(HttpFetcher.USER_AGENT)
                        .setConnectTimeoutMs(8_000)
                        .setReadTimeoutMs(12_000),
                ),
            ),
        )
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    var channel by mutableStateOf<Channel?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var buffering by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set

    private var session: SourceSession? = null
    private var target: PlayTarget? = null
    private var failedName: String? = null
    private var hlsRetried = false
    private var tried = mutableSetOf<String>()
    private var budget = FailureBudget(3)
    private var work: Job? = null
    private var stall: Job? = null
    private var noticeJob: Job? = null

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                stall?.cancel()
                when (state) {
                    Player.STATE_READY -> onReady()
                    Player.STATE_BUFFERING -> stall = scope.launch {
                        delay(STALL_MS)
                        onFailure()
                    }
                    // A live channel has no natural end, so this means the server closed it.
                    Player.STATE_ENDED -> onFailure()
                    else -> Unit
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                val current = target
                when {
                    e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                        player.seekToDefaultPosition()
                        player.prepare()
                    }
                    // Some HLS links have no .m3u8 in the address, so the first guess is wrong.
                    current != null && !hlsRetried && e.errorCode in FORMAT_ERRORS -> {
                        hlsRetried = true
                        start(current, forceHls = true)
                    }
                    else -> onFailure()
                }
            }
        })
    }

    fun play(channel: Channel, session: SourceSession) {
        this.channel = channel
        this.session = session
        tried = mutableSetOf()
        failedName = null
        budget = FailureBudget(session.source.endpoints.size * 2 + 1)
        notice = null
        attempt(0)
    }

    fun retry() {
        val c = channel ?: return
        val s = session ?: return
        play(c, s)
    }

    fun togglePlay() {
        if (player.isPlaying) player.pause() else resume()
    }

    /** Live video can't sit paused for long, so start again from the live edge. */
    fun resume() {
        if (channel == null) return
        if (player.playbackState == Player.STATE_IDLE) retry() else {
            player.seekToDefaultPosition()
            player.play()
        }
    }

    fun stop() {
        work?.cancel()
        stall?.cancel()
        player.stop()
    }

    fun clear() {
        stop()
        player.clearMediaItems()
        channel = null
        session = null
        target = null
        error = null
        notice = null
    }

    fun release() {
        stop()
        player.release()
    }

    private fun attempt(waitMs: Long) {
        val s = session ?: return
        val c = channel ?: return
        error = null
        buffering = true
        work?.cancel()
        stall?.cancel()
        player.stop()
        val seen = tried
        work = scope.launch {
            delay(waitMs)
            val next = withContext(Dispatchers.IO) {
                s.nextTarget(c, seen) ?: run {
                    // Every server has had a turn. Start over; the budget ends this if none recover.
                    seen.clear()
                    s.nextTarget(c, seen)
                }
            }
            onStatusChanged()
            if (next == null) giveUp() else {
                hlsRetried = false
                start(next, forceHls = false)
            }
        }
    }

    private fun start(next: PlayTarget, forceHls: Boolean) {
        target = next
        val item = MediaItem.Builder().setUri(next.url)
        if (forceHls || next.url.substringBefore('?').endsWith(".m3u8", true)) item.setMimeType(MimeTypes.APPLICATION_M3U8)
        player.setMediaItem(item.build())
        player.prepare()
        player.play()
    }

    private fun onReady() {
        val now = target ?: return
        val s = session ?: return
        s.pool.use(now.endpoint.id)
        s.pool.report(now.endpoint.id, s.pool.status(now.endpoint.id).copy(health = Health.READY))
        tried = mutableSetOf(now.endpoint.id)
        val failed = failedName
        failedName = null
        if (failed != null && failed != now.endpoint.name) {
            notice = "$failed stopped responding. Now playing from ${now.endpoint.name}."
            noticeJob?.cancel()
            noticeJob = scope.launch {
                delay(12_000)
                notice = null
            }
        }
        onStatusChanged()
    }

    private fun onFailure() {
        val s = session ?: return
        val bad = target?.endpoint ?: return
        if (failedName == null) failedName = bad.name
        // One dead channel doesn't mean a dead server, so ask the server itself before marking it.
        scope.launch {
            withContext(Dispatchers.IO) { s.check(bad) }
            onStatusChanged()
        }
        if (budget.spend()) attempt(if (s.source.endpoints.size == 1) 2_000 else 300) else giveUp()
    }

    private fun giveUp() {
        work?.cancel()
        stall?.cancel()
        player.stop()
        buffering = false
        val count = session?.source?.endpoints?.size ?: 0
        error = if (count > 1) "None of your $count servers could play this channel." else "This channel isn't playing right now."
    }

    private companion object {
        const val STALL_MS = 15_000L
        val FORMAT_ERRORS = setOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        )
    }
}
