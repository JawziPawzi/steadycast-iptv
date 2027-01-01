package app.steadycast.player.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** Sends one request and returns whatever came back, errors included. */
fun interface Web {
    class Reply(val code: Int, val body: ByteArray)

    @Throws(IOException::class)
    fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): Reply
}

class HttpWeb : Web {
    override fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): Web.Reply {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            // The requests carry a sign-in, so they only go where they were sent.
            c.instanceFollowRedirects = false
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            val from = if (code >= 400) c.errorStream else c.inputStream
            return Web.Reply(code, from?.use { it.readBytes() } ?: ByteArray(0))
        } finally {
            c.disconnect()
        }
    }
}

/** Google no longer accepts the sign-in, so someone has to sign in again. */
class SignedOutException : IOException("Signed out of Google")

/**
 * Keeps backups in someone's Google Drive. It asks only for the files it made itself, and signs in with a code
 * typed on another device, which works on a Fire TV too. Calls block, so run them off the main thread.
 */
class GoogleDrive(private val clientId: String, private val clientSecret: String, private val web: Web = HttpWeb()) {
    class Code(val user: String, val page: String, val device: String, val seconds: Int, val every: Int)
    class Saved(val id: String, val name: String, val time: Long, val device: String)

    sealed interface Answer {
        class Done(val token: String) : Answer
        data object Waiting : Answer
        data object SlowDown : Answer
        data object Refused : Answer
        data object Expired : Answer
        /** Waiting longer won't help. */
        class Failed(val why: String) : Answer
    }

    fun startSignIn(): Code {
        val r = form("$LOGIN/device/code", "client_id" to clientId, "scope" to SCOPE)
        if (r.code != 200) throw GoogleException(runCatching { json(r).text("error") }.getOrDefault("").ifEmpty { "HTTP ${r.code}" })
        val o = json(r)
        val code = Code(o.text("user_code"), o.text("verification_url").ifEmpty { o.text("verification_uri") }, o.text("device_code"), o.text("expires_in").toIntOrNull() ?: 1_800, o.text("interval").toIntOrNull() ?: 5)
        if (code.user.isEmpty() || code.device.isEmpty() || !code.page.startsWith("https://")) throw IOException("Google sent an unexpected answer")
        return code
    }

    /** Whether someone has typed the code in yet. */
    fun checkSignIn(code: Code): Answer {
        val r = form("$LOGIN/token", "client_id" to clientId, "client_secret" to clientSecret, "device_code" to code.device, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code")
        val o = json(r)
        if (r.code == 200) {
            // The box for Drive on Google's page can be left empty.
            if (o.text("scope").let { it.isNotEmpty() && SCOPE !in it.split(' ') }) return Answer.Refused
            return Answer.Done(o.text("refresh_token").ifEmpty { throw IOException("Google sent an unexpected answer") })
        }
        return when (val e = o.text("error")) {
            "authorization_pending" -> Answer.Waiting
            "slow_down" -> Answer.SlowDown
            "access_denied" -> Answer.Refused
            "expired_token", "invalid_grant" -> Answer.Expired
            else -> if (r.code >= 500) Answer.Waiting else Answer.Failed(e.ifEmpty { "HTTP ${r.code}" })
        }
    }

    fun signOut(token: String) { form("$LOGIN/revoke", "token" to token) }

    /** Newest first, from every device on the account. */
    fun list(token: String): List<Saved> = list(Access(token))

    private fun list(a: Access): List<Saved> = find(a, "backup").map { f ->
        val time = time(f.text("createdTime"))
        Saved(f.text("id"), f.text("name"), time, f.getAsJsonObject("appProperties")?.text("device").orEmpty())
    }.sortedByDescending { it.time }

    fun read(token: String, id: String): ByteArray = Access(token).call("GET", "$FILES/${enc(id)}?alt=media").body

    /** Saves a backup, then deletes [device]'s oldest ones beyond [keep]. */
    fun save(token: String, name: String, device: String, data: ByteArray, keep: Int) {
        val a = Access(token)
        val folder = find(a, "folder").firstOrNull()?.text("id") ?: json(
            a.call("POST", "$FILES?fields=id", "application/json; charset=UTF-8", about("Steadycast backups", "folder").apply { addProperty("mimeType", "application/vnd.google-apps.folder") }.toString().toByteArray()),
        ).text("id")
        val about = about(name, "backup").apply {
            getAsJsonObject("appProperties").addProperty("device", device)
            add("parents", com.google.gson.JsonArray().apply { add(folder) })
        }
        val line = "steadycast-" + UUID.randomUUID()
        val body = "--$line\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$about\r\n--$line\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray() + data + "\r\n--$line--\r\n".toByteArray()
        val made = json(a.call("POST", "$UPLOAD?uploadType=multipart&fields=id", "multipart/related; boundary=$line", body)).text("id")
        if (made.isEmpty()) throw IOException("Google sent an unexpected answer")
        // The backup is safe by now, so trouble here can wait until next time.
        try {
            list(a).filter { it.device == device && it.id != made }.drop(maxOf(keep, 1) - 1).forEach { a.call("DELETE", "$FILES/${enc(it.id)}") }
        } catch (e: IOException) { }
    }

    /** "2027-01-01T16:15:00.000Z". java.time would need Android 8. */
    private fun time(s: String) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s, ParsePosition(0))?.time ?: 0

    private fun about(name: String, what: String) = JsonObject().apply {
        addProperty("name", name)
        add("appProperties", JsonObject().apply { addProperty(MARK, what) })
    }

    private fun find(a: Access, what: String): List<JsonObject> {
        val q = "appProperties has { key='$MARK' and value='$what' } and trashed = false"
        val o = json(a.call("GET", "$FILES?pageSize=1000&spaces=drive&orderBy=${enc("createdTime desc")}&fields=${enc("files(id,name,createdTime,appProperties)")}&q=${enc(q)}"))
        return o.getAsJsonArray("files")?.filterIsInstance<JsonObject>().orEmpty()
    }

    /** Permission for the next hour, bought with the lasting one. */
    private inner class Access(token: String) {
        private val key: String

        init {
            val r = form("$LOGIN/token", "client_id" to clientId, "client_secret" to clientSecret, "refresh_token" to token, "grant_type" to "refresh_token")
            if (r.code != 200) throw if (runCatching { json(r).text("error") }.getOrNull() == "invalid_grant") SignedOutException() else IOException("Google answered HTTP ${r.code}")
            key = json(r).text("access_token")
        }

        fun call(method: String, url: String, type: String? = null, body: ByteArray? = null): Web.Reply {
            val r = web.send(method, url, mapOf("Authorization" to "Bearer $key") + if (type != null) mapOf("Content-Type" to type) else emptyMap(), body)
            if (r.code == 403 && "storageQuotaExceeded" in r.body.decodeToString()) throw DriveFullException()
            if (r.code !in 200..299) throw IOException("Google Drive answered HTTP ${r.code}")
            return r
        }
    }

    private fun form(url: String, vararg fields: Pair<String, String>) =
        web.send("POST", url, mapOf("Content-Type" to "application/x-www-form-urlencoded"), fields.joinToString("&") { (k, v) -> "$k=${enc(v)}" }.toByteArray())

    private fun json(r: Web.Reply) = runCatching { JsonParser.parseString(r.body.decodeToString()) as JsonObject }.getOrNull() ?: throw IOException("Google sent an unexpected answer")
    private fun JsonObject.text(k: String) = get(k)?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private companion object {
        const val LOGIN = "https://oauth2.googleapis.com"
        const val FILES = "https://www.googleapis.com/drive/v3/files"
        const val UPLOAD = "https://www.googleapis.com/upload/drive/v3/files"
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val MARK = "steadycast"
    }
}

/** Google answered, but not with what was asked for. */
class GoogleException(val why: String) : IOException("Google answered $why")

class DriveFullException : IOException("Google Drive is full")
