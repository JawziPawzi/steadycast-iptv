package app.steadycast.player

import android.accessibilityservice.AccessibilityService
import android.os.Process
import android.util.Log
import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.steadycast.player.core.Fetcher
import app.steadycast.player.core.Film
import app.steadycast.player.core.FilmKind
import app.steadycast.player.core.RecordingState
import app.steadycast.player.core.Release
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Movies, series, recording, pausing live TV, multiview, custom groups and channel order. */
@RunWith(AndroidJUnit4::class)
class FeaturesTest : DeviceTest() {
    @Test
    fun everythingBesidesLiveChannels() {
        Store(app).save(AppConfig(listOf(source)))
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: AppModel
            scenario.onActivity { model = ViewModelProvider(it)[AppModel::class.java]; seen = model }
            fun ui(act: () -> Unit) = scenario.onActivity { act() }
            fun <T> read(get: () -> T): T { var v: T? = null; keys.runOnMainSync { v = get() }; @Suppress("UNCHECKED_CAST") return v as T }
            waitFor("channels") { model.channels.size == 12 }
            if (tv) keys.setInTouchMode(false)

            // Pause and rewind live TV
            ui { model.play(model.channels[1]) { model.screen = Screen.PLAYER } }
            waitFor("live playback") { model.player.playing }
            assertTrue("Live TV should be kept for rewinding", read { model.player.canRewind })
            ui { model.player.togglePlay() }
            Thread.sleep(8_000)
            assertTrue("Should stay paused", read { !model.player.playing && model.player.error == null })
            ui { model.player.togglePlay() }
            waitFor("playback after a pause") { model.player.playing }
            val late = read { model.player.behind() }
            assertTrue("Should carry on from where it was paused, but is $late ms behind", late >= 7_000)
            Thread.sleep(3_000)
            ui { assertTrue(model.player.skip(-10)) }
            waitFor("playback after rewinding") { model.player.playing && model.player.behind() > late + 1_000 }
            Thread.sleep(2_000)
            shot("6-behind-live")
            ui { model.player.goLive() }
            waitFor("return to live") { model.player.playing && model.player.behind() < late }

            for (minutes in listOf(30, 0)) {
                ui { model.change(model.settings.copy(pauseMinutes = minutes)); model.play(model.channels[1]) { model.screen = Screen.PLAYER } }
                waitFor("playback with $minutes minutes of rewind") { model.player.playing }
                Thread.sleep(8_000)
                val before = Process.getElapsedCpuTime()
                Thread.sleep(10_000)
                Log.i("SteadycastTest", "Watching with $minutes minutes of rewind uses ${(Process.getElapsedCpuTime() - before) / 100}% of one core")
            }
            ui { model.change(model.settings.copy(pauseMinutes = 30)) }

            // Record one channel while watching another
            ui { val t = System.currentTimeMillis(); model.record(model.channels[2], "Winter Cup", t, t + 60_000, padded = false) }
            waitFor("recording to start") { Recordings.list.any { it.state == RecordingState.RECORDING && it.files.isNotEmpty() } }
            assertTrue("Watching shouldn't stop", read { model.player.playing })
            ui { model.screen = Screen.RECORDINGS }
            Thread.sleep(2_000)
            shot("7-recording")
            waitFor("recording to finish", 120) { Recordings.list.single().state == RecordingState.DONE }
            val r = read { Recordings.list.single() }
            assertTrue("Recording is empty", File(r.files.single()).length() > 100_000)
            ui { model.play(r) }
            waitFor("the recording to play") { model.player.playing && model.player.film?.title == "Winter Cup" }
            shot("7b-playing-recording")
            ui { model.back() }
            waitFor("Back to the recordings") { model.screen == Screen.RECORDINGS && model.player.film == null }

            // One that starts later, from the device's alarm
            ui { val t = System.currentTimeMillis(); model.record(model.channels[3], "Bread School", t + 10_000, t + 50_000, padded = false) }
            assertEquals(RecordingState.SCHEDULED, read { Recordings.list.first { it.title == "Bread School" }.state })
            waitFor("the scheduled recording", 120) { Recordings.list.first { it.title == "Bread School" }.let { it.state == RecordingState.DONE && it.bytes > 0 } }
            shot("7c-recordings")
            ui { model.removeRecording(r) }
            assertTrue("Deleting should remove the file", !File(r.files.single()).exists())

            // Movies
            ui { model.screen = Screen.MOVIES }
            waitFor("movies") { model.library.items(FilmKind.MOVIE).size == 30 && !model.library.views.getValue(FilmKind.MOVIE).rows.isNullOrEmpty() }
            Thread.sleep(2_000)
            shot("8-movies")
            if (tv) press(KeyEvent.KEYCODE_DPAD_CENTER) else ui { model.showDetails(model.library.items(FilmKind.MOVIE)[0]) }
            waitFor("movie details") { model.screen == Screen.DETAILS && model.library.details[model.detail?.key]?.plot?.startsWith("A made-up film") == true }
            Thread.sleep(1_500)
            shot("8b-movie")
            if (tv) press(KeyEvent.KEYCODE_DPAD_CENTER) else ui { model.play(Film.movie(model.detail!!)) }
            waitFor("the movie to play") { model.player.playing && model.player.film != null }
            assertTrue("Expected Backup 2, got ${read { model.activeIds }}", "c" in read { model.activeIds })
            if (tv) {
                Thread.sleep(1_500)
                press(KeyEvent.KEYCODE_DPAD_RIGHT)
                waitFor("Right to skip ahead") { model.player.playing && model.player.filmProgress().first > 28_000 }
                press(KeyEvent.KEYCODE_DPAD_CENTER)
            } else ui { model.player.seekFilm(35_000) }
            waitFor("the movie after skipping") { model.player.playing }
            Thread.sleep(1_500)
            shot("8c-watching-movie")
            if (tv) { press(KeyEvent.KEYCODE_BACK); press(KeyEvent.KEYCODE_BACK) } else ui { model.back() }
            waitFor("Back to the details") { model.screen == Screen.DETAILS && model.player.film == null }
            val movie = read { model.detail!! }
            assertTrue("The place should be saved", read { model.config.progress[movie.key]!!.position } > 28_000)
            Thread.sleep(1_000)
            shot("8d-resume")
            ui { model.play(Film.movie(movie)) }
            waitFor("the movie to resume") { model.player.playing && model.player.filmProgress().first > 28_000 }
            ui { model.back(); model.screen = Screen.MOVIES }

            // The suggestions, now that something has been watched
            val view = model.library.views.getValue(FilmKind.MOVIE)
            waitFor("suggestions from what was watched") { view.rows.orEmpty().let { r -> r.firstOrNull()?.id == "watching" && r[0].items.single().key == movie.key && r.any { it.id == "like:0" } } }
            assertTrue("French movies shouldn't be suggested", read { view.rows!!.none { r -> r.items.any { it.category.startsWith("FR") } } })
            if (tv) {
                ui { view.row = null; view.spots.clear(); model.screen = Screen.LIVE }
                Thread.sleep(1_000)
                ui { model.screen = Screen.MOVIES }
                Thread.sleep(2_000)
                fun where() = read { val r = view.rows!!.first { it.id == view.row }; r.id to r.items[view.spots[r.id]!!].key }
                val ids = read { view.rows!!.map { it.id } }
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_RIGHT)
                val spot = where()
                assertEquals(ids[1] to read { view.rows!![1].items[2].key }, spot)
                waitFor("the title's description") { model.library.details[spot.second] != null }
                Thread.sleep(1_500)
                shot("8e-for-you")
                press(KeyEvent.KEYCODE_DPAD_DOWN)
                assertEquals("A new row starts at its first title", ids[2] to read { view.rows!![2].items[0].key }, where())
                shot("8f-for-you-next-row")
                press(KeyEvent.KEYCODE_DPAD_UP)
                assertEquals("Going back up returns to the same title", spot, where())
                press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("the title to open") { model.screen == Screen.DETAILS && model.detail?.key == spot.second }
                press(KeyEvent.KEYCODE_BACK)
                waitFor("Back to the suggestions") { model.screen == Screen.MOVIES }
                Thread.sleep(1_500)
                press(KeyEvent.KEYCODE_DPAD_RIGHT)
                assertEquals("Back should return to the same place", ids[1] to read { view.rows!![1].items[3].key }, where())
            } else { Thread.sleep(2_000); shot("8e-for-you") }

            // Series, and going on to the next episode
            ui { model.screen = Screen.SERIES }
            waitFor("series") { model.library.items(FilmKind.SERIES).size == 1 }
            ui { model.showDetails(model.library.items(FilmKind.SERIES)[0]) }
            waitFor("episodes") { model.library.details[model.detail?.key]?.episodes?.size == 4 }
            Thread.sleep(1_500)
            shot("9-series")
            ui { val show = model.detail!!; model.play(Film.episode(show, model.library.details[show.key]!!.episodes[1])) }
            waitFor("the episode to play") { model.player.playing }
            ui { model.player.seekFilm(57_000) }
            waitFor("the next season to start") { model.player.playing && model.player.film?.episode?.let { it.season == 2 && it.number == 1 } == true }
            ui { model.back() }

            // Custom groups and channel order
            ui {
                model.showAll()
                model.screen = Screen.LIVE
                model.addGroup("Evenings", model.channels[4])
                val id = model.config.customGroups.single().id
                model.addToGroup(model.channels[1], id)
                model.customGroup = id
                assertEquals(listOf("Late Reel", "Harbor 5"), model.visibleChannels().map { it.name })
                model.move(model.channels[1], 0)
                assertEquals(listOf("Harbor 5", "Late Reel"), model.visibleChannels().map { it.name })
            }
            Thread.sleep(1_500)
            shot("10-own-group")
            ui {
                model.showAll()
                model.move(model.channels[7], 0)
                assertEquals(listOf("Northline News", "Open Road", "Harbor 5"), model.visibleChannels().take(3).map { it.name })
                model.popup = Popup.Move(model.channels[7])
            }
            Thread.sleep(1_500)
            shot("10b-move")
            if (tv) {
                press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_CENTER)
                waitFor("Down to move the channel") { model.visibleChannels()[2].name == "Open Road" }
            }
            ui { model.popup = null; model.resetOrder(); assertEquals("Harbor 5", model.visibleChannels()[1].name) }

            // Group order, with the remote where there is one
            ui { model.popup = Popup.MoveGroup(AppConfig.GROUPS, "Shows", "Shows") }
            Thread.sleep(1_500)
            shot("10d-move-group")
            if (tv) press(KeyEvent.KEYCODE_DPAD_CENTER) else ui { model.moveGroup(AppConfig.GROUPS, "Shows", 0) }
            waitFor("the group to move up") { model.liveGroups().map { it.name } == listOf("Shows", "News") }
            assertEquals("All channels follow the groups", "Northline News", read { model.visibleChannels().last().name })
            ui {
                model.popup = null
                model.addGroup("Mornings")
                model.moveGroup(AppModel.OWN, model.config.customGroups.last().id, 0)
                assertEquals(listOf("Mornings", "Evenings"), model.config.customGroups.map { it.name })
                model.removeGroup(model.config.customGroups[0].id)
                val films = model.groupsIn(FilmKind.MOVIE.name).map { it.first }
                assertEquals(4, films.size)
                model.moveGroup(FilmKind.MOVIE.name, films[3], 0)
                assertEquals(listOf(films[3]) + films.take(3), model.groupsIn(FilmKind.MOVIE.name).map { it.first })
                model.resetGroupOrder()
                assertEquals("Northline News", model.visibleChannels()[0].name)
                assertEquals(films, model.groupsIn(FilmKind.MOVIE.name).map { it.first })
            }

            // Channels near a ZIP code
            val near = runBlocking { model.nearZip("60601") }!!.second
            assertEquals(listOf("US: ABC 7 Chicago WLS HD", "US| FOX 32 Chicago"), near.local.map { it.name })
            assertEquals(listOf("US: ESPN 2 FHD", "US: CNN HD"), near.cable.map { it.name })
            if (tv) {
                ui { model.screen = Screen.SEARCH }
                Thread.sleep(1_500)
                settle()
                keys.sendStringSync("60601")
            } else ui { model.query = "60601" }
            Thread.sleep(3_000)
            settle()
            shot("10c-zip-code")
            ui { model.query = ""; model.saveGroup("Near Chicago, IL", near.local + near.cable); model.saveGroup("Near Chicago, IL", near.local) }
            assertEquals("Saving again should replace it", listOf(2), read { model.config.customGroups.filter { it.name == "Near Chicago, IL" }.map { it.channels.size } })
            ui { model.screen = Screen.LIVE }

            // Multiview
            ui { model.play(model.channels[1]) }
            waitFor("a channel before multiview") { model.player.playing }
            ui { model.openMultiview(model.channels[2]) }
            waitFor("two channels") { model.multi.tiles.size == 2 && model.multi.tiles.all { it.playing } }
            Thread.sleep(2_000)
            shot("11-multiview")
            if (tv) {
                ui { model.multi.listenTo(1) }
                press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_LEFT)
                waitFor("the remote to move the sound") { model.multi.active == 0 && model.multi.tiles[0].player.volume == 1f && model.multi.tiles[1].player.volume == 0f }
            }
            ui { model.back() }
            waitFor("multiview to close") { model.screen == Screen.LIVE && model.multi.tiles.isEmpty() }

            // Updating, up to Android's own question
            val own = File(app.applicationInfo.sourceDir)
            val hash = MessageDigest.getInstance("SHA-256").digest(own.readBytes()).joinToString("") { "%02x".format(it) }
            val local = Fetcher { own.inputStream() }
            val good = Release("9.0", "https://github.com/", own.length(), hash)
            runBlocking { Updater.install(app, good.copy(sha256 = "0".repeat(64)), local) }
            assertEquals("A damaged download must not be installed", "The download failed", read { Updater.note })
            ui { model.screen = Screen.SETTINGS }
            runBlocking { Updater.install(app, good, local) }
            waitFor("Android to ask about the update") { keys.uiAutomation.rootInActiveWindow?.packageName?.contains("packageinstaller") == true }
            Thread.sleep(1_500)
            shot("12-update")
            keys.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            waitFor("the update to be canceled") { Updater.note == "Canceled" }
            ui { model.screen = Screen.LIVE }

            // ci/run_on_device.sh checks this one, because it needs the app to be closed.
            ui { model.change(model.settings.copy(startOnBoot = true)) }
            waitFor("everything to be saved") { Store(app).load()!!.let { it.settings.startOnBoot && it.customGroups.size == 2 && it.progress.isNotEmpty() } }
        }
    }
}
