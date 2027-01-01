package app.steadycast.player

import android.content.Context
import android.os.Build
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.steadycast.player.core.BackupPlan
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Makes backups every few days, on the device or a USB drive. Only while the app is open,
 * as nothing worth backing up changes while it's closed.
 */
class AutoBackup(
    private val context: Context,
    private val scope: CoroutineScope,
    private val config: () -> AppConfig,
    private val update: (AppConfig) -> Unit,
    private val seal: suspend (password: String) -> ByteArray,
    private val say: (String) -> Unit,
) {
    /** One that can be restored. */
    class Saved(val place: String, val file: File) { val name: String get() = file.name }

    var busy by mutableStateOf(false)
        private set
    private val plan get() = config().backup

    fun change(edit: BackupPlan.() -> BackupPlan) = update(config().let { it.copy(backup = it.backup.edit()) })

    fun runIfDue() { if (plan.due(System.currentTimeMillis())) run(asked = false) }

    fun run(asked: Boolean = true) {
        // An empty setup, such as after clearing the app, mustn't push out backups worth having.
        if (config().sources.isEmpty()) { if (asked) say("There's nothing to back up yet."); return }
        if (busy || plan.password.isEmpty()) return
        busy = true
        scope.launch {
            val before = plan.problem
            val problem = try { save(); "" } catch (e: IOException) { reason(e) } finally { busy = false }
            val t = System.currentTimeMillis()
            change { copy(triedAt = t, madeAt = if (problem.isEmpty()) t else madeAt, problem = problem) }
            // Once is enough for trouble nobody asked about.
            if (problem.isNotEmpty() && (asked || problem != before)) say(problem) else if (asked) say("Backup saved.")
        }
    }

    private suspend fun save() {
        val p = plan
        val data = seal(p.password)
        val model = Build.MODEL.orEmpty().replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(40)
        val name = "Steadycast $model ${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())}.bin"
        withContext(Dispatchers.IO) {
            val folder = places().getOrNull(p.place)?.second ?: throw StorageGoneException()
            folder.mkdirs()
            val part = File(folder, "$name.part")
            try {
                part.writeBytes(data)
                if (!part.renameTo(File(folder, name))) throw IOException("Not renamed")
            } finally {
                part.delete()
            }
            files(folder).drop(p.keep).forEach { it.delete() }
        }
    }

    private class StorageGoneException : IOException("No storage")

    private fun reason(e: IOException) =
        if (e is StorageGoneException) "Backup failed. Its storage is unplugged." else "Backup failed. The file couldn't be saved."

    /** The device's storage and any USB drive or card. */
    fun places(): List<Pair<String, File>> {
        val all = context.getExternalFilesDirs("Backups").filterNotNull().filter { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }
        return all.ifEmpty { listOf(File(context.filesDir, "backups")) }.mapIndexed { i, f -> (if (i == 0) "This device" else "External storage${if (i > 1) " $i" else ""}") to f }
    }

    /** The date at the end of the name. A copied file's own date may be wrong. */
    private fun stamp(f: File) = f.name.takeLast(23)

    private fun files(folder: File) = folder.listFiles { f -> f.name.endsWith(".bin") }.orEmpty().sortedByDescending { stamp(it) }

    /** Everything that could be restored, newest first. */
    suspend fun find(): List<Saved> = withContext(Dispatchers.IO) {
        places().flatMap { (name, folder) -> files(folder).map { Saved(name, it) } }.sortedByDescending { stamp(it.file) }
    }

    suspend fun read(s: Saved): ByteArray? = withContext(Dispatchers.IO) { try { s.file.readBytes() } catch (e: IOException) { null } }
}
