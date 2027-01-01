package app.steadycast.player

import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.steadycast.player.core.Backup
import app.steadycast.player.core.BackupPlan
import app.steadycast.player.core.GoogleDrive
import app.steadycast.player.core.Web
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Automatic backups, on the device and in a pretend Google Drive. */
@RunWith(AndroidJUnit4::class)
class BackupTest : DeviceTest() {
    private var allowed = false
    private var stored: ByteArray? = null

    private val google = Web { method, url, headers, body ->
        fun say(s: String, code: Int = 200) = Web.Reply(code, s.toByteArray())
        val sent = body?.toString(Charsets.ISO_8859_1).orEmpty()
        when {
            url.endsWith("/device/code") -> say("""{"device_code":"d","user_code":"ABCD-EFGH","expires_in":1800,"interval":1,"verification_url":"https://www.google.com/device"}""")
            "device_code" in sent && !allowed -> say("""{"error":"authorization_pending"}""", 428)
            url.endsWith("/token") -> say("""{"access_token":"a","refresh_token":"lasting"}""")
            "uploadType=multipart" in url -> {
                val edge = "--" + headers.getValue("Content-Type").substringAfter("boundary=")
                stored = sent.split(edge)[2].substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1)
                say("""{"id":"b"}""")
            }
            method == "GET" && "alt=media" in url -> Web.Reply(200, stored!!)
            method == "GET" -> say(if (stored == null) """{"files":[]}""" else """{"files":[{"id":"b","name":"Steadycast Drive one.bin","createdTime":"2030-01-01T10:00:00.000Z"}]}""")
            else -> say("""{"id":"folder"}""")
        }
    }

    @Test
    fun automaticBackups() {
        Store(app).save(AppConfig(listOf(source)))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: AppModel
            scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java]; seen = model }
            fun ui(act: () -> Unit) = scenario.onActivity { act() }
            fun pick(label: String) = ui { (model.popup as Popup.Choose).options.first { it.label == label }.let { model.popup = null; it.pick() } }
            waitFor("channels") { model.channels.size == 12 }
            val key = model.channels[2].key
            ui { model.toggleFavorite(model.channels[2]) }

            // On the device, as often as it's told to and no more
            ui { model.backups.change { copy(every = 1, password = "a password", keep = 2) }; model.backups.runIfDue() }
            waitFor("a backup") { !model.backups.busy && model.config.backup.madeAt > 0 }
            assertEquals("", model.config.backup.problem)
            assertFalse(model.config.backup.due(System.currentTimeMillis()))
            repeat(2) {
                Thread.sleep(1_100) // Names go by the second.
                val before = model.config.backup.madeAt
                ui { model.backups.run() }
                waitFor("another backup") { model.config.backup.madeAt > before }
            }
            val local = runBlocking { model.backups.find() }
            assertEquals("Only two are kept", 2, local.first.size)

            // What's in it, and what isn't
            val file = runBlocking { model.backups.read(local.first[0]) }
            assertNotNull(file)
            val inside = Store(app).fromJson(Backup.open(file!!, "a password")!!)
            assertEquals(source, inside.sources.single())
            assertEquals("The password and sign-in stay out", BackupPlan(), inside.backup)

            // Google Drive, through the settings
            ui { model.backups.drive = GoogleDrive("id", "secret", google); model.screen = Screen.SETTINGS }
            Thread.sleep(1_500)
            if (tv) {
                for (n in 1..10) press(KeyEvent.KEYCODE_DPAD_DOWN)
                press(KeyEvent.KEYCODE_DPAD_RIGHT)
                shot("32-backup-settings")
                press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("the places") { (model.popup as? Popup.Choose)?.title == "Save backups to" }
                pick("Google Drive")
                waitFor("the code") { (model.popup as? Popup.Choose)?.title == "Your code is ABCD-EFGH" }
                Thread.sleep(1_000)
                shot("33-drive-code")
                assertEquals("", model.config.backup.token)
                allowed = true
                waitFor("being signed in") { model.popup == null && model.config.backup.run { token == "lasting" && drive } }
            } else ui { model.backups.change { copy(drive = true, token = "lasting") } }
            val before = model.config.backup.madeAt
            ui { model.backups.run() }
            waitFor("a backup in Drive") { model.config.backup.madeAt > before && stored != null }

            // As if on a new device
            ui { model.toggleFavorite(model.channels[2]) }
            val all = runBlocking { model.backups.find() }
            assertEquals("", all.second)
            assertEquals(listOf("Google Drive", "This device", "This device"), all.first.map { it.place })
            val fromDrive = runBlocking { model.backups.read(all.first[0]) }!!
            var right = true
            ui { model.viewModelScope.launch { right = model.restoreBackup(fromDrive, "wrong one") } }
            waitFor("the wrong password") { !right }
            ui { model.viewModelScope.launch { right = model.restoreBackup(fromDrive, "a password") } }
            waitFor("the backup to be restored") { right && model.config.favorites == setOf(key) }
            assertTrue("This device stays signed in", model.config.backup.run { token == "lasting" && password == "a password" })
            waitFor("it to be saved") { Store(app).load()!!.backup.token == "lasting" }
        }
    }
}
