package com.iveyc905.understudy

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.iveyc905.understudy.core.Channel
import com.iveyc905.understudy.core.FailureBudget
import com.iveyc905.understudy.core.Health
import com.iveyc905.understudy.core.HttpFetcher
import com.iveyc905.understudy.core.PlayTarget
import com.iveyc905.understudy.core.Settings
import com.iveyc905.understudy.core.Size
import com.iveyc905.understudy.core.SourceSession
import com.iveyc905.understudy.core.Span
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Plays one live channel and moves to the next server when the current one fails or stalls. */
@OptIn(UnstableApi::class)
class PlayerController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onStatusChanged: () -> Unit,
) {
    private var settings = Settings()
    var player by mutableStateOf(build())
        private set

    private fun build(): ExoPlayer = ExoPlayer.Builder(
        context,
        DefaultRenderersFactory(context).setEnableDecoderFallback(true).setMediaCodecSelector { mime, secure, tunneling ->
            val all = MediaCodecUtil.getDecoderInfos(mime, secure, tunneling)
            if (settings.softwareDecoder) all.sortedBy { it.hardwareAccelerated } else all
        },
    )
        .setTrackSelector(
            DefaultTrackSelector(context).apply {
                val p = buildUponParameters().setTunnelingEnabled(settings.tunneling)
                if (settings.audioLanguage.isNotEmpty()) p.setPreferredAudioLanguage(settings.audioLanguage)
                if (settings.subtitleLanguage.isNotEmpty()) p.setPreferredTextLanguage(settings.subtitleLanguage)
                else p.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                setParameters(p)
            },
        )
        .setLoadControl(
            DefaultLoadControl.Builder().apply {
                when (settings.buffer) {
                    Size.SMALL -> setBufferDurationsMs(10_000, 20_000, 1_000, 2_000)
                    Size.MEDIUM -> Unit
                    Size.LARGE -> setBufferDurationsMs(60_000, 120_000, 5_000, 8_000)
                }
            }.build(),
        )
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

    /** Set while playing something from the past. */
    var archive by mutableStateOf<Span?>(null)
        private set
    var archiveTitle by mutableStateOf("")
        private set
    /** Frames per second, or 0 when the stream doesn't say. */
    var frameRate by mutableFloatStateOf(0f)
        private set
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

    private val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                frameRate = player.videoFormat?.frameRate?.takeIf { it > 0 }
                    ?: tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 }?.getTrackFormat(0)?.frameRate?.takeIf { it > 0 } ?: 0f
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                stall?.cancel()
                when (state) {
                    Player.STATE_READY -> onReady()
                    Player.STATE_BUFFERING -> stall = scope.launch {
                        delay(settings.stallSeconds * 1_000L)
                        onFailure()
                    }
                    // A live channel has no natural end, so this means the server closed it.
                    Player.STATE_ENDED -> if (archive == null) onFailure() else goLive()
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
    }

    init {
        player.addListener(listener)
    }

    /** Applies settings. Some only take effect in a new player, so this restarts playback if it must. */
    fun configure(next: Settings) {
        fun parts(s: Settings) = listOf(s.buffer, s.softwareDecoder, s.tunneling, s.audioLanguage, s.subtitleLanguage)
        val rebuild = parts(next) != parts(settings)
        settings = next
        if (!rebuild) return
        val was = channel
        stop()
        player.removeListener(listener)
        player.release()
        player = build().also { it.addListener(listener) }
        if (was != null) retry()
    }

    fun play(channel: Channel, session: SourceSession, span: Span? = null, title: String = "") {
        this.channel = channel
        archive = span
        archiveTitle = title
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
        play(c, s, archive, archiveTitle)
    }

    fun goLive() {
        val c = channel ?: return
        val s = session ?: return
        play(c, s)
    }

    /** Clock time of the picture on screen while playing the past. */
    fun archiveNow(): Long? = archive?.let { it.start + player.currentPosition }

    /** Moves by [seconds]. Returns false if this stream can't. */
    fun skip(seconds: Int): Boolean {
        if (player.isCurrentMediaItemSeekable) {
            player.seekTo(maxOf(0, player.currentPosition + seconds * 1_000L))
            return true
        }
        val span = archive ?: return false
        val c = channel ?: return false
        val s = session ?: return false
        // Not seekable, so ask the server for the programme again from a new minute.
        val step = maxOf(60_000L, Math.abs(seconds) * 1_000L) * (if (seconds < 0) -1 else 1)
        val from = maxOf(span.start, (archiveNow() ?: span.start) + step)
        if (from >= span.stop) goLive() else play(c, s, Span(from, span.stop), archiveTitle)
        return true
    }

    data class Track(val name: String, val selected: Boolean, val select: () -> Unit)

    /** Choices for [type], which is C.TRACK_TYPE_AUDIO or C.TRACK_TYPE_TEXT. */
    fun tracks(type: Int): List<Track> {
        val disabled = type in player.trackSelectionParameters.disabledTrackTypes
        return player.currentTracks.groups.filter { it.type == type }.flatMap { g ->
            (0 until g.length).filter { g.isTrackSupported(it) }.map { i ->
                val f = g.getTrackFormat(i)
                val language = f.language?.let { Locale.forLanguageTag(it).displayLanguage }?.ifBlank { null }
                val channels = when (f.channelCount) { 1 -> "Mono"; 2 -> "Stereo"; 6 -> "5.1"; 8 -> "7.1"; else -> null }
                val name = listOfNotNull(f.label, language, channels).distinct().joinToString(", ")
                Track(name, !disabled && g.isTrackSelected(i)) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(type, false)
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                }
            }
        }.mapIndexed { i, t -> if (t.name.isEmpty()) t.copy(name = "Track ${i + 1}") else t }
    }

    fun subtitlesOff() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    }

    /** Technical facts about what's playing. */
    fun facts(): List<Pair<String, String>> {
        val v = player.videoFormat
        val a = player.audioFormat
        return listOfNotNull(
            target?.let { "Server" to it.endpoint.name },
            v?.takeIf { it.width > 0 }?.let { "Picture" to "${it.width} x ${it.height}" + if (frameRate > 0) ", %.2f fps".format(frameRate) else "" },
            v?.sampleMimeType?.let { "Video" to it.substringAfter('/') },
            a?.sampleMimeType?.let { "Audio" to it.substringAfter('/') + (if (a.channelCount > 0) ", ${a.channelCount} channels" else "") },
            "Buffered" to "${player.totalBufferedDuration / 1000} s",
            player.videoDecoderCounters?.let { "Dropped frames" to it.droppedBufferCount.toString() },
        )
    }

    fun togglePlay() {
        if (player.isPlaying) player.pause() else resume()
    }

    /** Live video can't sit paused for long, so start again from the live edge. */
    fun resume() {
        if (channel == null) return
        if (player.playbackState == Player.STATE_IDLE) retry() else if (archive != null) player.play() else {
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
        archive = null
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
        val span = archive
        work = scope.launch {
            delay(waitMs)
            val next = withContext(Dispatchers.IO) {
                s.nextTarget(c, seen, span) ?: run {
                    // Every server has had a turn. Start over; the budget ends this if none recover.
                    seen.clear()
                    s.nextTarget(c, seen, span)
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
        error = if (archive != null) "This program couldn't be played. The server may no longer have it." else if (count > 1) "None of your $count servers could play this channel." else "This channel isn't playing right now."
    }

    private companion object {
        val FORMAT_ERRORS = setOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        )
    }
}
