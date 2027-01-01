package app.steadycast.player

import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.steadycast.player.core.Settings
import java.io.File
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opening the app while the provider is down. */
@RunWith(AndroidJUnit4::class)
class SavedListsTest : DeviceTest() {
    private fun outage(on: Boolean) = URL("http://10.0.2.2:9002/outage?on=${if (on) 1 else 0}").readText()

    private fun open(then: (AppModel) -> Unit) = ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        lateinit var model: AppModel
        scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java]; seen = model }
        then(model)
    }

    @Test
    fun channelsAndGuideSurviveAnOutage() {
        val dir = File(app.noBackupFilesDir, "lists")
        dir.deleteRecursively()
        // This may run last, and ci/run_on_device.sh then restarts the device to see the app open.
        Store(app).save(AppConfig(listOf(source), settings = Settings(startOnBoot = true)))
        fun saved(kind: String) = dir.listFiles().orEmpty().any { it.name.endsWith(".$kind") }
        open { model ->
            waitFor("channels") { model.channels.size == 12 }
            waitFor("guide") { model.epg.size >= 3 }
            waitFor("the channels to be saved") { saved("channels") }
        }
        waitFor("the guide to be saved on the way out") { saved("guide") }
        try {
            outage(true)
            open { model ->
                waitFor("last time's channels") { model.channels.size == 12 }
                waitFor("last time's guide") { model.epg.size >= 3 }
                waitFor("word that they're old") { model.problem.orEmpty().contains("Showing its channels from") }
                assertEquals("Still there after the servers failed", 12, model.channels.size)
                assertTrue(model.epg.isNotEmpty())
                Thread.sleep(1_500)
                shot("40-provider-down")
                keys.runOnMainSync { model.play(model.channels[4]) { model.screen = Screen.PLAYER } }
                waitFor("a stream that still works") { model.player.playing }
                keys.runOnMainSync { model.screen = Screen.LIVE }
                outage(false)
                waitFor("the server to be noticed", 200) { model.problem == null && model.loading == 0 }
                assertEquals(12, model.channels.size)
            }
        } finally {
            outage(false)
        }
    }
}
