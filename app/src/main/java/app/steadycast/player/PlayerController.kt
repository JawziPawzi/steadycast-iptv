package app.steadycast.player

import android.content.Context
import android.net.Uri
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
import androidx.media3.common.Timeline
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
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import app.steadycast.player.core.Channel
import app.steadycast.player.core.FailureBudget
import app.steadycast.player.core.Fetcher
import app.steadycast.player.core.Film
import app.steadycast.player.core.Health
import app.steadycast.player.core.HttpFetcher
import app.steadycast.player.core.LiveFeed
import app.steadycast.player.core.LoginRejectedException
import app.steadycast.player.core.PlayTarget
import app.steadycast.player.core.Settings
import app.steadycast.player.core.Size
import app.steadycast.player.core.SourceSession
import app.steadycast.player.core.Span
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Plays one channel or film and moves to the next server when the current one fails or stalls. */
@OptIn(UnstableApi::class)
class PlayerController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val fetcher: Fetcher,
    /** False for multiview, where several play at once and must not silence each other. */
    private val alone: Boolean = true,
    private val onFilmEnd: () -> Unit = {},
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
            alone,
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
    /** Shows a new name for the channel that's on. */
    fun renamed(name: String) { channel = channel?.copy(name = name) }
    /** Set instead of [channel] while playing a movie, episode or recording. */
    var film by mutableStateOf<Film?>(null)
        private set
    /** Whether this channel is being kept on disk, so it can be paused and rewound. */
    var canRewind by mutableStateOf(false)
        private set
    /** Whether the person wants it playing. Stays true while buffering or changing server. */
    var wanted by mutableStateOf(true)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var buffering by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set

    private var shift: Timeshift? = null
    /** Arrival time of the first byte the player was given from [shift]. */
    private var shiftFrom = 0L
    /** Where a film starts, or picks up after changing server. */
    private var filmAt = 0L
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
                        // Seeking in a big file is slower than starting a channel.
                        delay(maxOf(settings.stallSeconds, if (film != null) 20 else 0) * 1_000L)
                        onFailure()
                    }
                    // A live channel has no natural end, so this means the server closed it.
                    Player.STATE_ENDED -> if (film != null) onFilmEnd() else if (archive == null) onFailure() else goLive()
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
                    // The buffer only holds MPEG-TS, so let the player try the server's own stream.
                    current != null && shift != null && e.errorCode in FORMAT_ERRORS -> {
                        halt()
                        start(current, forceHls = false)
                    }
                    // Some HLS links have no .m3u8 in the address, so the first guess is wrong.
                    current != null && film?.files.isNullOrEmpty() && !hlsRetried && e.errorCode in FORMAT_ERRORS -> {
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
        val was = channel ?: film
        stop()
        player.removeListener(listener)
        player.release()
        player = build().also { it.addListener(listener) }
        if (was != null) retry()
    }

    fun play(channel: Channel, session: SourceSession, span: Span? = null, title: String = "") {
        this.channel = channel
        film = null
        archive = span
        archiveTitle = title
        this.session = session
        tried = mutableSetOf()
        failedName = null
        budget = FailureBudget(session.source.endpoints.size * 2 + 1)
        notice = null
        wanted = true
        player.setPlaybackSpeed(1f)
        attempt(0)
    }

    /** [session] is null for recordings, which are on this device. */
    fun play(film: Film, session: SourceSession?, from: Long = 0) {
        this.film = film
        channel = null
        archive = null
        this.session = session
        filmAt = from
        tried = mutableSetOf()
        failedName = null
        budget = FailureBudget((session?.source?.endpoints?.size ?: 1) * 2 + 1)
        notice = null
        wanted = true
        if (session != null) return attempt(0)
        halt()
        error = null
        target = null
        hlsRetried = false
        player.setMediaItems(film.files.map { MediaItem.fromUri(Uri.fromFile(File(it))) })
        seekFilm(from)
        player.prepare()
        player.play()
    }

    /** Position and length of the film on screen. The length is 0 until it's known. */
    fun filmProgress(): Pair<Long, Long> {
        if (film?.files.isNullOrEmpty() || player.mediaItemCount <= 1) return (if (player.playbackState == Player.STATE_IDLE) filmAt else player.currentPosition) to player.duration.coerceAtLeast(0)
        // An interrupted recording is several files, so add up the ones before this.
        val window = Timeline.Window()
        val lengths = (0 until player.currentTimeline.windowCount).map { player.currentTimeline.getWindow(it, window).durationMs.coerceAtLeast(0) }
        return lengths.take(player.currentMediaItemIndex).sum() + player.currentPosition to lengths.sum()
    }

    fun seekFilm(to: Long) {
        if (player.mediaItemCount <= 1) return player.seekTo(maxOf(0, to))
        val window = Timeline.Window()
        var left = maxOf(0, to)
        for (i in 0 until player.currentTimeline.windowCount) {
            val length = player.currentTimeline.getWindow(i, window).durationMs
            // Lengths aren't known until each file has been opened. Stop at the first unknown one.
            if (length <= 0 || left < length || i == player.currentTimeline.windowCount - 1) return player.seekTo(i, left)
            left -= length
        }
    }

    fun setSpeed(speed: Float) = player.setPlaybackSpeed(speed)
    val speed: Float get() = player.playbackParameters.speed

    fun mute(silent: Boolean) { player.volume = if (silent) 0f else 1f }

    fun retry() {
        film?.let { return play(it, session, filmAt) }
        val c = channel ?: return
        val s = session ?: return
        play(c, s, archive, archiveTitle)
    }

    fun goLive() {
        val kept = shift?.range
        if (kept != null) {
            wanted = true
            return readFrom(shift!!, kept.last - EDGE)
        }
        val c = channel ?: return
        val s = session ?: return
        play(c, s)
    }

    /** Clock time of the picture on screen while playing the past. */
    fun archiveNow(): Long? = archive?.let { it.start + player.currentPosition }

    /** How far the picture is behind the channel, in milliseconds. Only known while [canRewind]. */
    fun behind(): Long = if (shift == null) 0 else (System.currentTimeMillis() - shiftFrom - player.currentPosition).coerceAtLeast(0)

    /** Moves by [seconds]. Returns false if this stream can't. */
    fun skip(seconds: Int): Boolean {
        if (film != null) {
            if (!player.isCurrentMediaItemSeekable && player.mediaItemCount <= 1) return false
            seekFilm(filmProgress().first + seconds * 1_000L)
            return true
        }
        shift?.let { return shiftBy(it, seconds) }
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

    private fun shiftBy(s: Timeshift, seconds: Int): Boolean {
        val have = s.range ?: return false
        val to = shiftFrom + player.currentPosition + seconds * 1_000L
        // Starting right at the end would only stall.
        if (seconds < 0 || behind() > 2 * EDGE) readFrom(s, minOf(to, have.last - EDGE))
        return true
    }

    private fun readFrom(s: Timeshift, time: Long) {
        val reader = s.readerAt(time)
        shiftFrom = reader.time
        val source = ProgressiveMediaSource.Factory { BufferSource(reader) }.createMediaSource(MediaItem.fromUri("live://buffer"))
        player.setMediaSource(source)
        player.prepare()
        player.playWhenReady = wanted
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
        if (wanted && error == null) { wanted = false; player.pause() } else resume()
    }

    /** Without a buffer on disk, live video can't sit paused for long, so start again from the live edge. */
    fun resume() {
        if (channel == null && film == null) return
        wanted = true
        if (player.playbackState == Player.STATE_IDLE) retry() else if (archive != null || film != null || shift != null) player.play() else {
            player.seekToDefaultPosition()
            player.play()
        }
    }

    fun stop() {
        if (film != null && player.playbackState != Player.STATE_IDLE) filmAt = filmProgress().first
        halt()
    }

    private fun halt() {
        work?.cancel()
        stall?.cancel()
        player.stop()
        shift?.close()
        shift = null
        canRewind = false
    }

    fun clear() {
        stop()
        player.clearMediaItems()
        channel = null
        film = null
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
        val c = channel
        val f = film
        if (c == null && f == null) return
        error = null
        buffering = true
        halt()
        val seen = tried
        val span = archive
        fun find() = if (f != null) s.nextTarget(f, seen) else s.nextTarget(c!!, seen, span)
        val keep = alone && f == null && span == null && settings.pauseMinutes > 0
        work = scope.launch {
            delay(waitMs)
            val next = withContext(Dispatchers.IO) {
                find() ?: run {
                    // Every server has had a turn. Start over; the budget ends this if none recover.
                    seen.clear()
                    find()
                }
            }
            onStatusChanged()
            if (next == null) return@launch giveUp()
            hlsRetried = false
            if (keep) startShifted(next) else start(next, forceHls = false)
        }
    }

    /** Plays through a buffer on disk where the stream allows it, and straight from the server where it doesn't. */
    private suspend fun startShifted(next: PlayTarget) {
        var feed: LiveFeed? = null
        var made: Timeshift? = null
        try {
            withContext(Dispatchers.IO) {
                if (!Timeshift.hasRoom(context)) return@withContext
                val f = LiveFeed.open(fetcher, next.url) ?: return@withContext
                feed = f
                if (f.isTs && f.oneQuality) made = runCatching { Timeshift(context, f, settings.pauseMinutes) }.getOrNull()
                if (made == null) f.close()
            }
            val s = made
            if (s == null) return start(next, forceHls = false)
            // From here [halt] closes it.
            shift = s
            made = null
            feed = null
            target = next
            canRewind = true
            readFrom(s, 0)
        } catch (e: IOException) {
            target = next
            // Leave this job first: moving on cancels it.
            scope.launch { if (target === next) onFailure() }
        } catch (e: LoginRejectedException) {
            target = next
            scope.launch { if (target === next) onFailure() }
        } finally {
            // Only still set if this was cancelled or failed partway.
            val left = feed
            if (made != null) made?.close() else if (left != null) thread { left.close() }
        }
    }

    private fun start(next: PlayTarget, forceHls: Boolean) {
        target = next
        val item = MediaItem.Builder().setUri(next.url)
        if (forceHls || next.url.substringBefore('?').endsWith(".m3u8", true)) item.setMimeType(MimeTypes.APPLICATION_M3U8)
        if (film != null) player.setMediaItem(item.build(), filmAt) else player.setMediaItem(item.build())
        player.prepare()
        player.playWhenReady = wanted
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
        if (film != null && player.mediaItemCount <= 1 && player.currentPosition > 0) filmAt = player.currentPosition
        // Servers drop paused viewers. That's no reason to start playing again; [resume] reconnects.
        if (!wanted && error == null) return halt()
        val s = session ?: return giveUp()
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
        halt()
        buffering = false
        val count = session?.source?.endpoints?.size ?: 0
        error = if (film != null) { if (session == null) "This recording couldn't be played." else if (count > 1) "None of your $count servers could play this." else "This isn't playing right now." }
        else if (archive != null) "This program couldn't be played. The server may no longer have it." else if (count > 1) "None of your $count servers could play this channel." else "This channel isn't playing right now."
    }

    private companion object {
        /** How close to the newest part of the buffer still leaves enough to start playing at once. */
        const val EDGE = 4_000L
        val FORMAT_ERRORS = setOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        )
    }
}
