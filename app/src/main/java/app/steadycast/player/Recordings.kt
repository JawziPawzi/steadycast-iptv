package app.steadycast.player

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import app.steadycast.player.core.Recording
import app.steadycast.player.core.RecordingState
import app.steadycast.player.core.Schedule
import java.io.File

/**
 * What's recorded and what's due. Kept apart from the app's settings because [RecordingService]
 * works while the app is closed, and two writers to one file would undo each other's changes.
 */
object Recordings {
    var list by mutableStateOf<List<Recording>>(emptyList())
        private set
    private var loaded = false

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "recordings.json"))

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val saved = runCatching {
            Gson().fromJson<List<Recording>>(String(file(context).readFully()), object : TypeToken<List<Recording>>() {}.type)
        }.getOrNull().orEmpty()
        list = Schedule.recover(saved, System.currentTimeMillis())
        if (list != saved) save(context)
    }

    @Synchronized
    fun add(context: Context, r: Recording) {
        list = (list + r).sortedBy { it.start }
        save(context)
        arm(context)
    }

    @Synchronized
    fun change(context: Context, id: String, edit: (Recording) -> Recording) {
        list = list.map { if (it.id == id) edit(it) else it }
        save(context)
    }

    /** Marks what was missed, so it doesn't look as if it's still to come. */
    @Synchronized
    fun expire(context: Context) {
        val next = Schedule.expire(list, System.currentTimeMillis())
        if (next != list) { list = next; save(context) }
    }

    /** Also deletes its files. */
    @Synchronized
    fun remove(context: Context, id: String) {
        list.firstOrNull { it.id == id }?.files?.forEach { File(it).delete() }
        list = list.filter { it.id != id }
        save(context)
        arm(context)
    }

    fun get(id: String) = list.firstOrNull { it.id == id }

    private fun save(context: Context) {
        val f = file(context)
        val out = runCatching { f.startWrite() }.getOrNull() ?: return
        try {
            out.write(Gson().toJson(list).toByteArray())
            f.finishWrite(out)
        } catch (e: java.io.IOException) {
            f.failWrite(out)
        }
    }

    /** Sets the device's alarm for the next recording, or starts it if it's due. */
    fun arm(context: Context) {
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val now = System.currentTimeMillis()
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        fun start(id: Int) = Intent(context, RecordingService::class.java).let { if (Build.VERSION.SDK_INT >= 26) PendingIntent.getForegroundService(context, id, it, flags) else PendingIntent.getService(context, id, it, flags) }
        val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        // Goes off every minute while recording. It does nothing unless the app was closed, and then carries on with the recording.
        // Not "while idle", because Android limits those, and the next recording needs one.
        val check = start(2)
        val checkAt = Schedule.nextCheck(list, now)
        when {
            checkAt == null -> alarms.cancel(check)
            exact -> alarms.setExact(AlarmManager.RTC_WAKEUP, checkAt, check)
            else -> alarms.set(AlarmManager.RTC_WAKEUP, checkAt, check)
        }
        val wake = start(1)
        val next = Schedule.nextStart(list, now) ?: return alarms.cancel(wake)
        if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(next, now), wake)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(next, now), wake)
    }

    /** Starts whatever is due straight away, for use while the app is on screen. */
    fun startDue(context: Context) {
        if (Schedule.due(list, System.currentTimeMillis()).isNotEmpty()) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, RecordingService::class.java)) }
        }
    }

    /** The device's storage and any USB drive or card, with free space in bytes. */
    fun places(context: Context): List<Pair<String, File>> {
        val all = context.getExternalFilesDirs(Environment.DIRECTORY_MOVIES).filterNotNull().filter { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }
        return all.ifEmpty { listOf(File(context.filesDir, "recordings")) }.mapIndexed { i, f -> (if (i == 0) "This device" else "External storage${if (i > 1) " $i" else ""}") to f }
    }

    /** Goes back to the device itself if the chosen drive has been unplugged. */
    fun folder(context: Context, chosen: Int): File = places(context).let { it.getOrNull(chosen) ?: it.first() }.second.apply { mkdirs() }

    fun playable(r: Recording) = r.state != RecordingState.SCHEDULED && r.files.any { File(it).length() > 0 }
}
