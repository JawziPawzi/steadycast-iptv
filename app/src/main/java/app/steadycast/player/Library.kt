package app.steadycast.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.steadycast.player.core.FilmDetails
import app.steadycast.player.core.FilmItem
import app.steadycast.player.core.FilmKind
import app.steadycast.player.core.FilmRow
import app.steadycast.player.core.LoginRejectedException
import app.steadycast.player.core.SourceSession
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Movies and series. They're only fetched when someone opens them, because the lists can be huge. */
class Library(private val scope: CoroutineScope, private val sessions: () -> List<SourceSession>) {
    private class Shelf {
        var items by mutableStateOf<List<FilmItem>>(emptyList())
        var loading by mutableStateOf(false)
        var problem by mutableStateOf<String?>(null)
        var job: Job? = null
        var done = false
    }

    /** What someone is looking at on a shelf, kept so that coming back from a film returns to the same place. */
    class View {
        /** A provider's group, one of the names below, or null for everything. */
        var group by mutableStateOf<String?>(HOME)
        var query by mutableStateOf("")
        var last: String? = null
        /** The rows on the first page, and who they were made for: they mustn't show what has since been hidden or locked. */
        var rows by mutableStateOf<List<FilmRow>?>(null)
        var rowsFor: Any? = null
        /** The row someone was in, and how far along each one. */
        var row: String? = null
        val spots = mutableStateMapOf<String, Int>()
    }

    val views = FilmKind.entries.associateWith { View() }
    private val shelves = FilmKind.entries.associateWith { Shelf() }
    /** Loaded details by item key. */
    val details = mutableStateMapOf<String, FilmDetails>()

    fun items(kind: FilmKind) = shelves.getValue(kind).items
    fun loading(kind: FilmKind) = shelves.getValue(kind).loading
    fun problem(kind: FilmKind) = shelves.getValue(kind).problem

    fun open(kind: FilmKind, refresh: Boolean = false) {
        val s = shelves.getValue(kind)
        if (!refresh && (s.done || s.job?.isActive == true)) return
        s.job?.cancel()
        s.loading = true
        s.problem = null
        s.job = scope.launch {
            val from = sessions()
            val found = ArrayList<FilmItem>()
            var failed = 0
            for (session in from) {
                try {
                    found += withContext(Dispatchers.IO) { session.films(kind, refresh) }
                } catch (e: IOException) { failed++ } catch (e: LoginRejectedException) { failed++ }
                s.items = found.toList()
            }
            if (failed > 0) s.problem = if (found.isEmpty()) "Your servers didn't respond." else "Some of your servers didn't respond."
            // Ask again next time if anything was missed.
            s.done = failed == 0 && from.isNotEmpty()
            s.loading = false
        }
    }

    /** Returns false if the servers couldn't be reached. */
    suspend fun loadDetails(item: FilmItem): Boolean {
        if (item.key in details) return true
        val session = sessions().firstOrNull { it.source.id == item.sourceId } ?: return false
        val found = withContext(Dispatchers.IO) { try { session.details(item) } catch (e: IOException) { null } catch (e: LoginRejectedException) { null } } ?: return false
        details[item.key] = found
        return true
    }

    /** Forgets everything, for when the servers change. */
    fun reset() {
        details.clear()
        views.values.forEach { it.rows = null; it.row = null; it.spots.clear() }
        shelves.values.forEach { it.job?.cancel(); it.items = emptyList(); it.loading = false; it.problem = null; it.done = false }
    }

    companion object {
        // A provider's group can't contain these characters, so the names can't clash.
        const val HOME = "\u0000home"
        const val FAVORITES = "\u0000favorites"
        const val WATCHING = "\u0000watching"
    }
}
