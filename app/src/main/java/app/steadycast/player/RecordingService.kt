package app.steadycast.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.steadycast.player.core.AppFetcher
import app.steadycast.player.core.Channel
import app.steadycast.player.core.LoginRejectedException
import app.steadycast.player.core.RecordJob
import app.steadycast.player.core.Recording
import app.steadycast.player.core.RecordingState
import app.steadycast.player.core.Schedule
import app.steadycast.player.core.SourceSession
import app.steadycast.player.core.StorageException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Records in the background, so it carries on when the app is closed. Runs only while something is recording. */
class RecordingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val fetcher = AppFetcher()
    private val busy = HashSet<String>()
    private var awake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android ends the app if this doesn't happen within a few seconds, so it goes first.
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTE, notification(), type)
        Recordings.load(this)
        Recordings.expire(this)
        for (r in Schedule.due(Recordings.list, System.currentTimeMillis())) if (busy.add(r.id)) scope.launch {
            stayAwake()
            try {
                record(r)
            } finally {
                busy -= r.id
                finishIfIdle()
            }
        }
        finishIfIdle()
        // Android may not let a sticky service back into the foreground. The alarm set by [Recordings.arm] is allowed to.
        return START_NOT_STICKY
    }

    private fun finishIfIdle() {
        Recordings.arm(this)
        if (busy.isNotEmpty()) return refresh()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun record(r: Recording) {
        Recordings.change(this, r.id) { it.copy(state = RecordingState.RECORDING, note = "") }
        refresh()
        val problem = withContext(Dispatchers.IO) { capture(r) }
        Recordings.change(this, r.id) { now ->
            val any = now.files.any { File(it).length() > 0 }
            now.copy(
                state = if (any) RecordingState.DONE else RecordingState.FAILED,
                stop = minOf(now.stop, System.currentTimeMillis()),
                note = problem ?: when {
                    !any -> "None of your servers could play this channel."
                    now.files.size > 1 -> "Moved between servers ${now.files.size - 1} times, so moments may be missing."
                    else -> ""
                },
            )
        }
    }

    /** Returns what went wrong, or null. */
    private fun capture(r: Recording): String? {
        val config = Store(this).load() ?: return "The app's saved servers couldn't be read."
        val source = config.sources.firstOrNull { it.id == r.sourceId } ?: return "Its source was removed."
        val session = SourceSession(source, fetcher)
        val end = { Recordings.get(r.id)?.stop ?: 0L }
        val channel = findChannel(session, r, end) ?: return if (System.currentTimeMillis() < end()) "The channel is no longer in the list." else null
        val folder = Recordings.folder(this, config.settings.recordTo)
        val job = RecordJob(session, fetcher, channel, end)
        jobs[r.id] = job
        var bytes = r.bytes
        var savedAt = 0L
        return try {
            // Stop may have been pressed while the channel list was loading.
            if (Recordings.get(r.id)?.state != RecordingState.RECORDING) return null
            job.run({ extension ->
                val file = File(folder, Schedule.fileName(r, Recordings.get(r.id)?.files?.size ?: 0, extension))
                Recordings.change(this, r.id) { it.copy(files = it.files + file.path) }
                FileOutputStream(file)
            }) { n ->
                bytes += n
                val t = System.currentTimeMillis()
                if (t - savedAt > 15_000) {
                    savedAt = t
                    Recordings.change(this, r.id) { it.copy(bytes = bytes) }
                    if (folder.usableSpace < SPARE) throw StorageException(IOException("Nearly full"))
                }
            }
            null
        } catch (e: StorageException) {
            "Stopped because the storage is full."
        } finally {
            jobs.remove(r.id)
            Recordings.change(this, r.id) { it.copy(bytes = bytes) }
        }
    }

    /** Keeps trying, because the network may still be coming up after the device wakes. */
    private fun findChannel(session: SourceSession, r: Recording, end: () -> Long): Channel? {
        while (System.currentTimeMillis() < end()) {
            try {
                return session.loadChannels().firstOrNull { it.key == r.channelKey }
            } catch (e: IOException) {
                Thread.sleep(5_000)
            } catch (e: LoginRejectedException) {
                Thread.sleep(15_000)
            }
        }
        return null
    }

    private fun stayAwake() {
        if (awake == null) awake = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "steadycast:recording").apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION")
        if (wifi == null) wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "steadycast:recording")?.apply { setReferenceCounted(false) }
        val longest = Recordings.list.filter { it.id in busy }.maxOfOrNull { it.stop - System.currentTimeMillis() } ?: 0
        awake?.acquire(longest.coerceAtLeast(0) + 60_000)
        wifi?.acquire()
    }

    override fun onDestroy() {
        jobs.values.toList().let { all -> Thread { all.forEach { it.stop() } }.start() }
        // Only happens if Android ends the service early. Put them back so they carry on.
        busy.forEach { id -> Recordings.change(this, id) { it.copy(state = RecordingState.SCHEDULED) } }
        if (busy.isNotEmpty()) Recordings.arm(this)
        scope.cancel()
        awake?.takeIf { it.isHeld }?.release()
        wifi?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private fun refresh() = (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTE, notification())

    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= 26) (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
        val names = Recordings.list.filter { it.state == RecordingState.RECORDING }.map { it.title.ifBlank { it.channelName } }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_record)
            .setContentTitle(if (names.isEmpty()) "Preparing to record" else "Recording")
            .setContentText(names.joinToString(", "))
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
    }

    companion object {
        private const val NOTE = 1
        private const val CHANNEL = "recording"
        /** Always leave this much free. A full disk stops a TV working properly. */
        private const val SPARE = 500L * 1024 * 1024
        private val jobs = ConcurrentHashMap<String, RecordJob>()

        /** Ends a recording early and keeps what it has. */
        fun stop(context: Context, id: String) {
            Recordings.change(context, id) { it.copy(stop = System.currentTimeMillis()) }
            // Stopping closes the connection, which isn't allowed on the main thread.
            Thread { jobs[id]?.stop() }.start()
        }
    }
}
