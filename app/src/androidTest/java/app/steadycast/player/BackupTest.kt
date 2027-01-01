package app.steadycast.player

import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.steadycast.player.core.Backup
import app.steadycast.player.core.BackupPlan
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Automatic backups on the device. */
@RunWith(AndroidJUnit4::class)
class BackupTest : DeviceTest() {
    @Test
    fun automaticBackups() {
        Store(app).save(AppConfig(listOf(source)))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: AppModel
            scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java]; seen = model }
            fun ui(act: () -> Unit) = scenario.onActivity { act() }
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
            assertEquals("Only two are kept", 2, local.size)

            // What's in it, and what isn't
            val file = runBlocking { model.backups.read(local[0]) }
            assertNotNull(file)
            val inside = Store(app).fromJson(Backup.open(file!!, "a password")!!)
            assertEquals(source, inside.sources.single())
            assertEquals("The password stays out", BackupPlan(), inside.backup)

            // The settings page
            ui { model.screen = Screen.SETTINGS }
            Thread.sleep(1_500)
            if (tv) {
                for (n in 1..10) press(KeyEvent.KEYCODE_DPAD_DOWN)
                press(KeyEvent.KEYCODE_DPAD_RIGHT)
                shot("32-backup-settings")
                press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("the places") { (model.popup as? Popup.Choose)?.title == "Save backups to" }
                ui { model.popup = null }
            }

            // Restoring
            ui { model.toggleFavorite(model.channels[2]) }
            var right = true
            ui { model.viewModelScope.launch { right = model.restoreBackup(file, "wrong one") } }
            waitFor("the wrong password") { !right }
            ui { model.viewModelScope.launch { right = model.restoreBackup(file, "a password") } }
            waitFor("the backup to be restored") { right && model.config.favorites == setOf(key) }
            assertTrue("This device keeps its own backup settings", model.config.backup.run { every == 1 && password == "a password" })
            waitFor("it to be saved") { Store(app).load()!!.favorites == setOf(key) }
        }
    }
}
