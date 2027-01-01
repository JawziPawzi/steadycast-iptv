package app.steadycast.player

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
import app.steadycast.player.core.AppFetcher
import app.steadycast.player.core.Archive
import app.steadycast.player.core.Backup
import app.steadycast.player.core.BackupPlan
import app.steadycast.player.core.Channel
import app.steadycast.player.core.CustomGroup
import app.steadycast.player.core.Endpoint
import app.steadycast.player.core.EndpointStatus
import app.steadycast.player.core.Expiry
import app.steadycast.player.core.Film
import app.steadycast.player.core.FilmItem
import app.steadycast.player.core.Films
import app.steadycast.player.core.ChannelNames
import app.steadycast.player.core.FirstGroup
import app.steadycast.player.core.FilmKind
import app.steadycast.player.core.Group
import app.steadycast.player.core.Groups
import app.steadycast.player.core.GuideLayout
import app.steadycast.player.core.Health
import app.steadycast.player.core.Lineup
import app.steadycast.player.core.LoginRejectedException
import app.steadycast.player.core.Programme
import app.steadycast.player.core.Progress
import app.steadycast.player.core.LocalChannels
import app.steadycast.player.core.LocalTv
import app.steadycast.player.core.Recording
import app.steadycast.player.core.RecordingState
import app.steadycast.player.core.TvArea
import app.steadycast.player.core.Reminder
import app.steadycast.player.core.SavedLists
import app.steadycast.player.core.Schedule
import app.steadycast.player.core.Settings
import app.steadycast.player.core.SortBy
import app.steadycast.player.core.Source
import app.steadycast.player.core.SourceKind
import app.steadycast.player.core.SourceSession
import app.steadycast.player.core.Span
import app.steadycast.player.core.StartOn
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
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

enum class Screen { LIVE, SEARCH, GROUPS, SERVERS, EDIT, PLAYER, SETTINGS, MOVIES, SERIES, DETAILS, RECORDINGS, MULTIVIEW }

/** A panel on top of the current screen. */
sealed interface Popup {
    data class Option(val label: String, val detail: String = "", val selected: Boolean = false, val pick: () -> Unit)
    /** [at] is the row to start on. Without it, that's the selected one. */
    data class Choose(val title: String, val options: List<Option>, val note: String = "", val at: Int? = null) : Popup
    /** [done] returns what's wrong with the text, or null to accept it. */
    data class Ask(
        val title: String, val label: String, val initial: String = "", val note: String = "",
        val pin: Boolean = false, val secret: Boolean = false, val done: (String) -> String?,
    ) : Popup
    data class Programs(val channel: Channel) : Popup
    data class About(val channel: Channel, val programme: Programme?) : Popup
    /** Waits for a button on the remote and passes on its key code. */
    data class Press(val title: String, val done: (Int) -> Unit) : Popup
    /** Moves a channel within the list it was picked from. */
    data class Move(val channel: Channel) : Popup
    /** Moves a group. [list] is one of the names in [AppModel.groupsIn], and [id] is the group's name, or its id if someone made it. */
    data class MoveGroup(val list: String, val id: String, val title: String) : Popup
}

/** What the add/edit form is working on. Both null means a new source. */
data class EditTarget(val sourceId: String? = null, val endpointId: String? = null)

class AppModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val fetcher = AppFetcher()
    private val sessions = HashMap<String, SourceSession>()
    private val bySource = HashMap<String, List<Channel>>()
    private val loads = HashMap<String, Job>()
    private val epgAt = HashMap<String, Long>()
    /** Channels whose whole guide someone has looked at, past days included. */
    private val epgFull = HashSet<String>()
    private val epgGate = Semaphore(3)
    /** Null if the settings couldn't be read, as the key is in them. */
    private var lists: SavedLists? = null
    /** Sources whose channels came from a server since the last try, and not from an earlier time. */
    private val fresh = HashSet<String>()
    private val triedAt = HashMap<String, Long>()
    private val saveLock = Mutex()
    private var watcher: Job? = null

    val player = PlayerController(app, viewModelScope, fetcher, onFilmEnd = ::filmEnded) { refreshStatuses() }
    val multi = Multiview(app, viewModelScope, fetcher) { refreshStatuses() }
    val library = Library(viewModelScope) { config.sources.mapNotNull { sessions[it.id] } }

    val backups = AutoBackup(app, viewModelScope, { config }, ::update, ::makeBackup, ::say)

    var config by mutableStateOf(AppConfig()); private set
    var ready by mutableStateOf(false); private set
    var screen by mutableStateOf(Screen.LIVE)
    var editTarget by mutableStateOf(EditTarget())
    var channels by mutableStateOf<List<Channel>>(emptyList()); private set
    /** [channels] without the hidden groups. */
    var shown by mutableStateOf<List<Channel>>(emptyList()); private set
    var loading by mutableIntStateOf(0); private set
    var problem by mutableStateOf<String?>(null)
    /** What's wrong with each source's guide, by source id. */
    val guideProblems = mutableStateMapOf<String, String>()
    var statuses by mutableStateOf<Map<String, EndpointStatus>>(emptyMap()); private set
    var activeIds by mutableStateOf<Set<String>>(emptySet()); private set
    var now by mutableLongStateOf(System.currentTimeMillis()); private set
    var category by mutableStateOf<String?>(null)
    var favoritesOnly by mutableStateOf(false)
    var recentOnly by mutableStateOf(false)
    /** Id of the group someone made that's on screen, or null. */
    var customGroup by mutableStateOf<String?>(null)
    /** The movie or series on the details screen. */
    var detail by mutableStateOf<FilmItem?>(null); private set
    var detailProblem by mutableStateOf(false); private set
    private var detailFrom = Screen.MOVIES
    private var filmFrom = Screen.DETAILS
    /** Set when it's time to ask to show notifications, which recording uses. */
    var askNotifications by mutableStateOf(false)
    var query by mutableStateOf("")
    var groupsOpen by mutableStateOf(false)
    var popup by mutableStateOf<Popup?>(null)
    /** A short message that goes away by itself. */
    var flash by mutableStateOf<String?>(null); private set
    var inPip by mutableStateOf(false)
    /** Whether the remote is on the menu down the left side. */
    var inMenu by mutableStateOf(false)
    /** What holding Back does on the current screen, or null for nothing. */
    var holdBack: (() -> Unit)? = null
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
            val loaded = withContext(Dispatchers.IO) {
                Timeshift.clean(app)
                Recordings.load(app)
                Recordings.arm(app)
                store.load()
            }
            if (loaded == null) problem = "Your saved servers couldn't be read. Close the app and open it again. If that doesn't help, add them again."
            config = loaded ?: AppConfig()
            player.configure(settings)
            if (loaded != null) BootReceiver.set(app, settings.startOnBoot)
            if (store.fromCopy) {
                update(config)
                popup = Popup.Choose(
                    "Your settings were recovered", listOf(Popup.Option("OK") {}),
                    "The latest ones couldn't be read, so these are from an earlier time you opened the app. Recent changes may be missing.",
                )
            }
            if (loaded != null) {
                if (config.listKey.isEmpty()) update(config.copy(listKey = SavedLists.newKey()))
                lists = SavedLists(File(app.noBackupFilesDir, "lists"), config.listKey)
                forgetLists()
            }
            ready = true
            showFirstGroup()
            config.sources.forEach { reload(it) }
        }
    }

    fun onForeground() {
        watcher?.cancel()
        watcher = viewModelScope.launch {
            var ticks = 0
            while (isActive) {
                now = System.currentTimeMillis()
                Recordings.expire(getApplication())
                checkReminders()
                refreshStale()
                if (player.playing) saveProgress()
                backups.runIfDue()
                delay(20_000)
                if (++ticks % 3 == 0) recheckFailed()
                if (ticks % 30 == 0) saveGuides()
            }
        }
        player.resume()
        multi.resume()
    }

    fun onBackground() {
        watcher?.cancel()
        saveProgress()
        player.stop()
        multi.stop()
        saveGuides()
        unlocked = false
    }

    private var onTv: Boolean? = null
    /** True while Favorites is showing only because it's the first group. */
    private var firstGroup = false

    fun openOnGroup(tv: Boolean) {
        if (onTv != null) return // The screen was only rebuilt.
        onTv = tv
        showFirstGroup()
    }

    /** Needs both the saved settings and the kind of device, which can arrive in either order. */
    private fun showFirstGroup() {
        if (!ready || onTv != true || settings.firstGroup != FirstGroup.FAVORITES || config.favorites.isEmpty()) return
        firstGroup = true
        favoritesOnly = true
    }

    fun showAll() {
        favoritesOnly = false
        recentOnly = false
        customGroup = null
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
        BootReceiver.set(getApplication(), next.startOnBoot)
        publishChannels()
    }

    override fun onCleared() {
        multi.close()
        player.release()
    }

    // Channels

    private val visible by derivedStateOf {
        val q = query.trim()
        val custom = config.customGroups.firstOrNull { it.id == customGroup }
        // Anything picked by hand stays even if its group is hidden.
        val from = when {
            recentOnly -> pick(config.history)
            custom != null -> pick(custom.channels)
            favoritesOnly -> favorites()
            else -> shown
        }
        from.filter { c ->
            (category == null || c.category == category) &&
                (q.isEmpty() || c.name.contains(q, true) ||
                    epg[c.key]?.let { GuideLayout.current(it, now) }?.title?.contains(q, true) == true)
        }
    }

    private fun pick(keys: List<String>) = channels.associateBy { it.key }.let { all -> keys.mapNotNull { all[it] } }

    private fun favorites(): List<Channel> {
        val list = Lineup.build(channels.filter { it.key in config.favorites }, emptySet(), emptySet(), settings.sort)
        return if (settings.sort == SortBy.PLAYLIST) Lineup.ordered(list, config.orders[AppConfig.FAVORITES].orEmpty()) else list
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
        saveProgress()
        multi.close()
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
        beside(player.channel?.key, step)?.let { play(it) }
    }

    /** The channel [step] places from [key] in the list on screen. */
    fun beside(key: String?, step: Int): Channel? {
        // Skip locked channels rather than ask for the PIN on the way past.
        val list = visible.filter { unlocked || !isLocked(it) || it.key == key }
        if (list.isEmpty()) return null
        val at = list.indexOfFirst { it.key == key }
        return list[if (at < 0) 0 else (at + step).mod(list.size)]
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

    // Groups people make, and channel order

    fun addToGroup(c: Channel, id: String) = update(config.copy(customGroups = config.customGroups.map { if (it.id == id && c.key !in it.channels) it.copy(channels = it.channels + c.key) else it }))

    fun takeFromGroup(c: Channel, id: String) = update(config.copy(customGroups = config.customGroups.map { if (it.id == id) it.copy(channels = it.channels - c.key) else it }))

    fun addGroup(name: String, first: Channel? = null) =
        update(config.copy(customGroups = config.customGroups + CustomGroup(UUID.randomUUID().toString(), name.trim(), listOfNotNull(first?.key))))

    /** Keeps the channels near a ZIP code as a group, replacing the one saved before under that name. */
    fun saveGroup(name: String, channels: List<Channel>) {
        val old = config.customGroups.firstOrNull { it.name == name }
        val g = CustomGroup(old?.id ?: UUID.randomUUID().toString(), name, channels.map { it.key })
        update(config.copy(customGroups = if (old == null) config.customGroups + g else config.customGroups.map { if (it.id == g.id) g else it }))
        say("Saved as the group $name.")
    }

    fun renameGroup(id: String, name: String) = update(config.copy(customGroups = config.customGroups.map { if (it.id == id) it.copy(name = name.trim()) else it }))

    fun removeGroup(id: String) {
        if (customGroup == id) customGroup = null
        update(config.copy(customGroups = config.customGroups.filter { it.id != id }))
    }

    /** Recent channels are in the order they were watched, and other sort orders leave nothing to move. */
    fun canMove() = !recentOnly && (customGroup != null || settings.sort == SortBy.PLAYLIST)

    /** The channels [c] can move among: the list on screen, or its own group when that shows everything. */
    fun neighbors(c: Channel): List<Channel> = when {
        customGroup != null -> pick(config.customGroups.firstOrNull { it.id == customGroup }?.channels.orEmpty())
        favoritesOnly -> favorites()
        else -> shown.filter { Groups.key(it) == Groups.key(c) }
    }

    fun move(c: Channel, to: Int) {
        val id = customGroup
        val keys = Lineup.move(neighbors(c).map { it.key }, c.key, to)
        update(
            if (id != null) config.copy(customGroups = config.customGroups.map { g -> if (g.id == id) g.copy(channels = keys + (g.channels - keys.toSet())) else g })
            else config.copy(orders = config.orders + ((if (favoritesOnly) AppConfig.FAVORITES else Groups.key(c)) to keys)),
        )
        if (id == null && !favoritesOnly) publishChannels()
    }

    fun resetOrder() {
        update(config.copy(orders = emptyMap()))
        publishChannels()
    }

    /** A provider's groups in the order someone chose. */
    fun <T> inGroupOrder(list: String, all: List<T>, name: (T) -> String): List<T> = Lineup.ordered(all, config.groupOrders[list].orEmpty(), name)

    /** The provider's groups that are in the guide. Those with the same name on two sources count as one. */
    fun liveGroups(): List<Group> = inGroupOrder(AppConfig.GROUPS, Groups.of(shown).filter { it.name.isNotBlank() }.distinctBy { it.name }) { it.name }

    private fun filmKind(list: String) = FilmKind.entries.firstOrNull { it.name == list }

    /** The groups that can trade places, as ids and names. [list] is [OWN], [AppConfig.GROUPS] or a [FilmKind]'s name. */
    fun groupsIn(list: String): List<Pair<String, String>> = when (val kind = filmKind(list)) {
        null -> if (list == OWN) config.customGroups.map { it.id to it.name } else liveGroups().map { it.name to groupName(it.name) }
        else -> inGroupOrder(list, library.items(kind).filter { it.groupKey !in config.hiddenGroups && it.category.isNotBlank() }.map { it.category }.distinct()) { it }.map { it to groupName(it) }
    }

    fun moveGroup(list: String, id: String, to: Int) {
        val among = groupsIn(list).map { it.first }
        if (list == OWN) return update(config.copy(customGroups = Lineup.ordered(config.customGroups, Lineup.move(among, id, to)) { it.id }))
        val kind = filmKind(list)
        // Hidden groups keep their places, for when they're shown again.
        val all = inGroupOrder(list, (if (kind == null) channels.map { it.category } else library.items(kind).map { it.category }).distinct()) { it }
        update(config.copy(groupOrders = config.groupOrders + (list to Lineup.moveAmong(all, among, id, to))))
        if (kind == null) publishChannels()
    }

    fun resetGroupOrder() {
        update(config.copy(groupOrders = emptyMap()))
        publishChannels()
    }

    fun checkForUpdate() {
        if (Updater.busy) return
        viewModelScope.launch {
            val r = Updater.check() ?: return@launch
            popup = Popup.Choose(
                "Steadycast ${r.version} is available", listOf(
                    Popup.Option("Download and install") {
                        // Installing closes the app, and would cut a recording short.
                        if (Recordings.list.any { it.state == RecordingState.RECORDING }) say("Wait until the recording finishes, then update.")
                        else viewModelScope.launch { Updater.install(getApplication(), r) }
                    },
                    Popup.Option("Not now") {},
                ), "You have ${BuildConfig.VERSION_NAME}." + if (r.size > 0) " The download is ${(r.size + 999_999) / 1_000_000} MB." else "",
            )
        }
    }

    // Channels near a ZIP code

    /** Loaded the first time someone searches for a ZIP code. */
    private val localTv by lazy {
        fun open(name: String) = getApplication<Application>().assets.open("local/$name")
        LocalTv(open("zips.bin").use { it.readBytes() }, open("stations.tsv").use { it.readBytes().decodeToString() })
    }

    /** Null if there's no such ZIP code. */
    suspend fun nearZip(zip: String): Pair<TvArea, LocalChannels>? {
        val channels = shown
        // Match on the provider's names: a prefix like "UK:" is what rules a channel out.
        val full = if (settings.cleanNames) originalChannels().associate { it.key to it.name } + config.names else emptyMap()
        return withContext(Dispatchers.Default) {
            val area = localTv.area(zip) ?: return@withContext null
            val found = localTv.match(area, if (full.isEmpty()) channels else channels.map { c -> c.copy(name = full[c.key] ?: c.name) })
            val shownAs = channels.associateBy { it.key }
            area to LocalChannels(found.local.mapNotNull { shownAs[it.key] }, found.cable.mapNotNull { shownAs[it.key] })
        }
    }

    // Movies, series and recordings

    fun isLocked(f: FilmItem) = config.pin.isNotEmpty() && f.groupKey in config.lockedGroups

    fun showDetails(f: FilmItem) {
        if (isLocked(f) && !unlocked) return withPin { showDetails(f) }
        if (screen != Screen.DETAILS) detailFrom = screen
        detail = f
        screen = Screen.DETAILS
        loadDetail()
    }

    fun loadDetail() {
        val f = detail ?: return
        detailProblem = false
        viewModelScope.launch { if (!library.loadDetails(f) && detail == f) detailProblem = true }
    }

    /** Picks up where it was left unless [from] says otherwise. */
    fun play(f: Film, from: Long? = null) {
        val item = f.item
        if (item != null && isLocked(item) && !unlocked) return withPin { play(f, from) }
        val s = if (item == null) null else sessions[item.sourceId] ?: return
        saveProgress()
        multi.close()
        if (screen != Screen.PLAYER) filmFrom = screen
        player.play(f, s, from ?: config.progress[f.key]?.takeIf { it.started }?.position ?: 0)
        screen = Screen.PLAYER
    }

    fun play(r: Recording) {
        if (config.pin.isNotEmpty() && !unlocked && (r.channelKey in config.lockedChannels || channel(r.channelKey)?.let { isLocked(it) } == true)) return withPin { play(r) }
        val files = r.files.filter { File(it).length() > 0 }
        if (files.isEmpty()) return say("This recording's file is missing. Its storage may be unplugged.")
        play(Film("recording|" + r.id, r.title.ifBlank { r.channelName }, r.channelName, files = files))
    }

    fun nextEpisode(): Film? {
        val f = player.film ?: return null
        val show = f.item ?: return null
        val e = f.episode ?: return null
        return Films.after(library.details[show.key]?.episodes.orEmpty(), e)?.let { Film.episode(show, it) }
    }

    fun saveProgress() {
        val f = player.film ?: return
        val (at, length) = player.filmProgress()
        if (length <= 0 || at < 5_000) return
        val all = config.progress + (f.key to Progress(at, length, System.currentTimeMillis()))
        // Enough to remember a few long series without the file growing for ever.
        update(config.copy(progress = if (all.size <= 1_000) all else all.entries.sortedByDescending { it.value.at }.take(900).associate { it.key to it.value }))
    }

    private fun filmEnded() {
        saveProgress()
        val next = if (settings.nextEpisode) nextEpisode() else null
        if (next != null) play(next, 0) else leavePlayer()
    }

    /** Closes full screen. Channels keep playing in the guide's preview, films stop. */
    fun leavePlayer() {
        if (player.film == null) { screen = Screen.LIVE; return }
        saveProgress()
        player.clear()
        screen = filmFrom
    }

    /** Stops for good, rather than carrying on in the guide's preview. */
    fun stopWatching() {
        if (player.film != null) return leavePlayer()
        player.clear()
        screen = Screen.LIVE
    }

    /** What Back does outside the guide. */
    fun back() {
        when (screen) {
            Screen.EDIT -> screen = if (config.sources.isNotEmpty()) Screen.SERVERS else Screen.LIVE
            Screen.PLAYER -> leavePlayer()
            Screen.DETAILS -> screen = detailFrom
            Screen.MULTIVIEW -> closeMultiview()
            else -> screen = Screen.LIVE
        }
    }

    fun toggleFavorite(f: FilmItem) =
        update(config.copy(favoriteFilms = if (f.key in config.favoriteFilms) config.favoriteFilms - f.key else config.favoriteFilms + f.key))

    /** Records from [start] to [stop]. With [padded], adds the extra minutes chosen in Settings. */
    fun record(c: Channel, title: String, start: Long, stop: Long, padded: Boolean) = withPinIfLocked(c) {
        val t = System.currentTimeMillis()
        val app = getApplication<Application>()
        val r = Recording(
            UUID.randomUUID().toString(), c.sourceId, c.key, c.name, title,
            if (padded) maxOf(start - settings.recordEarly * 60_000L, minOf(t, start)) else start, if (padded) stop + settings.recordLate * 60_000L else stop,
        )
        if (Recordings.list.any { it.channelKey == c.key && it.start == r.start && it.stop == r.stop && it.waiting(t) }) return@withPinIfLocked say("That's already set to record.")
        Recordings.add(app, r)
        Recordings.startDue(app)
        askNotifications = true
        val others = Schedule.overlapping(Recordings.list, r).size
        val watching = if (r.start <= t && player.channel?.sourceId == c.sourceId) 1 else 0
        val most = source(c.sourceId)?.endpoints?.mapNotNull { statuses[it.id]?.maxConnections }?.filter { it > 0 }?.maxOrNull()
        say(
            when {
                most != null && others + watching + 1 > most -> "Set to record, but your account allows only $most ${if (most == 1) "stream" else "streams"} at once, so something may stop."
                r.start <= t -> "Recording ${c.name}."
                else -> "Set to record."
            },
        )
    }

    fun recordingOn(c: Channel) = Recordings.list.firstOrNull { it.channelKey == c.key && (it.state == RecordingState.RECORDING || (it.waiting(now) && it.start <= now)) }

    fun stopRecording(r: Recording) {
        RecordingService.stop(getApplication(), r.id)
        say("Recording stopped.")
    }

    fun removeRecording(r: Recording) {
        if (r.state == RecordingState.RECORDING) RecordingService.stop(getApplication(), r.id)
        Recordings.remove(getApplication(), r.id)
        update(config.copy(progress = config.progress - ("recording|" + r.id)))
    }

    // Multiview

    /** Opens multiview with what's playing now, plus [c]. */
    fun openMultiview(c: Channel? = null) {
        val was = player.channel
        saveProgress()
        player.clear()
        screen = Screen.MULTIVIEW
        if (was != null) addTile(was)
        if (c != null && c.key != was?.key) addTile(c)
    }

    fun addTile(c: Channel, instead: Int? = null) = withPinIfLocked(c) {
        val s = sessions[c.sourceId] ?: return@withPinIfLocked
        if (instead != null) multi.change(instead, c, s) else multi.add(c, s, settings)
    }

    fun closeMultiview(watch: Channel? = null) {
        multi.close()
        if (watch != null) play(watch) { screen = Screen.PLAYER } else screen = Screen.LIVE
    }

    private fun shifted(c: Channel, list: List<Programme>): List<Programme> {
        val ms = ((config.guideShifts[c.key] ?: 0) + (source(c.sourceId)?.guideShiftMinutes ?: 0)) * 60_000L
        return if (ms == 0L) list else list.map { it.copy(start = it.start + ms, stop = it.stop + ms) }
    }

    suspend fun allProgrammes(c: Channel): List<Programme> {
        val s = sessions[c.sourceId] ?: return emptyList()
        return shifted(c, withContext(Dispatchers.IO) { runCatching { s.allProgrammes(c) }.getOrElse { s.known(c) } })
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
            saveProgress()
            player.clear()
            multi.close()
            screen = Screen.LIVE
        }
    }

    // Backup

    suspend fun makeBackup(password: String): ByteArray = withContext(Dispatchers.Default) { Backup.seal(store.toJson(config.copy(backup = BackupPlan(), listKey = "")), password) }

    /** Returns false for a wrong password or a file that isn't a backup. */
    suspend fun restoreBackup(file: ByteArray, password: String): Boolean {
        val next = withContext(Dispatchers.Default) { Backup.open(file, password)?.let { runCatching { store.fromJson(it) }.getOrNull() } } ?: return false
        player.clear()
        loads.values.forEach { it.cancel() }
        loads.clear(); sessions.clear(); bySource.clear(); guideProblems.clear(); epg.clear(); epgAt.clear(); fresh.clear()
        library.reset()
        customGroup = null
        update(next.copy(backup = config.backup, listKey = config.listKey))
        forgetLists()
        BootReceiver.set(getApplication(), next.settings.startOnBoot)
        player.configure(settings)
        publishChannels()
        config.sources.forEach { reload(it) }
        return true
    }

    /** With [full], gets past days and everything ahead too, which is a bigger download. */
    fun ensureEpg(c: Channel, full: Boolean = false) {
        val t = System.currentTimeMillis()
        val had = c.key in epgFull
        if ((had || !full) && t - (epgAt[c.key] ?: 0) < 45 * 60_000) return
        val s = sessions[c.sourceId] ?: return
        // While no server has answered, every row asking would only wait its turn to fail.
        if (s.guidePerChannel && c.sourceId !in fresh) return
        epgAt[c.key] = t
        if (full) epgFull += c.key
        viewModelScope.launch {
            val all = full || had
            val list = withContext(Dispatchers.IO) { epgGate.withPermit { runCatching { if (all) s.allProgrammes(c) else s.programmes(c) }.getOrNull() } }
            when {
                list == null -> epgAt.remove(c.key)
                // The full guide was asked for while this was on its way.
                !all && c.key in epgFull -> Unit
                else -> epg[c.key] = shifted(c, list)
            }
        }
    }

    /** How far the guide goes each way, in half hours. */
    fun guideReach(): IntRange {
        val back = (channels.maxOfOrNull { it.catchupDays } ?: 0).coerceIn(1, 7)
        // An XMLTV guide is only read a day and a half ahead.
        val ahead = if (config.sources.any { it.kind == SourceKind.XTREAM && it.epgUrl.isBlank() }) 7 * 48 else 72
        return -back * 48..ahead
    }

    // Servers

    fun source(id: String?) = config.sources.firstOrNull { it.id == id }

    fun saveSource(source: Source) {
        val exists = config.sources.any { it.id == source.id }
        update(config.copy(sources = if (exists) config.sources.map { if (it.id == source.id) source else it } else config.sources + source))
        library.reset()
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
        fresh.remove(source.id)
        guideProblems.remove(source.id)
        library.reset()
        if (player.channel?.sourceId == source.id) player.clear()
        update(
            config.copy(
                sources = config.sources.filter { it.id != source.id },
                hiddenGroups = config.hiddenGroups.filterNot { it.startsWith(source.id + "|") }.toSet(),
            ),
        )
        forgetLists()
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
        val before = sessions.put(source.id, s)
        fresh.remove(source.id)
        triedAt[source.id] = System.currentTimeMillis()
        loads[source.id] = viewModelScope.launch {
            loading++
            try {
                if (bySource[source.id] == null) showSaved(source, s)
                else if (before?.savedChannels()?.let { s.restore(it) } == true) before.savedGuide()?.let { s.restoreGuide(it) }
                val list = withContext(Dispatchers.IO) { s.loadChannels() }
                problem = null
                bySource[source.id] = list
                loadedAt[source.id] = System.currentTimeMillis()
                fresh += source.id
                noteGroups(source.id, list)
                refill(source, s)
                publishChannels()
                refreshStatuses()
                openLastChannel()
                lists?.let { l -> withContext(Dispatchers.IO) { s.savedChannels()?.let { l.keep(source.id, it) } } }
                val result = withContext(Dispatchers.IO) { runCatching { s.loadGuide() } }
                val guide = result.getOrDefault(false)
                val wrong = when {
                    result.isFailure -> "${source.name}: its TV guide couldn't be ${if (s.savedGuide() == null) "loaded" else "updated"}."
                    s.guideCut -> "${source.name}: part of its TV guide couldn't be read, so some programs are missing."
                    else -> null
                }
                if (wrong == null) guideProblems.remove(source.id) else if (guideProblems.put(source.id, wrong) != wrong) say(wrong)
                if (guide) {
                    if (s.guidePerChannel) epgAt.keys.removeAll { it.startsWith(source.id + "|") && epg[it].isNullOrEmpty() } else refill(source, s)
                    guideVersion++
                    if (!s.guidePerChannel) lists?.let { l -> withContext(Dispatchers.IO) { s.savedGuide()?.let { l.keep(source.id, it) } } }
                }
                withContext(Dispatchers.IO) { s.checkExpiry() }
                warnOfExpiry(source)
            } catch (e: LoginRejectedException) {
                problem = if (source.endpoints.any { s.pool.status(it.id).expired }) "${source.name}: your subscription has expired.${fromBefore(source, s)}" else "${source.name}: the server didn't accept that login.${fromBefore(source, s)}"
            } catch (e: java.io.IOException) {
                problem = "${source.name}: none of its servers responded.${fromBefore(source, s)}"
            } finally {
                loading--
                // Favorites can all be from a server that's gone. Don't open on an empty guide.
                if (loading == 0 && firstGroup && channels.isNotEmpty()) {
                    firstGroup = false
                    if (favoritesOnly && channels.none { it.key in config.favorites }) showAll()
                }
                refreshStatuses()
            }
        }
    }

    /** Puts the last run's channels and guide on screen, so there's no waiting for a server, or for one that's down. */
    private suspend fun showSaved(source: Source, s: SourceSession) {
        val l = lists ?: return
        val saved = withContext(Dispatchers.IO) { l.channels(source.id) } ?: return
        if (!s.restore(saved)) return
        bySource[source.id] = saved.channels
        publishChannels()
        openLastChannel()
        // Guides can be big, and the server needn't wait for this.
        viewModelScope.launch {
            val guide = withContext(Dispatchers.IO) { l.guide(source.id, System.currentTimeMillis() - 3 * 86_400_000L) } ?: return@launch
            if (sessions[source.id] !== s || !s.restoreGuide(guide)) return@launch
            refill(source, s)
            guideVersion++
        }
    }

    private fun fromBefore(source: Source, s: SourceSession) = s.savedChannels()?.takeIf { bySource[source.id] != null }
        ?.let { " Showing its channels from ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it.at))}." }.orEmpty()

    /** Goes back to what [s] knows, and lets every channel ask for more. Rows keep their programs meanwhile. */
    private fun refill(source: Source, s: SourceSession) {
        val mine = source.id + "|"
        epgAt.keys.removeAll { it.startsWith(mine) }
        val wanted = epg.keys.filter { it.startsWith(mine) } + s.lookedUp()
        if (wanted.isEmpty()) return
        val all = bySource[source.id].orEmpty().associateBy { it.key }
        for (k in wanted.toSet()) {
            val c = all[k]
            val list = c?.let { s.known(it) }.orEmpty()
            if (c == null || list.isEmpty()) epg.remove(k) else epg[k] = shifted(c, list)
        }
    }

    /** Not tied to the screen, which may be closing. */
    private fun saveGuides() {
        val l = lists ?: return
        val changed = sessions.values.filter { it.unsaved }.ifEmpty { return }
        CoroutineScope(Dispatchers.IO).launch {
            changed.forEach { s -> s.unsaved = false; s.savedGuide()?.let { l.keep(s.source.id, it) } }
        }
    }

    private fun forgetLists() {
        val l = lists ?: return
        val ids = config.sources.map { it.id }
        viewModelScope.launch(Dispatchers.IO) { l.only(ids) }
    }

    /** When the login a server uses ends, or null if the server doesn't say. Reads [statuses], so the screen keeps up. */
    fun expires(source: Source, e: Endpoint): Long? = statuses[e.id].let { sessions[source.id]?.expires(e) }

    fun expiryWarning(source: Source): String? {
        for (e in source.endpoints) {
            val text = Expiry.warning(expires(source, e) ?: continue, System.currentTimeMillis()) ?: continue
            return (if (e.hasOwnLogin) "${source.name}, ${e.name}" else source.name) + ": your subscription $text."
        }
        return null
    }

    private val warned = HashSet<String>()

    /** Once each time the app starts. The Servers screen always shows it. */
    private fun warnOfExpiry(source: Source) { expiryWarning(source)?.let { if (warned.add(source.id)) say(it) } }

    /** Changes when guide data arrives, so rows on screen ask for it again. */
    var guideVersion by mutableIntStateOf(0); private set

    private val groupCleaner by derivedStateOf {
        settings.run { if (cleanNames && (groupPrefixes.isNotEmpty() || groupSuffixes.isNotEmpty())) ChannelNames.Cleaner(groupPrefixes, groupSuffixes) else null }
    }

    /** A provider's group as it's shown. Everything that's saved or compared uses the provider's own name. */
    fun groupName(name: String) = groupCleaner?.clean(name) ?: name

    /** The channels with the names the provider gave them. */
    fun originalChannels(): List<Channel> = config.sources.flatMap { bySource[it.id].orEmpty() }

    private fun publishChannels() {
        val clean = originalChannels().let { if (settings.cleanNames) ChannelNames.clean(it, settings.prefixes, settings.suffixes) else it }
        channels = Lineup.rename(clean, config.names)
        player.channel?.let { c -> channel(c.key)?.takeIf { it.name != c.name }?.let { player.renamed(it.name) } }
        val ordered = if (settings.sort == SortBy.PLAYLIST) inGroupOrder(AppConfig.GROUPS, Lineup.arrange(channels, config.orders)) { it.category } else channels
        shown = Lineup.build(ordered, config.hiddenGroups, config.hiddenChannels, settings.sort)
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
        // Don't swap the server list out from under something that's playing from it.
        if (player.film != null || multi.tiles.isNotEmpty()) return
        // A server that comes back is noticed sooner, by recheckFailed. This is for a login that works again.
        config.sources.filter { it.id !in fresh && loads[it.id]?.isActive != true && now - (triedAt[it.id] ?: now) > 10 * 60_000 }.forEach { reload(it) }
        if (settings.refreshHours == 0) return
        val limit = settings.refreshHours * 3_600_000L
        config.sources.filter { s -> s.id in fresh && loadedAt[s.id]?.let { now - it > limit } == true && loads[s.id]?.isActive != true }.forEach { reload(it) }
    }

    private suspend fun recheckFailed() {
        val failed = sessions.values.flatMap { s ->
            s.source.endpoints.filter { s.pool.status(it.id).health == Health.DOWN }.map { s to it }
        }
        if (failed.isEmpty()) return
        withContext(Dispatchers.IO) { failed.forEach { (s, e) -> s.check(e) } }
        refreshStatuses()
        if (player.film != null || multi.tiles.isNotEmpty()) return
        config.sources.filter { s -> s.id !in fresh && loads[s.id]?.isActive != true && s.endpoints.any { statuses[it.id]?.health == Health.READY } }.forEach { reload(it) }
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

    companion object {
        /** The groups someone made, for [groupsIn]. */
        const val OWN = "own"
    }
}
