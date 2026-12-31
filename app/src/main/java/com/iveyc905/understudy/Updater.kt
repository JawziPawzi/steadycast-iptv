package com.iveyc905.understudy

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import com.iveyc905.understudy.core.Fetcher
import com.iveyc905.understudy.core.HttpFetcher
import com.iveyc905.understudy.core.LoginRejectedException
import com.iveyc905.understudy.core.Release
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Gets new versions from the project's GitHub releases. Android shows its own prompt before it installs
 * one, and refuses any that isn't signed with the same key as this one.
 */
object Updater {
    /** What to show beside the button in Settings. */
    var note by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set

    /** The latest version, or null with [note] saying why there's nothing to install. */
    suspend fun check(fetcher: Fetcher = HttpFetcher()): Release? = whileBusy("Checking") {
        val r = Release.parse(fetcher.open("https://api.github.com/repos/${BuildConfig.REPO}/releases/latest").use { it.readBytes().decodeToString() })
        if (Release.isNewer(r.version, BuildConfig.VERSION_NAME)) r.also { note = "${it.version} is available" } else null.also { note = "Up to date" }
    }

    /** Downloads [r] and hands it to Android, which asks before installing. */
    suspend fun install(context: Context, r: Release, fetcher: Fetcher = HttpFetcher()) {
        whileBusy("Downloading") {
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                if (r.size > 0) setSize(r.size)
            }
            val id = installer.createSession(params)
            var handedOver = false
            try {
                installer.openSession(id).use { session ->
                    val hash = MessageDigest.getInstance("SHA-256")
                    session.openWrite("app.apk", 0, if (r.size > 0) r.size else -1).use { out ->
                        fetcher.open(r.url).use { from ->
                            val b = ByteArray(1 shl 16)
                            var done = 0L
                            while (true) {
                                val n = from.read(b)
                                if (n < 0) break
                                out.write(b, 0, n)
                                hash.update(b, 0, n)
                                done += n
                                if (r.size > 0) note = "Downloading ${done * 100 / r.size}%"
                            }
                            session.fsync(out)
                        }
                    }
                    val got = hash.digest().joinToString("") { "%02x".format(it) }
                    if (r.sha256.isNotEmpty() && got != r.sha256) throw IOException("Damaged download")
                    note = "Waiting for you to confirm"
                    // Android adds the result to this, so it can't be immutable.
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                    session.commit(PendingIntent.getBroadcast(context, id, Intent(context, UpdateReceiver::class.java), flags).intentSender)
                    handedOver = true
                }
            } finally {
                if (!handedOver) runCatching { installer.abandonSession(id) }
            }
        }
    }

    private suspend fun <T> whileBusy(what: String, work: suspend () -> T): T? {
        if (busy) return null
        busy = true
        note = what
        return try {
            withContext(Dispatchers.IO) { work() }
        } catch (e: IOException) {
            null.also { note = if (what == "Checking") "Couldn't reach GitHub" else "The download failed" }
        } catch (e: LoginRejectedException) {
            null.also { note = "GitHub is busy. Try again later" }
        } finally {
            busy = false
        }
    }
}

/** Hears back from Android's installer. After a successful update the app has already been closed. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val ask = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (ask == null || runCatching { context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure) Updater.note = "This device can't install updates from here"
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.note = "Updated"
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.note = "Canceled"
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> Updater.note = "Signed with a different key"
            PackageInstaller.STATUS_FAILURE_STORAGE -> Updater.note = "Not enough storage"
            else -> Updater.note = "Android didn't install it"
        }
    }
}
