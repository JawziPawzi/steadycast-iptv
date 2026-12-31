package com.iveyc905.understudy

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.iveyc905.understudy.core.Endpoint
import com.iveyc905.understudy.core.Health
import com.iveyc905.understudy.core.Programme
import com.iveyc905.understudy.core.Size
import com.iveyc905.understudy.core.Source
import com.iveyc905.understudy.core.ThemeName
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
            scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java]; seen = model }

            waitFor("channels") { model.channels.size == 8 }
            assertEquals(Health.DOWN, model.statuses["a"]?.health)
            waitFor("guide") { model.epg.isNotEmpty() }
            Thread.sleep(3_000)
            shot("1-live")

            // Hide the first group. On TV, do it the way a person would: with the remote.
            val keys = InstrumentationRegistry.getInstrumentation()
            val tv = app.packageManager.hasSystemFeature("android.software.leanback")
            if (tv) keys.setInTouchMode(false)
            scenario.onActivity { model.screen = Screen.GROUPS }
            Thread.sleep(3_000)
            if (tv) keys.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            else scenario.onActivity { model.setHidden(listOf("s|News"), true) }
            waitFor("group to hide") { model.shown.size == 7 && model.visibleChannels().none { it.category == "News" } }
            Thread.sleep(1_000)
            shot("1b-groups")
            if (tv) {
                keys.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                keys.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("second group to hide") { model.shown.isEmpty() }
                keys.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("second group to show") { model.shown.size == 7 }
                keys.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                waitFor("back to the guide") { model.screen == Screen.LIVE }
            } else scenario.onActivity { model.screen = Screen.LIVE }
            Thread.sleep(2_000)
            shot("1c-guide-without-news")
            waitFor("choice to be saved") { Store(app).load()!!.hiddenGroups == setOf("s|News") }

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

            fun press(code: Int) { keys.sendKeyDownUpSync(code); Thread.sleep(700) }
            fun hold(code: Int) {
                val t = SystemClock.uptimeMillis()
                keys.sendKeySync(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
                for (n in 1..3) { Thread.sleep(200); keys.sendKeySync(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN, code, n)) }
                keys.sendKeySync(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
                Thread.sleep(1_000)
            }
            if (tv) {
                Thread.sleep(4_000) // Let the banner go.
                press(KeyEvent.KEYCODE_DPAD_UP)
                waitFor("Up to change channel") { model.player.channel?.name == "Field Sports" && model.player.playing }
                press(KeyEvent.KEYCODE_DPAD_RIGHT)
                waitFor("Right to go to the last channel") { model.player.channel?.name == "Harbor 5" && model.player.playing }
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                shot("3b-controls")
                assertTrue("OK shouldn't pause", model.player.playing)
                press(KeyEvent.KEYCODE_BACK)
                waitFor("Back closes controls only") { model.screen == Screen.PLAYER }
                press(KeyEvent.KEYCODE_DPAD_LEFT)
                Thread.sleep(1_500)
                shot("3c-channel-list")
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("choosing from the channel list") { model.player.channel?.name == "Field Sports" && model.player.playing }
                hold(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("Hold OK for the menu") { model.popup is Popup.Choose }
                shot("3d-menu")
                press(KeyEvent.KEYCODE_BACK)
                waitFor("menu to close") { model.popup == null && model.screen == Screen.PLAYER }
                press(KeyEvent.KEYCODE_4)
                waitFor("channel number") { model.player.channel?.name == "Kitchen Table" && model.player.playing }
            } else {
                scenario.onActivity { model.zap(1) }
                waitFor("next channel") { model.player.channel?.name == "Field Sports" && model.player.playing }
            }

            // Catch-up
            val harbor = model.channels[1]
            assertTrue("Channel should have catch-up", harbor.catchupDays > 0)
            scenario.onActivity { model.popup = Popup.Programs(harbor) }
            Thread.sleep(4_000)
            shot("3e-programs")
            scenario.onActivity {
                model.popup = null
                model.playProgramme(harbor, Programme(System.currentTimeMillis() - 7_200_000, System.currentTimeMillis() - 3_600_000, "Earlier show"))
            }
            waitFor("catch-up") { model.player.archive != null && model.player.playing }
            scenario.onActivity { model.player.goLive() }
            waitFor("return to live") { model.player.archive == null && model.player.playing }

            // Locks
            scenario.onActivity { model.setPin("1234"); model.lockNow(); model.lockChannel(model.channels[3], true) }
            waitFor("PIN prompt") { model.popup is Popup.Ask }
            scenario.onActivity {
                val ask = model.popup as Popup.Ask
                assertNotNull("Wrong PIN must be refused", ask.done("9999"))
                assertNull(ask.done("1234"))
                model.popup = null
                model.lockNow()
                model.play(model.channels[3])
                assertEquals("Locked channel must not play", "Harbor 5", model.player.channel?.name)
                model.popup = null
                model.setPin("")
            }

            // Settings that rebuild the player shouldn't stop playback.
            scenario.onActivity { model.change(model.settings.copy(buffer = Size.LARGE, theme = ThemeName.NAVY, guideHours = 3)) }
            waitFor("playback after a settings change") { model.player.playing }

            if (tv) {
                scenario.onActivity { model.screen = Screen.LIVE }
                Thread.sleep(3_000)
                shot("3f-guide-navy")
                press(KeyEvent.KEYCODE_DPAD_LEFT)
                waitFor("Left to open groups") { model.groupsOpen }
                shot("3g-groups-panel")
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("Favorites from the groups panel") { model.favoritesOnly && !model.groupsOpen }
                scenario.onActivity { model.showAll() }
                Thread.sleep(1_500)
                hold(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("Hold OK for channel options") { model.popup is Popup.Choose }
                shot("3h-channel-options")
                press(KeyEvent.KEYCODE_BACK)
            }
            scenario.onActivity { model.screen = Screen.SETTINGS }
            Thread.sleep(2_000)
            shot("3i-settings")
            if (tv) {
                press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_RIGHT)
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("a setting's choices") { (model.popup as? Popup.Choose)?.title == "Hours shown" }
                shot("3j-setting-choice")
                press(KeyEvent.KEYCODE_DPAD_UP); press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("the setting to change") { model.settings.guideHours == 2 && model.popup == null }
            }
            waitFor("settings to be saved") { Store(app).load()!!.settings == model.settings }

            scenario.onActivity { model.screen = Screen.SERVERS }
            Thread.sleep(3_000)
            shot("4-servers")

            scenario.onActivity { model.editTarget = EditTarget("s"); model.screen = Screen.EDIT }
            Thread.sleep(2_000)
            shot("5-add-backup")
        }
    }

    private var seen: AppModel? = null

    private fun waitFor(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < end) {
            var ok = false
            InstrumentationRegistry.getInstrumentation().runOnMainSync { ok = check() }
            if (ok) return
            Thread.sleep(250)
        }
        shot("failed-waiting-for-${what.replace(' ', '-')}")
        val m = seen
        throw AssertionError("Timed out waiting for $what. channel=${m?.player?.channel?.name} playing=${m?.player?.playing} error=${m?.player?.error} popup=${m?.popup} screen=${m?.screen}")
    }

    private fun shot(name: String) {
        val dir = File(app.getExternalFilesDir(null), "shots").apply { mkdirs() }
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
