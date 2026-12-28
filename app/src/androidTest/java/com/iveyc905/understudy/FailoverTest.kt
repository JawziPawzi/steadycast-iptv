package com.iveyc905.understudy

import android.graphics.Bitmap
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.iveyc905.understudy.core.Endpoint
import com.iveyc905.understudy.core.Health
import com.iveyc905.understudy.core.Source
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Needs ci/fake_server.py running on the host. */
@RunWith(AndroidJUnit4::class)
class FailoverTest {
    private val app = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test
    fun playsFromTheServerThatWorks() {
        val host = "http://10.0.2.2"
        val source = Source(
            id = "s", name = "Home TV", username = "demo", password = "demo",
            endpoints = listOf(
                Endpoint("a", "Primary", "$host:9000"),
                Endpoint("b", "Backup 1", "$host:9001"),
                Endpoint("c", "Backup 2", "$host:9002"),
            ),
        )
        Store(app).save(AppConfig(listOf(source)))
        assertEquals("Saved settings should read back", source, Store(app).load()!!.sources.single())

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: AppModel
            scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java] }

            waitFor("channels") { model.channels.size == 8 }
            assertEquals(Health.DOWN, model.statuses["a"]?.health)
            waitFor("guide") { model.epg.isNotEmpty() }
            Thread.sleep(3_000)
            shot("1-live")

            scenario.onActivity { model.play(model.channels[1]) }
            waitFor("playback") { model.player.playing }
            assertTrue("Expected Backup 2, got ${model.activeIds}", "c" in model.activeIds)
            assertNotNull("The switch should be announced", model.player.notice)
            Thread.sleep(2_000)
            shot("2-playing")

            scenario.onActivity { model.screen = Screen.PLAYER }
            Thread.sleep(3_000)
            assertTrue("Playback should continue in full screen", model.player.playing)
            shot("3-full-screen")

            scenario.onActivity { model.zap(1) }
            waitFor("next channel") { model.player.channel?.name == "Field Sports" && model.player.playing }

            scenario.onActivity { model.screen = Screen.SERVERS }
            Thread.sleep(3_000)
            shot("4-servers")

            scenario.onActivity { model.editTarget = EditTarget("s"); model.screen = Screen.EDIT }
            Thread.sleep(2_000)
            shot("5-add-backup")
        }
    }

    private fun waitFor(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < end) {
            var ok = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync { ok = check() }
            if (ok) return
            Thread.sleep(250)
        }
        shot("failed-waiting-for-${what.replace(' ', '-')}")
        throw AssertionError("Timed out waiting for $what")
    }

    private fun shot(name: String) {
        val dir = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
