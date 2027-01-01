package app.steadycast.player

import android.content.Context
import android.os.Build
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.steadycast.player.core.BackupPlan
import app.steadycast.player.core.DriveFullException
import app.steadycast.player.core.GoogleDrive
import app.steadycast.player.core.GoogleException
import app.steadycast.player.core.SignedOutException
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Makes backups every few days, in Google Drive or on the device. Only while the app is open,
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
    /** One that can be restored. [id] is for Google Drive and [file] for this device. */
    class Saved(val name: String, val place: String, val time: Long, val id: String = "", val file: File? = null)

    /** Null if this build has no Google client. Tests put a pretend one here. */
    var drive = if (BuildConfig.GOOGLE_CLIENT_ID.isEmpty() || BuildConfig.GOOGLE_CLIENT_SECRET.isEmpty()) null else GoogleDrive(BuildConfig.GOOGLE_CLIENT_ID, BuildConfig.GOOGLE_CLIENT_SECRET)
    var busy by mutableStateOf(false)
        private set
    private var signingIn: Job? = null
    private val plan get() = config().backup

    fun change(edit: BackupPlan.() -> BackupPlan) = update(config().let { it.copy(backup = it.backup.edit()) })

    fun runIfDue() { if (plan.due(System.currentTimeMillis())) run(asked = false) }

    fun run(asked: Boolean = true) {
        // An empty setup, such as on a new device, mustn't push out backups worth having.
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
        if (plan.device.isEmpty()) change { copy(device = UUID.randomUUID().toString()) }
        val p = plan
        val data = seal(p.password)
        val model = Build.MODEL.orEmpty().replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(40)
        val name = "Steadycast $model ${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date())}.bin"
        withContext(Dispatchers.IO) {
            if (p.drive) {
                if (p.token.isEmpty()) throw SignedOutException()
                (drive ?: throw IOException("No Google client")).save(p.token, name, p.device, data, p.keep)
            } else {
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
    }

    private class StorageGoneException : IOException("No storage")

    private fun reason(e: IOException) = when (e) {
        is SignedOutException -> { change { copy(token = "") }; "Backup failed. Sign in to Google Drive again." }
        is DriveFullException -> "Backup failed. Your Google Drive is full."
        is StorageGoneException -> "Backup failed. Its storage is unplugged."
        else -> if (plan.drive) "Backup failed. Google Drive couldn't be reached." else "Backup failed. The file couldn't be saved."
    }

    /** The device's storage and any USB drive or card. */
    fun places(): List<Pair<String, File>> {
        val all = context.getExternalFilesDirs("Backups").filterNotNull().filter { Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }
        return all.ifEmpty { listOf(File(context.filesDir, "backups")) }.mapIndexed { i, f -> (if (i == 0) "This device" else "External storage${if (i > 1) " $i" else ""}") to f }
    }

    /** Newest first. The date is in the name, and a copied file's own date may be wrong. */
    private fun files(folder: File) = folder.listFiles { f -> f.name.endsWith(".bin") }.orEmpty().sortedByDescending { it.name.takeLast(23) }

    /** Everything that could be restored, newest first, and what couldn't be looked at. */
    suspend fun find(): Pair<List<Saved>, String> {
        val token = plan.token
        val g = drive
        var problem = ""
        val all = withContext(Dispatchers.IO) { places().flatMap { (name, folder) -> files(folder).map { Saved(it.name, name, it.lastModified(), file = it) } } } +
            if (g == null || token.isEmpty()) emptyList() else try {
                withContext(Dispatchers.IO) { g.list(token) }.map { Saved(it.name, "Google Drive", it.time, it.id) }
            } catch (e: IOException) {
                problem = if (e is SignedOutException) { change { copy(token = "") }; "Sign in to Google Drive again to see the backups there." } else "Google Drive couldn't be reached."
                emptyList()
            }
        return all.sortedByDescending { it.time } to problem
    }

    suspend fun read(s: Saved): ByteArray? {
        val token = plan.token
        return withContext(Dispatchers.IO) { try { s.file?.readBytes() ?: drive?.read(token, s.id) } catch (e: IOException) { null } }
    }

    /** Shows a code through [onCode], then waits for someone to type it in. [done] gets what went wrong, or null. */
    fun signIn(onCode: (GoogleDrive.Code) -> Unit, done: (String?) -> Unit) {
        val g = drive ?: return
        signingIn?.cancel()
        signingIn = scope.launch {
            val code = try { withContext(Dispatchers.IO) { g.startSignIn() } } catch (e: IOException) { return@launch done(if (e is GoogleException) "Google didn't allow signing in (${e.why})." else "Google couldn't be reached.") }
            onCode(code)
            var wait = maxOf(code.every, 1)
            val end = System.currentTimeMillis() + code.seconds * 1_000L
            while (System.currentTimeMillis() < end) {
                delay(wait * 1_000L)
                // The connection can drop while someone is off in their browser.
                val answer = try { withContext(Dispatchers.IO) { g.checkSignIn(code) } } catch (e: IOException) { GoogleDrive.Answer.Waiting }
                when (answer) {
                    is GoogleDrive.Answer.Done -> { change { copy(token = answer.token, problem = "") }; return@launch done(null) }
                    GoogleDrive.Answer.Waiting -> Unit
                    GoogleDrive.Answer.SlowDown -> wait += 5
                    GoogleDrive.Answer.Refused -> return@launch done("Google Drive wasn't allowed, so you're not signed in.")
                    GoogleDrive.Answer.Expired -> break
                    is GoogleDrive.Answer.Failed -> return@launch done("Google didn't allow signing in (${answer.why}).")
                }
            }
            done("The code ran out. Try again.")
        }
    }

    fun cancelSignIn() { signingIn?.cancel() }

    fun signOut() {
        val token = plan.token
        change { copy(token = "", every = if (drive) 0 else every) }
        val g = drive ?: return
        // Tell Google too. If that fails, the sign-in is still gone from here.
        scope.launch(Dispatchers.IO) { runCatching { g.signOut(token) } }
    }
}
