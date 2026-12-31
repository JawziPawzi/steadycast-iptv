package com.iveyc905.understudy

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.iveyc905.understudy.core.Archive
import com.iveyc905.understudy.core.Backup
import com.iveyc905.understudy.core.Channel
import com.iveyc905.understudy.core.Endpoint
import com.iveyc905.understudy.core.EndpointStatus
import com.iveyc905.understudy.core.Fetcher
import com.iveyc905.understudy.core.Groups
import com.iveyc905.understudy.core.GuideLayout
import com.iveyc905.understudy.core.Health
import com.iveyc905.understudy.core.HttpFetcher
import com.iveyc905.understudy.core.Lineup
import com.iveyc905.understudy.core.LoginRejectedException
import com.iveyc905.understudy.core.Programme
import com.iveyc905.understudy.core.Reminder
import com.iveyc905.understudy.core.Settings
import com.iveyc905.understudy.core.Source
import com.iveyc905.understudy.core.SourceSession
import com.iveyc905.understudy.core.Span
import com.iveyc905.understudy.core.StartOn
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

enum class Screen { LIVE, SEARCH, GROUPS, SERVERS, EDIT, PLAYER, SETTINGS }

/** A panel on top of the current screen. */
sealed interface Popup {
    data class Option(val label: String, val detail: String = "", val selected: Boolean = false, val pick: () -> Unit)
    data class Choose(val title: String, val options: List<Option>, val note: String = "") : Popup
    /** [done] returns what's wrong with the text, or null to accept it. */
    data class Ask(
        val title: String, val label: String, val initial: String = "", val note: String = "",
        val pin: Boolean = false, val secret: Boolean = false, val done: (String) -> String?,
    ) : Popup
    data class Programs(val channel: Channel) : Popup
}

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
    var recentOnly by mutableStateOf(false)
    var query by mutableStateOf("")
    var groupsOpen by mutableStateOf(false)
    var popup by mutableStateOf<Popup?>(null)
    /** A short message that goes away by itself. */
    var flash by mutableStateOf<String?>(null); private set
    var inPip by mutableStateOf(false)
    var sleepAt by mutableStateOf<Long?>(null); private set
    var unlocked by mutableStateOf(false); private set
    val settings: Settings get() = config.settings
    private var flashJob: Job? = null
    private var sleepJob: Job? = null
    private var started = false
    private val loadedAt = HashMap<String, Long>()
    val epg = mutableStateMapOf<String, List<Programme>>()

    init {
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) { store.load() }
            if (loaded == null) problem = "Your saved servers couldn't be read. Please add them again."
            config = loaded ?: AppConfig()
            player.configure(settings)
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
                checkReminders()
                refreshStale()
                delay(20_000)
                if (++ticks % 3 == 0) recheckFailed()
            }
        }
        player.resume()
    }

    fun onBackground() {
        watcher?.cancel()
        player.stop()
        unlocked = false
    }

    fun showAll() {
        favoritesOnly = false
        recentOnly = false
        category = null
        query = ""
        groupsOpen = false
    }

    fun say(message: String) {
        flash = message
        flashJob?.cancel()
        flashJob = viewModelScope.launch { delay(3_500); flash = null }
    }

    fun change(next: Settings) {
        update(config.copy(settings = next))
        player.configure(next)
        publishChannels()
    }

    override fun onCleared() = player.release()

    // Channels

    private val visible by derivedStateOf {
        val q = query.trim()
        if (recentOnly) return@derivedStateOf channels.associateBy { it.key }.let { all -> config.history.mapNotNull { all[it] } }
        // A favorite was picked by hand, so it stays in Favorites even if its group is hidden.
        val from = if (favoritesOnly) channels.filter { it.key in config.favorites }.let { Lineup.build(it, emptySet(), emptySet(), settings.sort) } else shown
        from.filter { c ->
            (category == null || c.category == category) &&
                (q.isEmpty() || c.name.contains(q, true) ||
                    epg[c.key]?.let { GuideLayout.current(it, now) }?.title?.contains(q, true) == true)
        }
    }

    fun visibleChannels(): List<Channel> = visible

    fun channel(key: String?) = channels.firstOrNull { it.key == key }

    fun isLocked(c: Channel) = config.pin.isNotEmpty() && (c.key in config.lockedChannels || Groups.key(c) in config.lockedGroups)

    /** Runs [then] now, or after the right PIN if one is set and hasn't been entered yet. */
    fun withPin(then: () -> Unit) {
        if (config.pin.isEmpty() || unlocked) return then()
        popup = Popup.Ask("Enter your PIN", "PIN", pin = true, secret = true) {
            if (it != config.pin) "That's not the right PIN." else { unlocked = true; then(); null }
        }
    }

    fun play(c: Channel, span: Span? = null, title: String = "", then: () -> Unit = {}) {
        if (isLocked(c) && !unlocked) return withPin { play(c, span, title, then) }
        val s = sessions[c.sourceId] ?: return
        player.play(c, s, span, title)
        ensureEpg(c)
        update(config.copy(lastChannel = c.key, history = (listOf(c.key) + (config.history - c.key)).take(30)))
        then()
    }

    fun playProgramme(c: Channel, p: Programme) {
        val t = System.currentTimeMillis()
        when {
            p.start > t -> remind(c, p)
            Archive.available(c, p, t) -> play(c, Span(p.start, minOf(p.stop, t)), p.title) { screen = Screen.PLAYER }
            p.stop > t -> play(c) { screen = Screen.PLAYER }
            else -> say("Catch-up isn't available for this program.")
        }
    }

    fun playLast() {
        val c = config.history.firstNotNullOfOrNull { k -> if (k == player.channel?.key) null else channel(k) }
        if (c == null) say("No other channel watched yet.") else play(c)
    }

    fun playNumber(n: Int) {
        val c = visible.firstOrNull { it.number == n } ?: shown.firstOrNull { it.number == n }
        if (c == null) say("There's no channel $n.") else play(c)
    }

    /** Plays in another app. That app receives the stream address, which includes the login. */
    fun playOutside(c: Channel) = withPinIfLocked(c) {
        val s = sessions[c.sourceId] ?: return@withPinIfLocked
        viewModelScope.launch {
            val t = withContext(Dispatchers.IO) { s.nextTarget(c, mutableSetOf()) }
            if (t == null) return@launch say("None of your servers could play this channel.")
            player.stop()
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(t.url), "video/*").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                getApplication<Application>().startActivity(i)
            } catch (e: ActivityNotFoundException) {
                say("No other video player is installed.")
            }
        }
    }

    private fun withPinIfLocked(c: Channel, then: () -> Unit) = if (isLocked(c)) withPin(then) else then()

    /** What OK does on a channel in a list. */
    fun open(c: Channel) {
        when {
            settings.externalPlayer -> playOutside(c)
            player.channel?.key == c.key && player.archive == null -> screen = Screen.PLAYER
            settings.showPreview && screen == Screen.LIVE -> play(c)
            else -> play(c) { screen = Screen.PLAYER }
        }
    }

    /** Moves up or down the list currently on screen. */
    fun zap(step: Int) {
        // Skip locked channels rather than ask for the PIN on the way past.
        val list = visible.filter { unlocked || !isLocked(it) || it.key == player.channel?.key }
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

    fun hideChannel(c: Channel, hide: Boolean) {
        update(config.copy(hiddenChannels = if (hide) config.hiddenChannels + c.key else config.hiddenChannels - c.key))
        publishChannels()
    }

    fun showHiddenChannels() {
        update(config.copy(hiddenChannels = emptySet()))
        publishChannels()
    }

    /** Blank puts the provider's name back. */
    fun rename(c: Channel, name: String) {
        update(config.copy(names = if (name.isBlank()) config.names - c.key else config.names + (c.key to name.trim())))
        publishChannels()
    }

    fun shiftGuide(c: Channel, minutes: Int) {
        update(config.copy(guideShifts = if (minutes == 0) config.guideShifts - c.key else config.guideShifts + (c.key to minutes)))
        epgAt.remove(c.key)
        ensureEpg(c)
    }

    private fun shifted(c: Channel, list: List<Programme>): List<Programme> {
        val ms = ((config.guideShifts[c.key] ?: 0) + (source(c.sourceId)?.guideShiftMinutes ?: 0)) * 60_000L
        return if (ms == 0L) list else list.map { it.copy(start = it.start + ms, stop = it.stop + ms) }
    }

    suspend fun allProgrammes(c: Channel): List<Programme> {
        val s = sessions[c.sourceId] ?: return emptyList()
        return shifted(c, withContext(Dispatchers.IO) { runCatching { s.allProgrammes(c) }.getOrDefault(emptyList()) })
    }

    // Locks

    fun setPin(pin: String) = update(
        if (pin.isEmpty()) config.copy(pin = "", lockedGroups = emptySet(), lockedChannels = emptySet(), settings = settings.copy(lockSettings = false))
        else config.copy(pin = pin),
    )

    fun lockNow() { unlocked = false }

    fun lockChannel(c: Channel, lock: Boolean) = needsPin {
        update(config.copy(lockedChannels = if (lock) config.lockedChannels + c.key else config.lockedChannels - c.key))
    }

    fun lockGroup(key: String, lock: Boolean) = needsPin {
        update(config.copy(lockedGroups = if (lock) config.lockedGroups + key else config.lockedGroups - key))
    }

    private fun needsPin(then: () -> Unit) {
        if (config.pin.isNotEmpty()) return withPin(then)
        askNewPin { unlocked = true; then() }
    }

    fun askNewPin(then: () -> Unit = {}) {
        popup = Popup.Ask("Choose a PIN", "4 to 8 digits", note = "There's no way to recover a forgotten PIN. You'd have to clear the app's data and set it up again.", pin = true) {
            if (it.length !in 4..8) "Use 4 to 8 digits." else { setPin(it); then(); null }
        }
    }

    // Reminders and sleep

    fun remind(c: Channel, p: Programme) {
        val r = Reminder(c.key, c.name, p.title, p.start)
        val had = config.reminders.any { it.channelKey == r.channelKey && it.start == r.start }
        update(config.copy(reminders = if (had) config.reminders.filterNot { it.channelKey == r.channelKey && it.start == r.start } else (config.reminders + r).sortedBy { it.start }))
        say(if (had) "Reminder removed." else "Reminder set. It appears while the app is open.")
    }

    fun forget(r: Reminder) = update(config.copy(reminders = config.reminders - r))

    private fun checkReminders() {
        val due = config.reminders.firstOrNull { it.start - now < 45_000 } ?: return
        if (popup != null && now - due.start < 120_000) return
        update(config.copy(reminders = config.reminders.filter { it.start > due.start || (it.start == due.start && it != due) }))
        val c = channel(due.channelKey) ?: return
        if (now - due.start > 10 * 60_000) return
        if (settings.reminderSwitches && !isLocked(c)) return play(c) { screen = Screen.PLAYER }
        popup = Popup.Choose(
            "${due.title} is starting on ${due.channelName}",
            listOf(Popup.Option("Watch") { play(c) { screen = Screen.PLAYER } }, Popup.Option("Not now") {}),
        )
    }

    fun sleepIn(minutes: Int) {
        sleepJob?.cancel()
        sleepAt = null
        if (minutes == 0) return say("Sleep timer off.")
        sleepAt = System.currentTimeMillis() + minutes * 60_000L
        say("Playback will stop in $minutes minutes.")
        sleepJob = viewModelScope.launch {
            delay(minutes * 60_000L - 60_000)
            say("Playback stops in 1 minute.")
            delay(60_000)
            sleepAt = null
            player.clear()
            screen = Screen.LIVE
        }
    }

    // Backup

    suspend fun makeBackup(password: String): ByteArray = withContext(Dispatchers.Default) { Backup.seal(store.toJson(config), password) }

    /** Returns false for a wrong password or a file that isn't a backup. */
    suspend fun restoreBackup(file: ByteArray, password: String): Boolean {
        val next = withContext(Dispatchers.Default) { Backup.open(file, password)?.let { runCatching { store.fromJson(it) }.getOrNull() } } ?: return false
        player.clear()
        loads.values.forEach { it.cancel() }
        loads.clear(); sessions.clear(); bySource.clear(); epg.clear(); epgAt.clear()
        update(next)
        player.configure(settings)
        publishChannels()
        config.sources.forEach { reload(it) }
        return true
    }

    fun ensureEpg(c: Channel) {
        val t = System.currentTimeMillis()
        if (t - (epgAt[c.key] ?: 0) < 45 * 60_000) return
        val s = sessions[c.sourceId] ?: return
        epgAt[c.key] = t
        viewModelScope.launch {
            val list = withContext(Dispatchers.IO) { epgGate.withPermit { runCatching { s.programmes(c) }.getOrNull() } }
            if (list == null) epgAt.remove(c.key) else epg[c.key] = shifted(c, list)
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
                loadedAt[source.id] = System.currentTimeMillis()
                noteGroups(source.id, list)
                epg.keys.filter { it.startsWith(source.id + "|") }.forEach { epg.remove(it); epgAt.remove(it) }
                publishChannels()
                refreshStatuses()
                openLastChannel()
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
        channels = Lineup.rename(config.sources.flatMap { bySource[it.id].orEmpty() }, config.names)
        shown = Lineup.build(channels, config.hiddenGroups, config.hiddenChannels, settings.sort)
        if (category != null && shown.none { it.category == category }) category = null
    }

    private fun noteGroups(sourceId: String, list: List<Channel>) {
        val current = list.mapTo(HashSet()) { Groups.key(it) }
        val added = Lineup.newGroups(current, config.knownGroups, sourceId)
        if (added.isEmpty() && config.knownGroups.containsAll(current)) return
        update(
            config.copy(
                knownGroups = config.knownGroups + current,
                hiddenGroups = if (settings.hideNewGroups) config.hiddenGroups + added else config.hiddenGroups,
            ),
        )
    }

    private fun openLastChannel() {
        if (started) return
        if (settings.startOn != StartOn.LAST_CHANNEL || player.channel != null || screen != Screen.LIVE) { started = true; return }
        val c = channel(config.lastChannel) ?: return
        started = true
        if (!isLocked(c)) play(c) { screen = Screen.PLAYER }
    }

    private fun refreshStale() {
        if (settings.refreshHours == 0) return
        val limit = settings.refreshHours * 3_600_000L
        config.sources.filter { s -> loadedAt[s.id]?.let { now - it > limit } == true && loads[s.id]?.isActive != true }.forEach { reload(it) }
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
