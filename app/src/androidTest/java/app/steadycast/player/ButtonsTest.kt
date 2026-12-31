package app.steadycast.player

import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.steadycast.player.core.GuideAction
import app.steadycast.player.core.PlayerAction
import app.steadycast.player.core.Programme
import app.steadycast.player.core.RemoteButton
import app.steadycast.player.core.Settings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The remote's buttons in the guide and in full screen, and tidier channel names. FeaturesTest has to run after this one. */
@RunWith(AndroidJUnit4::class)
class ButtonsTest : DeviceTest() {
    @Test
    fun remoteAndNames() {
        Store(app).save(AppConfig(listOf(source)))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: AppModel
            scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java]; seen = model }
            fun ui(act: () -> Unit) = scenario.onActivity { act() }
            fun <T> read(get: () -> T): T { var v: T? = null; keys.runOnMainSync { v = get() }; @Suppress("UNCHECKED_CAST") return v as T }
            waitFor("channels") { model.channels.size == 12 }
            waitFor("guide") { model.epg.size > 3 }

            // Group names. The fake server's groups are "News" and "Shows".
            ui { model.category = "Shows"; model.change(model.settings.copy(cleanNames = true, groupPrefixes = listOf("Sh"), groupSuffixes = listOf("ews"))) }
            assertEquals("Only whole words go", "Shows", read { model.groupName("Shows") })
            assertEquals("Action", read { model.change(model.settings.copy(groupPrefixes = listOf("EN -"))); model.groupName("EN - Action") })
            assertEquals("Groups still open and hide by the provider's name", 11, read { model.visibleChannels().size })
            ui { model.showAll(); model.change(Settings()) }

            // Channel names
            val before = read { model.channels.map { it.key } }
            ui { model.toggleFavorite(model.channels[8]); model.change(model.settings.copy(cleanNames = true, prefixes = listOf("US:", "US|"), suffixes = listOf("HD", "FHD"))) }
            assertEquals(listOf("CNN", "FOX 32 Chicago", "ESPN 2", "ABC 7 Chicago WLS"), read { model.shown.drop(8).map { it.name } })
            assertEquals("Keys must not change", before, read { model.channels.map { it.key } })
            val near = runBlocking { model.nearZip("60601") }!!.second
            assertEquals(listOf("ABC 7 Chicago WLS", "FOX 32 Chicago"), near.local.map { it.name })
            assertEquals(listOf("ESPN 2", "CNN"), near.cable.map { it.name })
            ui { model.rename(model.channels[8], "News") }
            assertEquals("Someone's own name wins", "News", read { model.channels[8].name })
            ui { model.rename(model.channels[8], "") }
            assertEquals("CNN", read { model.channels[8].name })
            Thread.sleep(2_000)
            shot("20-clean-names")
            ui { model.play(model.channels[8]) }
            waitFor("a channel with a shorter name to play") { model.player.playing && model.player.channel?.name == "CNN" }
            assertTrue("Backups should still match it", "c" in read { model.activeIds })
            ui { model.change(model.settings.copy(cleanNames = false)) }
            assertEquals("The name on screen should follow", "US: CNN HD", read { model.player.channel?.name })
            if (tv) buttons(model, ::ui)
        }
    }

    @Test
    fun opensOnFavorites() {
        lateinit var model: AppModel
        fun open(favorites: Set<String>, check: () -> Unit) {
            Store(app).save(AppConfig(listOf(source), favorites = favorites))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java]; seen = model }
                waitFor("channels") { model.channels.size == 12 && model.loading == 0 }
                check()
            }
        }
        var key = ""
        open(emptySet()) { key = model.channels[2].key; assertEquals("No favorites yet", 12, model.visibleChannels().size) }
        open(setOf(key)) {
            assertEquals(if (tv) listOf("Field Sports") else model.channels.map { it.name }, model.visibleChannels().map { it.name })
            Thread.sleep(2_000)
            shot("31-opens-on-favorites")
        }
        open(setOf("gone|x")) { assertEquals("Favorites that are gone", 12, model.visibleChannels().size) }
    }

    private fun buttons(model: AppModel, ui: (() -> Unit) -> Unit) {
        fun about(what: String, check: (Popup.About) -> Boolean) = waitFor(what) { (model.popup as? Popup.About)?.let(check) == true }
        fun close() { press(KeyEvent.KEYCODE_BACK); waitFor("the panel to close") { model.popup == null } }

        // Full screen
        keys.setInTouchMode(false)
        ui { model.play(model.channels[1]) { model.screen = Screen.PLAYER } }
        waitFor("full screen") { model.player.playing }
        Thread.sleep(6_000)
        press(KeyEvent.KEYCODE_CHANNEL_UP)
        shot("21-next-channel-info")
        assertEquals("Channel + only shows the next channel", "Harbor 5", model.player.channel?.name)
        press(KeyEvent.KEYCODE_CHANNEL_UP)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("OK to watch the channel shown") { model.player.channel?.name == "Kitchen Table" && model.player.playing }
        hold(KeyEvent.KEYCODE_DPAD_LEFT)
        Thread.sleep(1_500)
        shot("22-small-picture")
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        Thread.sleep(1_000)
        shot("23-groups-over-video")
        press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("a group from the player") { model.recentOnly && model.screen == Screen.PLAYER }
        press(KeyEvent.KEYCODE_BACK)
        ui { model.showAll() }
        // The app redraws itself every 20 seconds, which would hide a picture that's stuck at the wrong size.
        val end = System.currentTimeMillis() + 8_000
        while (!pictureFills() && System.currentTimeMillis() < end) Thread.sleep(250)
        shot("23b-full-size-again")
        assertTrue("The picture should fill the screen again", pictureFills())
        hold(KeyEvent.KEYCODE_DPAD_RIGHT)
        about("Hold Right for the description") { it.channel.name == "Kitchen Table" && it.programme != null }
        shot("24-description")
        close()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        Thread.sleep(1_000)
        shot("25-controls-and-recent")
        press(KeyEvent.KEYCODE_BACK)
        hold(KeyEvent.KEYCODE_DPAD_DOWN)
        waitFor("Hold Down to search") { model.screen == Screen.SEARCH }
        ui { model.screen = Screen.PLAYER }
        Thread.sleep(1_500)
        hold(KeyEvent.KEYCODE_BACK)
        waitFor("Hold Back to stop") { model.screen == Screen.LIVE && model.player.channel == null }
        assertNull("Letting go of Back shouldn't count as a press", model.flash)

        // The guide
        ui { model.play(model.channels[1]) }
        waitFor("the preview") { model.player.playing }
        // Leave and return, so the guide opens on the channel that's playing.
        ui { model.screen = Screen.SETTINGS }
        Thread.sleep(1_000)
        ui { model.screen = Screen.LIVE }
        Thread.sleep(2_000)
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        about("Play/Pause for the description") { it.channel.name == "Harbor 5" && it.programme != null }
        close()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        about("Down to move a row") { it.channel.name == "Field Sports" }
        close()
        press(KeyEvent.KEYCODE_PAGE_DOWN) // Not on the list, so nothing happens.
        press(KeyEvent.KEYCODE_CHANNEL_DOWN)
        Thread.sleep(1_000)
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        about("Channel - to move a page") { it.channel.number > 4 }
        close()
        press(KeyEvent.KEYCODE_2)
        Thread.sleep(3_000)
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        about("a channel number in the guide") { it.channel.name == "Harbor 5" }
        assertEquals("Moving in the guide doesn't change channel", "Harbor 5", model.player.channel?.name)
        close()
        // Up and Down stay in one column, however long the programs beside each other are.
        fun programme(): Programme { press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE); about("a program") { it.programme != null }; return (model.popup as Popup.About).programme!!.also { close() } }
        for (key in List(6) { KeyEvent.KEYCODE_DPAD_DOWN } + List(6) { KeyEvent.KEYCODE_DPAD_UP }) {
            press(key)
            val p = programme()
            assertTrue("Should stay on what's on now, but went to ${p.title}", System.currentTimeMillis() in p.start until p.stop)
        }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        val column = programme().start
        for (key in List(4) { KeyEvent.KEYCODE_DPAD_DOWN } + List(4) { KeyEvent.KEYCODE_DPAD_UP }) {
            press(key)
            val p = programme()
            assertTrue("Should stay in the same column, but went to ${p.title}", column in p.start until p.stop)
        }
        shot("25b-same-column")
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        hold(KeyEvent.KEYCODE_DPAD_LEFT, 8)
        waitFor("past programs to load") { model.epg[model.channels[1].key].orEmpty().any { it.stop < model.now - 3_600_000 } }
        Thread.sleep(1_500)
        shot("26-past-programs")
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        about("Hold Left for past programs") { it.channel.name == "Harbor 5" && it.programme!!.stop < model.now }
        close()
        press(KeyEvent.KEYCODE_BACK)
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        about("Back to the present") { model.now in it.programme!!.start until it.programme!!.stop }
        close()
        hold(KeyEvent.KEYCODE_DPAD_RIGHT, 26)
        press(KeyEvent.KEYCODE_BACK)
        Thread.sleep(1_000)
        for (n in 1..3) press(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        about("Right for next programs") { it.programme!!.start > model.now }
        close()
        press(KeyEvent.KEYCODE_BACK)
        hold(KeyEvent.KEYCODE_BACK)
        waitFor("Hold Back to return to full screen") { model.screen == Screen.PLAYER && model.player.channel?.name == "Harbor 5" }
        press(KeyEvent.KEYCODE_BACK)
        waitFor("Back to the guide") { model.screen == Screen.LIVE }
        Thread.sleep(1_500)
        press(KeyEvent.KEYCODE_BACK)
        waitFor("Back for the groups") { model.groupsOpen }
        press(KeyEvent.KEYCODE_BACK)
        waitFor("Back for the menu") { model.inMenu }
        shot("27-menu")
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitFor("Right to leave the menu") { !model.inMenu }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        waitFor("Right to close the groups") { !model.groupsOpen }

        // Changing them, and adding one that isn't listed
        ui {
            model.change(model.settings.copy(guideRemote = mapOf(RemoteButton.MENU to GuideAction.DESCRIPTION), remote = mapOf(RemoteButton.CHANNEL_UP to PlayerAction.NEXT_CHANNEL)))
            model.popup = Popup.Press("Add a button") { code -> model.change(model.settings.copy(guideKeys = mapOf(code to GuideAction.PROGRAMS))) }
        }
        Thread.sleep(1_000)
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertTrue("A listed button can't be added", model.popup is Popup.Press)
        shot("28-add-button")
        press(KeyEvent.KEYCODE_PROG_RED)
        waitFor("the red button to be added") { model.settings.guideKeys == mapOf(KeyEvent.KEYCODE_PROG_RED to GuideAction.PROGRAMS) && model.popup == null }
        waitFor("it to be saved") { Store(app).load()!!.settings.guideKeys.size == 1 }
        press(KeyEvent.KEYCODE_PROG_RED)
        waitFor("the red button") { model.popup is Popup.Programs }
        close()
        press(KeyEvent.KEYCODE_MENU)
        about("a changed guide button") { true }
        close()
        hold(KeyEvent.KEYCODE_BACK)
        waitFor("full screen again") { model.screen == Screen.PLAYER }
        Thread.sleep(1_500)
        press(KeyEvent.KEYCODE_CHANNEL_UP)
        waitFor("a changed player button") { model.player.channel?.name == "Field Sports" }

        // The settings pages
        ui { model.change(Settings()); model.screen = Screen.SETTINGS }
        Thread.sleep(1_500)
        for (n in 1..6) press(KeyEvent.KEYCODE_DPAD_DOWN)
        shot("29-guide-buttons")
        for (n in 1..4) press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        for (n in 1..8) press(KeyEvent.KEYCODE_DPAD_DOWN)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("prefixes found in the names") { (model.popup as? Popup.Choose)?.options?.any { it.label == "US:" } == true }
        press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_CENTER)
        waitFor("a prefix to be removed") { model.settings.cleanNames && model.settings.prefixes == listOf("US:") && model.channels[8].name == "CNN HD" }
        Thread.sleep(1_000)
        shot("30-prefixes")
        close()
    }
}
