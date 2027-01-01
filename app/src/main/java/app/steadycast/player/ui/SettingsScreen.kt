package app.steadycast.player.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import app.steadycast.player.AppModel
import app.steadycast.player.BootReceiver
import app.steadycast.player.BuildConfig
import app.steadycast.player.Popup
import app.steadycast.player.Popup.Option
import app.steadycast.player.Recordings
import app.steadycast.player.Screen
import app.steadycast.player.Updater
import app.steadycast.player.core.Accent
import app.steadycast.player.core.BackupPlan
import app.steadycast.player.core.ChannelNames
import app.steadycast.player.core.ClockStyle
import app.steadycast.player.core.FilmKind
import app.steadycast.player.core.FirstGroup
import app.steadycast.player.core.GuideAction
import app.steadycast.player.core.Picture
import app.steadycast.player.core.PlayerAction
import app.steadycast.player.core.RemoteButton
import app.steadycast.player.core.Settings
import app.steadycast.player.core.Size
import app.steadycast.player.core.SortBy
import app.steadycast.player.core.StartOn
import app.steadycast.player.core.ThemeName
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class Item(val title: String, val value: String = "", val note: String = "", val press: () -> Unit)
private class Section(val name: String, val items: List<Item>)

private fun AppModel.toggle(title: String, on: Boolean, note: String = "", set: Settings.(Boolean) -> Settings) =
    Item(title, if (on) "On" else "Off", note) { change(settings.set(!on)) }

private fun <T> AppModel.choice(title: String, now: T, all: List<T>, name: (T) -> String, note: String = "", set: Settings.(T) -> Settings) =
    Item(title, name(now), note) { popup = Popup.Choose(title, all.map { o -> Option(name(o), selected = o == now) { change(settings.set(o)) } }, note) }

private val LANGUAGES = listOf("", "en", "es", "fr", "de", "it", "pt", "nl", "pl", "sv", "no", "da", "fi", "tr", "ar", "hi", "ru", "uk", "el", "ro", "zh", "ja", "ko", "vi", "so", "hmn")
private fun languageName(code: String) = Locale.forLanguageTag(code).getDisplayLanguage(Locale.getDefault()).ifBlank { code }

private fun sections(m: AppModel, tv: Boolean, backup: () -> Unit, restore: () -> Unit): List<Section> {
    val s = m.settings
    val c = m.config
    return listOf(
        Section("General", listOf(
            m.choice("Open the app on", s.startOn, StartOn.entries, { it.label }) { copy(startOn = it) },
            m.toggle("Confirm before exiting", s.confirmExit, "Press Back twice to leave the app.") { copy(confirmExit = it) },
            m.toggle("Picture-in-picture on Home", s.pipOnHome, "Keeps playing in a small window, on devices that support it.") { copy(pipOnHome = it) },
            Item("Open when the device starts", if (s.startOnBoot) "On" else "Off", "For a TV you use mostly for this app.") { m.toggleBoot() },
        )),
        Section("Servers", listOf(
            Item("Manage servers", "${c.sources.size}", "Add, test, reorder and edit servers and their backups.") { m.screen = Screen.SERVERS },
            Item("Manage groups", "${c.hiddenGroups.size} hidden") { m.screen = Screen.GROUPS },
            m.toggle("Hide new groups", s.hideNewGroups, "Groups your provider adds later start out hidden.") { copy(hideNewGroups = it) },
            m.choice("Update channels and guide", s.refreshHours, listOf(0, 4, 6, 12, 24), { if (it == 0) "Only when the app opens" else "Every $it hours" }) { copy(refreshHours = it) },
            Item("Update now") { c.sources.forEach { m.reload(it) }; m.library.reset(); m.say("Updating channels and guide.") },
        )),
        Section("TV guide", listOf(
            m.choice("Hours shown", s.guideHours, listOf(1, 2, 3, 4), { if (it == 1) "1 hour" else "$it hours" }) { copy(guideHours = it) },
            m.choice("Row height", s.rowSize, Size.entries, { it.label }) { copy(rowSize = it) },
            m.choice("Open on group", s.firstGroup, FirstGroup.entries, { it.label }, "On a TV. Without any favorites, the guide opens on all channels.") { copy(firstGroup = it) },
            m.choice("Channel order", s.sort, SortBy.entries, { it.label }) { copy(sort = it) },
            m.toggle("Preview", s.showPreview, "First press previews a channel, second opens it. Turn off to go straight to full screen.") { copy(showPreview = it) },
            m.toggle("Channel numbers", s.showNumbers) { copy(showNumbers = it) },
            m.toggle("Channel logos", s.showLogos) { copy(showLogos = it) },
            m.toggle("Channel names editor", s.cleanNames, "Takes prefixes and suffixes off channel and group names, such as US: or FHD.") { copy(cleanNames = it) },
            Item("Prefixes to remove", listed(s.prefixes)) { m.namesMenu(front = true) },
            Item("Suffixes to remove", listed(s.suffixes)) { m.namesMenu(front = false) },
            Item("Group prefixes to remove", listed(s.groupPrefixes), "Also for movie and series groups.") { m.namesMenu(front = true, groups = true) },
            Item("Group suffixes to remove", listed(s.groupSuffixes)) { m.namesMenu(front = false, groups = true) },
            Item("Undo channel moves", if (c.orders.isEmpty()) "None" else "", "Puts channels back in your provider's order. Your own groups keep theirs.") { m.resetOrder(); m.say("Channels are back in your provider's order.") },
            Item("Undo group moves", if (c.groupOrders.isEmpty()) "None" else "", "Puts channel, movie and series groups back in your provider's order.") { m.resetGroupOrder(); m.say("Groups are back in your provider's order.") },
            Item("Show hidden channels", "${c.hiddenChannels.size} hidden", "Brings back every channel you've hidden one by one.") { m.showHiddenChannels(); m.say("Hidden channels are back.") },
        )),
        Section("Appearance", listOf(
            m.choice("Theme", s.theme, ThemeName.entries, { it.label }) { copy(theme = it) },
            m.choice("Highlight color", s.accent, Accent.entries, { it.label }) { copy(accent = it) },
            m.choice("Text size", s.textSize, Size.entries, { it.label }) { copy(textSize = it) },
            m.choice("Clock", s.clock, ClockStyle.entries, { it.label }) { copy(clock = it) },
            m.choice("Panel opacity", s.panelOpacity, listOf(55, 70, 85, 100), { "$it%" }, "For the panels over full-screen video.") { copy(panelOpacity = it) },
            m.choice("Hide panels after", s.panelSeconds, listOf(3, 5, 8, 12, 0), { if (it == 0) "Never" else "$it seconds" }, "Channel lists stay up three times as long.") { copy(panelSeconds = it) },
            m.toggle("Clock over video", s.clockInPlayer) { copy(clockInPlayer = it) },
        )),
        Section("Playback", listOf(
            m.choice("Buffer", s.buffer, Size.entries, { it.label }, "Larger rides out a shaky connection but starts slower.") { copy(buffer = it) },
            m.choice("Switch servers after", s.stallSeconds, listOf(5, 10, 15, 20, 30), { "$it seconds" }, "How long a stream can stall before the next server takes over.") { copy(stallSeconds = it) },
            m.choice("Picture size", s.picture, Picture.entries, { it.label }) { copy(picture = it) },
            m.toggle("Match frame rate", s.matchFrameRate, "Changes the TV's refresh rate to suit the video. The screen may go black for a moment.") { copy(matchFrameRate = it) },
            m.choice("Video decoder", s.softwareDecoder, listOf(false, true), { if (it) "Software" else "Hardware" }, "Try Software if a channel shows a broken picture.") { copy(softwareDecoder = it) },
            m.toggle("Tunneled playback", s.tunneling, "Can smooth 4K on some TVs. Turn off if you lose picture or sound.") { copy(tunneling = it) },
            m.choice("Preferred audio", s.audioLanguage, LANGUAGES, { if (it.isEmpty()) "Stream default" else languageName(it) }) { copy(audioLanguage = it) },
            m.choice("Subtitles", s.subtitleLanguage, LANGUAGES, { if (it.isEmpty()) "Off" else languageName(it) }) { copy(subtitleLanguage = it) },
            m.choice("Pause and rewind live TV", s.pauseMinutes, listOf(0, 15, 30, 60, 120), { if (it == 0) "Off" else "Up to ${length(it * 60)}" }, "Keeps what you're watching on this device, which takes roughly 1 to 4 GB an hour. Applies from the next channel you open. Turn it off on devices with little storage.") { copy(pauseMinutes = it) },
            m.toggle("Play the next episode", s.nextEpisode, "Starts it when one ends.") { copy(nextEpisode = it) },
            m.choice("Skip step", s.skipSeconds, listOf(10, 30, 60, 120, 300), { if (it < 60) "$it seconds" else "${it / 60} min" }, "For movies, recordings, catch-up and live TV. Some catch-up servers can only skip by whole minutes.") { copy(skipSeconds = it) },
            m.toggle("Always use another player", s.externalPlayer, "Opens channels in another video app, which gets the stream address and your login. Failover won't work there.") { copy(externalPlayer = it) },
            Item("Sleep timer", if (m.sleepAt != null) "On" else "Off") { m.sleepMenu() },
        )),
        Section("Recording", listOf(
            m.choice("Start early", s.recordEarly, listOf(0, 1, 2, 5, 10), { if (it == 0) "On time" else "$it min" }) { copy(recordEarly = it) },
            m.choice("Finish late", s.recordLate, listOf(0, 1, 3, 5, 10, 15, 30), { if (it == 0) "On time" else "$it min" }, "Useful for sports that run over.") { copy(recordLate = it) },
            Recordings.places(m.getApplication()).let { places ->
                m.choice("Save to", s.recordTo.takeIf { it in places.indices } ?: 0, places.indices.toList(), { places[it].first }, "USB drives and cards appear here once plugged in. Recordings are deleted if you uninstall the app.") { copy(recordTo = it) }
            },
            Item("See recordings", "${Recordings.list.size}") { m.screen = Screen.RECORDINGS },
        )),
        Section("Remote: TV guide", RemoteButton.entries.map { b ->
            m.choice(b.label, s.guideAction(b), GuideAction.entries, { it.label }) { copy(guideRemote = if (it == b.guide) guideRemote - b else guideRemote + (b to it)) }
        } + m.addedKeys(s.guideKeys, GuideAction.entries, { it.label }) { copy(guideKeys = it) } +
            Item("Restore to defaults", note = "The number buttons go to a channel. Back goes to the groups, then the menu.") { m.change(s.copy(guideRemote = emptyMap(), guideKeys = emptyMap())); m.say("Guide buttons are back to normal.") }),
        Section("Remote: player", RemoteButton.entries.map { b ->
            m.choice(b.label, s.action(b), PlayerAction.entries, { it.label }) { copy(remote = if (it == b.usual) remote - b else remote + (b to it)) }
        } + m.addedKeys(s.keys, PlayerAction.entries, { it.label }) { copy(keys = it) } +
            Item("Restore to defaults", note = "The number buttons switch channel. In movies and recordings, Left and Right skip.") { m.change(s.copy(remote = emptyMap(), keys = emptyMap())); m.say("Player buttons are back to normal.") }),
        Section("Parental controls", listOfNotNull(
            Item(if (c.pin.isEmpty()) "Set a PIN" else "Change PIN", note = "Lock channels and groups by holding OK on them.") { m.withPin { m.askNewPin { m.say("PIN saved.") } } },
            if (c.pin.isNotEmpty()) Item("Lock settings and servers", if (s.lockSettings) "On" else "Off") { m.withPin { m.change(m.settings.copy(lockSettings = !s.lockSettings)) } } else null,
            if (c.pin.isNotEmpty()) Item("Lock again now", if (m.unlocked) "Unlocked" else "Locked", "Locks also come back whenever you leave the app.") { m.lockNow() } else null,
            if (c.pin.isNotEmpty()) Item("Remove PIN", note = "Also unlocks every channel and group.") { m.withPin { m.setPin(""); m.say("PIN removed.") } } else null,
        )),
        Section("Reminders", listOf(
            m.toggle("Switch channel automatically", s.reminderSwitches, "Otherwise the app asks first. Reminders only work while the app is open.") { copy(reminderSwitches = it) },
        ) + c.reminders.map { r -> Item(r.title, "${dayAndTime(r.start)}", "${r.channelName}. OK removes it.") { m.forget(r) } }),
        Section("Backup", m.backupItems(tv, backup, restore)),
        Section("About", listOf(
            Item("Steadycast", "Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", "No ads, accounts or tracking.") {},
            Item("Check for updates", Updater.note, "Downloads the latest version from GitHub. Your servers and settings stay.") { m.checkForUpdate() },
        )),
    )
}

private fun AppModel.askToOpen(file: ByteArray?, password: String = "") {
    if (file == null) return say("That file couldn't be read.")
    popup = Popup.Ask("Restore a backup", "Backup password", password, "This replaces your servers, favorites and settings.", secret = true) { p ->
        viewModelScope.launch { say(if (restoreBackup(file, p)) "Backup restored." else "Wrong password, or not a Steadycast backup.") }
        null
    }
}

private fun often(days: Int) = when (days) { 0 -> "Off"; 1 -> "Every day"; 7 -> "Every week"; else -> "Every $days days" }
private fun dateAndTime(t: Long) = java.text.SimpleDateFormat("MMM d", Locale.getDefault()).format(java.util.Date(t)) + ", " + clock(t)

private fun AppModel.backupItems(tv: Boolean, backup: () -> Unit, restore: () -> Unit): List<Item> {
    val b = backups
    val p = config.backup
    val places = b.places()
    return listOfNotNull(
        Item("Automatic backup", often(p.every), "Saves your servers, favorites and settings while the app is open.") {
            popup = Popup.Choose("Automatic backup", listOf(0, 1, 3, 7).map { days ->
                Option(often(days), selected = days == p.every) {
                    if (days == 0 || p.password.isNotEmpty()) b.change { copy(every = days) }
                    else backupPassword { b.change { copy(every = days) }; backupPlace(tv) }
                }
            })
        },
        Item("Save to", if (p.drive) "Google Drive" else places[p.place.coerceIn(places.indices)].first) { backupPlace(tv) },
        choiceOfPlan("Backups to keep", p.keep, listOf(3, 5, 10, 20), "Older ones from this device are deleted.") { copy(keep = it) },
        Item("Backup password", if (p.password.isEmpty()) "Not set" else "Set", "Needed to restore. Backups already made keep the password they had.") { backupPassword {} },
        if (b.drive == null) null else Item("Google Drive", if (p.token.isEmpty()) "Not signed in" else "Signed in", "The app can only see files it made itself.") {
            if (p.token.isEmpty()) signInToDrive(tv) {}
            else popup = Popup.Choose("Sign out of Google Drive?", listOf(Option("Sign out") { b.signOut(); say("Signed out.") }, Option("Cancel") {}), "Automatic backups to Google Drive stop. The ones already there stay.")
        },
        Item("Back up now", if (b.busy) "Working" else if (p.madeAt > 0) dateAndTime(p.madeAt) else "Never", p.problem) {
            if (p.password.isEmpty()) backupPassword { b.run() } else b.run()
        },
        Item("Restore an automatic backup", note = "On a new device, " + (if (b.drive != null) "sign in to Google Drive first." else "use Restore from a file.")) { pickBackup() },
        Item("Back up to a file", note = "Saves everything, including server logins, in a file locked with a password.", press = backup),
        Item("Restore from a file", note = "Replaces what's set up now.", press = restore),
    )
}

private fun <T> AppModel.choiceOfPlan(title: String, now: T, all: List<T>, note: String, set: BackupPlan.(T) -> BackupPlan) =
    Item(title, "$now", note) { popup = Popup.Choose(title, all.map { o -> Option("$o", selected = o == now) { backups.change { set(o) } } }, note) }

private fun AppModel.backupPassword(then: () -> Unit) {
    popup = Popup.Ask("Backup password", "Password", note = "Backups hold your server logins, so they're locked with this. Write it down: you need it to restore on a new device.", secret = true) {
        if (it.length < 6) "Use at least 6 characters." else { backups.change { copy(password = it) }; then(); null }
    }
}

private fun AppModel.backupPlace(tv: Boolean) {
    val p = config.backup
    val drive = if (backups.drive == null) emptyList() else listOf(Option("Google Drive", if (p.token.isEmpty()) "You'll sign in with a code" else "", p.drive) {
        if (p.token.isEmpty()) signInToDrive(tv) { backups.change { copy(drive = true) } } else backups.change { copy(drive = true) }
    })
    popup = Popup.Choose("Save backups to", drive + backups.places().mapIndexed { i, (name, _) ->
        Option(name, "Deleted if you uninstall the app", !p.drive && p.place == i) { backups.change { copy(drive = false, place = i) } }
    })
}

private fun AppModel.signInToDrive(tv: Boolean, then: () -> Unit) {
    say("Asking Google for a code.")
    var shown: Popup? = null
    backups.signIn({ code ->
        fun show() {
            shown = Popup.Choose("Your code is ${code.user}", listOfNotNull(
                if (tv) null else Option("Copy the code and open the page") {
                    val app = getApplication<Application>()
                    (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Code", code.user))
                    runCatching { app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.page)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    show()
                },
                Option("Cancel") { backups.cancelSignIn() },
            ), "On a phone or computer, go to ${code.page.removePrefix("https://").removePrefix("www.")}, enter the code and allow access. This closes by itself.")
            popup = shown
        }
        show()
    }) { problem ->
        if (popup === shown) popup = null
        if (problem == null) then()
        say(problem ?: "Signed in to Google Drive.")
    }
}

private fun AppModel.pickBackup() {
    say("Looking for backups.")
    viewModelScope.launch {
        val (found, problem) = backups.find()
        popup = Popup.Choose(
            if (found.isEmpty()) "No backups found" else "Restore a backup",
            if (found.isEmpty()) listOf(Option("OK") {}) else found.map { s -> Option(s.name.removePrefix("Steadycast ").removeSuffix(".bin"), s.place) { viewModelScope.launch { askToOpen(backups.read(s), config.backup.password) } } },
            problem,
        )
    }
}

/** Rows for buttons someone added, and one to add another. */
private fun <T> AppModel.addedKeys(now: Map<Int, T>, all: List<T>, name: (T) -> String, save: Settings.(Map<Int, T>) -> Settings): List<Item> {
    fun pick(code: Int) {
        popup = Popup.Choose(keyName(code), listOfNotNull(if (code in now) Option("Remove this button") { change(settings.save(now - code)) } else null) +
            all.map { a -> Option(name(a), selected = now[code] == a) { change(settings.save(now + (code to a))) } })
    }
    return now.map { (code, a) -> Item(keyName(code), name(a)) { pick(code) } } +
        Item("Add a button", note = "For a button on your remote that isn't listed here.") { popup = Popup.Press("Add a button") { pick(it) } }
}

private fun listed(names: List<String>) = when {
    names.isEmpty() -> "None"
    names.size <= 3 -> names.joinToString(", ")
    else -> "${names.take(2).joinToString(", ")} and ${names.size - 2} more"
}

/** Offers what's in the channel names already, because typing with a remote is slow. */
private fun AppModel.namesMenu(front: Boolean, groups: Boolean = false, at: Int? = null) {
    val s = settings
    val chosen = if (groups) (if (front) s.groupPrefixes else s.groupSuffixes) else if (front) s.prefixes else s.suffixes
    val names = if (groups) (originalChannels().map { it.category } + FilmKind.entries.flatMap { k -> library.items(k).map { it.category } }).distinct() else originalChannels().map { it.name }
    val found = names.let { if (front) ChannelNames.prefixesIn(it) else ChannelNames.suffixesIn(it) }
    val word = (if (groups) "Group " else "") + (if (front) "prefixes" else "suffixes")
    val title = word.replaceFirstChar(Char::uppercase) + " to remove"
    val thing = if (groups) "group" else "channel"
    fun save(names: List<String>) =
        change(settings.copy(cleanNames = settings.cleanNames || names.isNotEmpty()).run {
            when {
                groups && front -> copy(groupPrefixes = names)
                groups -> copy(groupSuffixes = names)
                front -> copy(prefixes = names)
                else -> copy(suffixes = names)
            }
        })
    val rows = found + (chosen - found.map { it.first }.toSet()).map { it to 0 }
    popup = Popup.Choose(
        title,
        listOf(Option("Type them in", "Separated by commas") {
            popup = Popup.Ask(title, word.replaceFirstChar(Char::uppercase), chosen.joinToString(", "), "Separate them with commas.") { save(ChannelNames.parse(it)); null }
        }) + rows.mapIndexed { i, (name, count) ->
            val on = name in chosen
            Option(name, (if (on) "Removed" else "Shown") + if (count > 0) ", on $count $thing${if (count == 1) "" else "s"}" else "") {
                save(if (on) chosen - name else chosen + name)
                namesMenu(front, groups, i + 1)
            }
        },
        if (found.isEmpty()) "" else "These are at the ${if (front) "start" else "end"} of your $thing names. Choose one to remove or show it.", at,
    )
}

private fun AppModel.toggleBoot() {
    val on = !settings.startOnBoot
    change(settings.copy(startOnBoot = on))
    val app = getApplication<Application>()
    if (!on || BootReceiver.allowed(app)) return
    popup = Popup.Choose(
        "One more step", listOf(
            Option("Open that setting") {
                val opened = runCatching {
                    app.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
                if (!opened) popup = Popup.Choose("This device doesn't show that setting", listOf(Option("OK") {}), "You can still allow it from a computer with: adb shell appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
            },
            Option("Not now") {},
        ), "Android only lets an app open itself if it's allowed to display over other apps.",
    )
}

private fun dayAndTime(t: Long) = java.text.SimpleDateFormat("EEE", Locale.getDefault()).format(java.util.Date(t)) + " " + clock(t)

@Composable
fun SettingsScreen(model: AppModel) {
    val tv = LocalIsTv.current
    val (backup, restore) = rememberBackup(model)
    val all = sections(model, tv, backup, restore)
    var at by remember { mutableIntStateOf(if (tv) 0 else -1) }
    if (tv) Row(Modifier.fillMaxSize()) {
        val placed = remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val current = remember { FocusRequester() }
        val top = remember { FocusRequester() }
        val list = remember(at) { LazyListState() }
        // Without this, the remote lands on whichever row happens to be level with the last one.
        val toItems = { scope.launch { list.scrollToItem(0); withFrameNanos { }; runCatching { top.requestFocus() } }; Unit }
        LazyColumn(Modifier.width(300.dp).fillMaxHeight().background(Ink.Bar).padding(horizontal = 12.dp), contentPadding = PaddingValues(vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item { Label("Settings", 28 to 32, Modifier.padding(start = 14.dp, bottom = 12.dp), FontWeight.SemiBold) }
            itemsIndexed(all) { i, s ->
                Tap(
                    { at = i; toItems() },
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).onArrow(Key.DirectionRight, toItems)
                        .then(if (i == at) Modifier.focusRequester(current).autoFocus(placed) else Modifier),
                    if (i == at) Ink.Raised else Ink.Bar, align = Alignment.CenterStart, onFocus = { at = i },
                ) { Label(s.name, 17 to 19, Modifier.padding(horizontal = 14.dp), if (i == at) FontWeight.SemiBold else FontWeight.Medium) }
            }
        }
        Items(all[at], Modifier.weight(1f).padding(start = 32.dp, end = 48.dp).onArrow(Key.DirectionLeft) { runCatching { current.requestFocus() } }, list, top)
    } else if (at < 0) LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentPadding = PaddingValues(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Label("Settings", 32 to 40, Modifier.padding(bottom = 10.dp), FontWeight.SemiBold) }
        itemsIndexed(all) { i, s ->
            Tap({ at = i }, Modifier.fillMaxWidth().heightIn(min = 58.dp), Ink.Card, align = Alignment.CenterStart) { Label(s.name, 17 to 19, Modifier.padding(horizontal = 16.dp), FontWeight.Medium) }
        }
    } else {
        BackHandler { at = -1 }
        Items(all[at], Modifier.fillMaxSize().padding(horizontal = 20.dp))
    }
}

private fun Modifier.onArrow(key: Key, go: () -> Unit) = onPreviewKeyEvent { e ->
    if (e.key != key) return@onPreviewKeyEvent false
    if (e.type == KeyEventType.KeyDown) go()
    true
}

@Composable
private fun Items(s: Section, modifier: Modifier, state: LazyListState = rememberLazyListState(), top: FocusRequester? = null) =
    LazyColumn(modifier.fillMaxHeight(), state, contentPadding = PaddingValues(vertical = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Label(s.name, 28 to 30, Modifier.padding(bottom = 8.dp), FontWeight.SemiBold) }
        itemsIndexed(s.items) { i, x ->
            Tap(x.press, Modifier.fillMaxWidth().heightIn(min = 60.dp).then(if (i == 0 && top != null) Modifier.focusRequester(top) else Modifier), Ink.Card, align = Alignment.CenterStart) {
                Row(Modifier.padding(horizontal = 18.dp, vertical = 10.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Label(x.title, 17 to 19, weight = FontWeight.Medium)
                        if (x.note.isNotEmpty()) Label(x.note, 14 to 16)
                    }
                    if (x.value.isNotEmpty()) Label(x.value, 15 to 18, weight = FontWeight.SemiBold)
                }
            }
        }
    }

private const val FILE = "steadycast-backup.bin"
private fun appFile(c: Context) = File(c.getExternalFilesDir(null), FILE)

/**
 * Backup and restore through the system file picker. Fire TV and some TVs don't have one, so
 * there the file goes to the app's own folder, which a computer can reach with adb.
 */
@Composable
private fun rememberBackup(model: AppModel): Pair<() -> Unit, () -> Unit> {
    val context = LocalContext.current
    val scope: CoroutineScope = rememberCoroutineScope()
    var sealed by remember { mutableStateOf<ByteArray?>(null) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        val data = sealed
        sealed = null
        if (uri != null && data != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openOutputStream(uri)!!.use { it.write(data) } }.isSuccess }
            model.say(if (ok) "Backup saved." else "The backup couldn't be saved.")
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) scope.launch {
            model.askToOpen(withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }.getOrNull() })
        }
    }
    val backup = {
        model.popup = Popup.Ask("Back up settings", "Password for this backup", note = "You'll need it to restore. Imported playlist files aren't included.", secret = true) { password ->
            if (password.length < 6) "Use at least 6 characters." else {
                scope.launch {
                    val data = model.makeBackup(password)
                    sealed = data
                    try {
                        save.launch(FILE)
                    } catch (e: ActivityNotFoundException) {
                        sealed = null
                        val ok = withContext(Dispatchers.IO) { runCatching { appFile(context).writeBytes(data) }.isSuccess }
                        model.popup = Popup.Choose(if (ok) "Backup saved" else "The backup couldn't be saved", listOf(Option("OK") {}), if (ok) "This device has no file picker, so it's in ${appFile(context).path}. Copy it off with adb, because uninstalling the app deletes it." else "")
                    }
                }
                null
            }
        }
    }
    val restore: () -> Unit = {
        try {
            open.launch(arrayOf("*/*"))
        } catch (e: ActivityNotFoundException) {
            val f = appFile(context)
            if (f.exists()) model.askToOpen(runCatching { f.readBytes() }.getOrNull())
            else model.popup = Popup.Choose("No backup found", listOf(Option("OK") {}), "This device has no file picker. Copy your backup to ${f.path} with adb, then try again.")
        }
    }
    return backup to restore
}
