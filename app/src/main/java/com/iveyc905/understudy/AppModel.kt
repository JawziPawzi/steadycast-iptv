package com.iveyc905.understudy

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iveyc905.understudy.core.Channel
import com.iveyc905.understudy.core.Endpoint
import com.iveyc905.understudy.core.EndpointStatus
import com.iveyc905.understudy.core.Fetcher
import com.iveyc905.understudy.core.Groups
import com.iveyc905.understudy.core.GuideLayout
import com.iveyc905.understudy.core.Health
import com.iveyc905.understudy.core.HttpFetcher
import com.iveyc905.understudy.core.LoginRejectedException
import com.iveyc905.understudy.core.Programme
import com.iveyc905.understudy.core.Source
import com.iveyc905.understudy.core.SourceSession
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

enum class Screen { LIVE, GROUPS, SERVERS, EDIT, PLAYER }

/** What the add/edit form is working on. Both null means a new source. */
data class EditTarget(val sourceId: String? = null, val endpointId: String? = null)

class AppModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val http = HttpFetcher()
    private val fetcher = Fetcher { url -> if (url.startsWith("file:")) File(Uri.parse(url).path!!).inputStream() else http.open(url) }
    private val sessions = HashMap<String, SourceSession>()
    private val bySource = HashMap<String, List<Channel>>()
    private val loads = HashMap<String, Job>()
    private val epgAt = HashMap<String, Long>()
    private val epgGate = Semaphore(3)
    private val saveLock = Mutex()
    private var watcher: Job? = null

    val player = PlayerController(app, viewModelScope) { refreshStatuses() }

    var config by mutableStateOf(AppConfig()); private set
    var ready by mutableStateOf(false); private set
    var screen by mutableStateOf(Screen.LIVE)
    var editTarget by mutableStateOf(EditTarget())
    var channels by mutableStateOf<List<Channel>>(emptyList()); private set
    /** [channels] without the hidden groups. */
    var shown by mutableStateOf<List<Channel>>(emptyList()); private set
    var loading by mutableIntStateOf(0); private set
    var problem by mutableStateOf<String?>(null)
    var statuses by mutableStateOf<Map<String, EndpointStatus>>(emptyMap()); private set
    var activeIds by mutableStateOf<Set<String>>(emptySet()); private set
    var now by mutableLongStateOf(System.currentTimeMillis()); private set
    var category by mutableStateOf<String?>(null)
    var favoritesOnly by mutableStateOf(false)
    var query by mutableStateOf("")
    val epg = mutableStateMapOf<String, List<Programme>>()

    init {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { store.load() }
            if (loaded == null) problem = "Your saved servers couldn't be read. Please add them again."
            config = loaded ?: AppConfig()
            ready = true
            config.sources.forEach { reload(it) }
        }
    }

    fun onForeground() {
        watcher?.cancel()
        watcher = viewModelScope.launch {
            var ticks = 0
            while (isActive) {
                now = System.currentTimeMillis()
                delay(20_000)
                if (++ticks % 3 == 0) recheckFailed()
            }
        }
        player.resume()
    }

    fun onBackground() {
        watcher?.cancel()
        player.stop()
    }

    override fun onCleared() = player.release()

    // Channels

    fun visibleChannels(): List<Channel> {
        val q = query.trim()
        // A favorite was picked by hand, so it stays in Favorites even if its group is hidden.
        return (if (favoritesOnly) channels else shown).filter { c ->
            (!favoritesOnly || c.key in config.favorites) &&
                (category == null || c.category == category) &&
                (q.isEmpty() || c.name.contains(q, true) ||
                    epg[c.key]?.let { GuideLayout.current(it, now) }?.title?.contains(q, true) == true)
        }
    }

    fun play(c: Channel) {
        val s = sessions[c.sourceId] ?: return
        player.play(c, s)
        update(config.copy(lastChannel = c.key))
    }

    /** Moves up or down the list currently on screen. */
    fun zap(step: Int) {
        val list = visibleChannels()
        if (list.isEmpty()) return
        val at = list.indexOfFirst { it.key == player.channel?.key }
        play(list[if (at < 0) 0 else (at + step).mod(list.size)])
    }

    fun toggleFavorite(c: Channel) =
        update(config.copy(favorites = if (c.key in config.favorites) config.favorites - c.key else config.favorites + c.key))

    fun setHidden(groups: Collection<String>, hide: Boolean) {
        update(config.copy(hiddenGroups = if (hide) config.hiddenGroups + groups else config.hiddenGroups - groups.toSet()))
        publishChannels()
    }

    fun ensureEpg(c: Channel) {
        val t = System.currentTimeMillis()
        if (t - (epgAt[c.key] ?: 0) < 45 * 60_000) return
        val s = sessions[c.sourceId] ?: return
        epgAt[c.key] = t
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { epgGate.withPermit { runCatching { s.programmes(c) }.getOrNull() } }
            if (list == null) epgAt.remove(c.key) else epg[c.key] = list
        }
    }

    // Servers

    fun source(id: String?) = config.sources.firstOrNull { it.id == id }

    fun saveSource(source: Source) {
        val exists = config.sources.any { it.id == source.id }
        update(config.copy(sources = if (exists) config.sources.map { if (it.id == source.id) source else it } else config.sources + source))
        reload(source)
    }

    fun moveUp(source: Source, e: Endpoint) {
        val list = source.endpoints.toMutableList()
        val i = list.indexOfFirst { it.id == e.id }
        if (i <= 0) return
        list.add(i - 1, list.removeAt(i))
        saveSource(source.copy(endpoints = list))
    }

    fun remove(source: Source, e: Endpoint) {
        if (e.url.startsWith("file:")) Uri.parse(e.url).path?.let { File(it).delete() }
        val left = source.endpoints.filter { it.id != e.id }
        if (left.isNotEmpty()) return saveSource(source.copy(endpoints = left))
        loads.remove(source.id)?.cancel()
        sessions.remove(source.id)
        bySource.remove(source.id)
        if (player.channel?.sourceId == source.id) player.clear()
        update(
            config.copy(
                sources = config.sources.filter { it.id != source.id },
                hiddenGroups = config.hiddenGroups.filterNot { it.startsWith(source.id + "|") }.toSet(),
            ),
        )
        publishChannels()
        refreshStatuses()
    }

    fun test(source: Source, e: Endpoint) {
        val s = sessions[source.id] ?: return
        viewModelScope.launch {
            withContext(Dispatchers.IO) { s.check(e) }
            refreshStatuses()
        }
    }

    /** Checks details from the form without saving them. */
    suspend fun tryOut(source: Source, e: Endpoint): EndpointStatus =
        withContext(Dispatchers.IO) { SourceSession(source, fetcher).check(e) }

    /** Copies a picked playlist into the app, so it keeps working if the original moves. */
    suspend fun importPlaylist(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(getApplication<Application>().filesDir, "playlists").apply { mkdirs() }
            val file = File(dir, UUID.randomUUID().toString() + ".m3u")
            getApplication<Application>().contentResolver.openInputStream(uri)!!.use { i -> file.outputStream().use { i.copyTo(it) } }
            Uri.fromFile(file).toString()
        }.getOrNull()
    }

    fun reload(source: Source) {
        loads.remove(source.id)?.cancel()
        val s = SourceSession(source, fetcher)
        sessions[source.id] = s
        loads[source.id] = viewModelScope.launch {
            loading++
            try {
                val list = withContext(Dispatchers.IO) { s.loadChannels() }
                problem = null
                bySource[source.id] = list
                epg.keys.filter { it.startsWith(source.id + "|") }.forEach { epg.remove(it); epgAt.remove(it) }
                publishChannels()
                refreshStatuses()
                val guide = withContext(Dispatchers.IO) { runCatching { s.loadGuide() }.getOrDefault(false) }
                if (guide) {
                    epgAt.keys.removeAll { it.startsWith(source.id + "|") && epg[it].isNullOrEmpty() }
                    guideVersion++
                }
            } catch (e: LoginRejectedException) {
                problem = "${source.name}: the server didn't accept that login."
            } catch (e: java.io.IOException) {
                problem = "${source.name}: none of its servers responded."
            } finally {
                loading--
                refreshStatuses()
            }
        }
    }

    /** Changes when guide data arrives, so rows on screen ask for it again. */
    var guideVersion by mutableIntStateOf(0); private set

    private fun publishChannels() {
        channels = config.sources.flatMap { bySource[it.id].orEmpty() }
        shown = Groups.visible(channels, config.hiddenGroups)
        if (category != null && shown.none { it.category == category }) category = null
    }

    private suspend fun recheckFailed() {
        val failed = sessions.values.flatMap { s ->
            s.source.endpoints.filter { s.pool.status(it.id).health == Health.DOWN }.map { s to it }
        }
        if (failed.isEmpty()) return
        withContext(Dispatchers.IO) { failed.forEach { (s, e) -> s.check(e) } }
        refreshStatuses()
        config.sources.filter { bySource[it.id] == null && loads[it.id]?.isActive != true }.forEach { reload(it) }
    }

    private fun refreshStatuses() {
        statuses = sessions.values.fold(emptyMap()) { m, s -> m + s.pool.snapshot() }
        activeIds = sessions.values.mapNotNull { it.pool.activeId() }.toSet()
    }

    private fun update(next: AppConfig) {
        config = next
        viewModelScope.launch {
            saveLock.withLock {
                val ok = withContext(Dispatchers.IO) { runCatching { store.save(config) }.isSuccess }
                if (!ok) problem = "Your changes couldn't be saved on this device."
            }
        }
    }
}
