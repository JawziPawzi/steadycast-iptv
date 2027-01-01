package app.steadycast.player.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.net.URLDecoder
import org.junit.Assert.*
import org.junit.Test

/** A pretend Google, as far as the app uses it. */
class FakeGoogle : Web {
    class Stored(val about: JsonObject, val data: ByteArray, val time: String)
    val files = LinkedHashMap<String, Stored>()
    var waits = 1
    var refuse = ""
    var signedOut = false
    var full = false
    var made = 0

    override fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): Web.Reply {
        fun say(s: String, code: Int = 200) = Web.Reply(code, s.toByteArray())
        val sent = body?.toString(Charsets.ISO_8859_1).orEmpty()
        if (url.startsWith("https://oauth2.googleapis.com/")) {
            val f = sent.split("&").associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), "UTF-8") }
            return when {
                url.endsWith("/device/code") -> say("""{"device_code":"dev","user_code":"ABCD-EFGH","expires_in":1800,"interval":1,"verification_url":"https://www.google.com/device"}""")
                url.endsWith("/revoke") -> { signedOut = true; say("{}") }
                f["client_secret"] != "secret" -> say("""{"error":"invalid_client"}""", 401)
                f["device_code"] == "dev" -> when {
                    refuse.isNotEmpty() -> say("""{"error":"$refuse"}""", 403)
                    waits-- > 0 -> say("""{"error":"authorization_pending"}""", 428)
                    else -> say("""{"access_token":"a","refresh_token":"lasting","scope":"https://www.googleapis.com/auth/drive.file"}""")
                }
                f["refresh_token"] == "lasting" && !signedOut -> say("""{"access_token":"a"}""")
                else -> say("""{"error":"invalid_grant"}""", 400)
            }
        }
        if (headers["Authorization"] != "Bearer a") return say("{}", 401)
        val id = url.substringAfter("/files/", "").substringBefore("?")
        return when {
            method == "DELETE" -> if (files.remove(id) != null) say("", 204) else say("{}", 404)
            method == "GET" && id.isNotEmpty() -> files[id]?.let { Web.Reply(200, it.data) } ?: say("{}", 404)
            method == "GET" -> {
                val what = URLDecoder.decode(url, "UTF-8").substringAfter("value='").substringBefore("'")
                say(files.filter { it.value.about.getAsJsonObject("appProperties")["steadycast"].asString == what }.entries.joinToString(",", """{"files":[""", "]}") { (k, v) ->
                    v.about.deepCopy().apply { addProperty("id", k); addProperty("createdTime", v.time) }.toString()
                })
            }
            full -> say("""{"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}""", 403)
            else -> {
                val many = "uploadType=multipart" in url
                val parts = if (many) sent.split("--" + headers.getValue("Content-Type").substringAfter("boundary=")) else listOf("", "\r\n\r\n" + sent)
                val about = JsonParser.parseString(parts[1].substringAfter("\r\n\r\n").toByteArray(Charsets.ISO_8859_1).decodeToString()).asJsonObject
                val data = if (many) parts[2].substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1) else ByteArray(0)
                files["f${++made}"] = Stored(about, data, "2027-01-01T10:%02d:00.000Z".format(made))
                say("""{"id":"f$made"}""")
            }
        }
    }
}

class DriveTest {
    private val google = FakeGoogle()
    private val drive = GoogleDrive("id", "secret", google)

    @Test fun signingIn() {
        val code = drive.startSignIn()
        assertEquals("ABCD-EFGH", code.user)
        assertEquals(GoogleDrive.Answer.Waiting, drive.checkSignIn(code))
        assertEquals("lasting", (drive.checkSignIn(code) as GoogleDrive.Answer.Done).token)
        google.refuse = "slow_down"; assertEquals(GoogleDrive.Answer.SlowDown, drive.checkSignIn(code))
        google.refuse = "access_denied"; assertEquals(GoogleDrive.Answer.Refused, drive.checkSignIn(code))
        google.refuse = "expired_token"; assertEquals(GoogleDrive.Answer.Expired, drive.checkSignIn(code))
        assertEquals("invalid_client", (GoogleDrive("id", "wrong", google).checkSignIn(code) as GoogleDrive.Answer.Failed).why)
        val noDrive = Web { _, _, _, _ -> Web.Reply(200, """{"refresh_token":"x","scope":"openid"}""".toByteArray()) }
        assertEquals("The box for Drive was left empty", GoogleDrive.Answer.Refused, GoogleDrive("id", "secret", noDrive).checkSignIn(code))
    }

    @Test fun savingAndReading() {
        val data = ByteArray(256) { it.toByte() } + "\r\n--x".toByteArray()
        for (n in 1..4) drive.save("lasting", "TV é $n", "tv", data, 3)
        drive.save("lasting", "Phone", "phone", data, 1)
        val all = drive.list("lasting")
        assertEquals("Only the device's own old ones go", listOf("Phone", "TV é 4", "TV é 3", "TV é 2"), all.map { it.name })
        assertEquals(1798797960000L, all[0].time)
        assertArrayEquals(data, drive.read("lasting", all[1].id))
        val folders = google.files.filter { it.value.about["name"].asString == "Steadycast backups" }.keys
        assertEquals("One folder, used every time", folders.toList(), google.files.values.mapNotNull { it.about.getAsJsonArray("parents")?.single()?.asString }.distinct())
    }

    @Test fun whenGoogleSaysNo() {
        google.full = true
        assertThrows(DriveFullException::class.java) { drive.save("lasting", "a", "tv", ByteArray(1), 3) }
        drive.signOut("lasting")
        assertThrows(SignedOutException::class.java) { drive.list("lasting") }
        val broken = GoogleDrive("id", "secret") { _, _, _, _ -> Web.Reply(502, "<html>".toByteArray()) }
        assertFalse(assertThrows(IOException::class.java) { broken.list("lasting") } is SignedOutException)
    }

    @Test fun whenBackupsAreDue() {
        val day = BackupPlan.DAY
        val p = BackupPlan(every = 3, password = "secret")
        assertTrue(p.due(10 * day))
        assertFalse(p.copy(every = 0).due(10 * day)); assertFalse(p.copy(password = "").due(10 * day))
        assertFalse(p.copy(madeAt = 8 * day).due(10 * day)); assertTrue(p.copy(madeAt = 7 * day).due(10 * day))
        val failed = p.copy(problem = "No", triedAt = 10 * day)
        assertFalse("Waits an hour", failed.due(10 * day + 60_000)); assertTrue(failed.due(10 * day + BackupPlan.HOUR))
        assertTrue("The clock was wrong", p.copy(madeAt = 99 * day).due(10 * day))
    }
}
