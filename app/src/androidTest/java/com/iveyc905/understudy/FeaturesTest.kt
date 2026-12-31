package com.iveyc905.understudy

import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.iveyc905.understudy.core.Film
import com.iveyc905.understudy.core.FilmKind
import com.iveyc905.understudy.core.RecordingState
import java.io.File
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
            waitFor("channels") { model.channels.size == 8 }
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
            shot("6-behind-live")
            ui { model.player.goLive() }
            waitFor("return to live") { model.player.playing && model.player.behind() < late }

            // Record one channel while watching another
            ui { val t = System.currentTimeMillis(); model.record(model.channels[2], "Winter Cup", t, t + 20_000, padded = false) }
            waitFor("recording to start") { Recordings.list.any { it.state == RecordingState.RECORDING && it.files.isNotEmpty() } }
            assertTrue("Watching shouldn't stop", read { model.player.playing })
            ui { model.screen = Screen.RECORDINGS }
            Thread.sleep(2_000)
            shot("7-recording")
            waitFor("recording to finish") { Recordings.list.single().state == RecordingState.DONE }
            val r = read { Recordings.list.single() }
            assertTrue("Recording is empty", File(r.files.single()).length() > 100_000)
            ui { model.play(r) }
            waitFor("the recording to play") { model.player.playing && model.player.film?.title == "Winter Cup" }
            shot("7b-playing-recording")
            ui { model.back() }
            waitFor("Back to the recordings") { model.screen == Screen.RECORDINGS && model.player.film == null }

            // One that starts later, from the device's alarm
            ui { val t = System.currentTimeMillis(); model.record(model.channels[3], "Bread School", t + 6_000, t + 18_000, padded = false) }
            assertEquals(RecordingState.SCHEDULED, read { Recordings.list.first { it.title == "Bread School" }.state })
            waitFor("the scheduled recording") { Recordings.list.first { it.title == "Bread School" }.let { it.state == RecordingState.DONE && it.bytes > 0 } }
            shot("7c-recordings")
            ui { model.removeRecording(r) }
            assertTrue("Deleting should remove the file", !File(r.files.single()).exists())

            // Movies
            ui { model.screen = Screen.MOVIES }
            waitFor("movies") { model.library.items(FilmKind.MOVIE).size == 6 }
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
            ui { model.back() }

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

            // ci/run_on_device.sh checks this one, because it needs the app to be closed.
            ui { model.change(model.settings.copy(startOnBoot = true)) }
            waitFor("everything to be saved") { Store(app).load()!!.let { it.settings.startOnBoot && it.customGroups.size == 1 && it.progress.isNotEmpty() } }
        }
    }
}
