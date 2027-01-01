package app.steadycast.player.ui

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import app.steadycast.player.AppConfig
import app.steadycast.player.AppModel
import app.steadycast.player.Popup
import app.steadycast.player.Popup.Option
import app.steadycast.player.Screen
import app.steadycast.player.core.Archive
import app.steadycast.player.core.Channel
import app.steadycast.player.core.CustomGroup
import app.steadycast.player.core.Group
import app.steadycast.player.core.Groups
import app.steadycast.player.core.GuideLayout
import app.steadycast.player.core.Picture
import app.steadycast.player.core.Programme

/** The menu for a channel in the guide or a list. */
fun AppModel.channelMenu(c: Channel, p: Programme? = null) {
    val favorite = c.key in config.favorites
    val group = Groups.key(c)
    popup = Popup.Choose(
        c.name,
        listOfNotNull(
            Option("Watch") { play(c) { screen = Screen.PLAYER } },
            if (p != null) Option("Program description", p.title) { popup = Popup.About(c, p) } else null,
            if (p != null && Archive.available(c, p, now)) Option("Watch from the start", p.title) { playProgramme(c, p) } else null,
            Option(if (recordingOn(c) != null) "Stop recording" else "Record", if (p != null && p.start > now) p.title else "") { recordMenu(c, p) },
            if (p != null && p.start > now) Option(if (config.reminders.any { it.channelKey == c.key && it.start == p.start }) "Remove reminder" else "Remind me", p.title) { remind(c, p) } else null,
            Option("Program list") { popup = Popup.Programs(c) },
            Option(if (favorite) "Remove from favorites" else "Add to favorites") { toggleFavorite(c) },
            Option("Add to a group", "One of your own") { chooseGroup(c) },
            config.customGroups.firstOrNull { it.id == customGroup }?.let { g -> Option("Remove from ${g.name}") { takeFromGroup(c, g.id) } },
            if (canMove()) Option("Move channel", "Change its place in this list") { popup = Popup.Move(c) } else null,
            Option("Watch in multiview", if (player.channel != null && player.channel?.key != c.key) "Next to ${player.channel?.name}" else "") { openMultiview(c) },
            Option("Rename channel") { renameChannel(c) },
            Option("Shift guide times", shiftText(config.guideShifts[c.key] ?: 0)) { chooseShift(config.guideShifts[c.key] ?: 0) { shiftGuide(c, it) } },
            Option(if (c.key in config.lockedChannels) "Unlock channel" else "Lock channel") { lockChannel(c, c.key !in config.lockedChannels) },
            Option("Hide channel") { hideChannel(c, true); say("${c.name} hidden. Bring it back in Settings, TV guide.") },
            Option("Hide group", groupName(c.category)) { setHidden(listOf(group), true); say("Group hidden. Bring it back in Manage groups.") },
            Option("Play in another app", "Shares the stream address, including your login") { playOutside(c) },
        ),
    )
}

/** For a program that hasn't started. */
fun AppModel.laterMenu(c: Channel, p: Programme) {
    val reminded = config.reminders.any { it.channelKey == c.key && it.start == p.start }
    popup = Popup.Choose(
        p.title,
        listOf(
            Option("Record") { recordMenu(c, p) },
            Option(if (reminded) "Remove reminder" else "Remind me") { remind(c, p) },
        ),
        "${c.name}, ${clock(p.start)} to ${clock(p.stop)}",
    )
}

private fun AppModel.chooseGroup(c: Channel) {
    popup = Popup.Choose(
        "Add ${c.name} to",
        config.customGroups.map { g -> Option(g.name, if (c.key in g.channels) "Already in this group" else "") { addToGroup(c, g.id); say("Added to ${g.name}.") } } +
            Option("A new group") { newGroup(c) },
    )
}

fun AppModel.newGroup(first: Channel? = null) {
    popup = Popup.Ask("New group", "Name") { if (it.isBlank()) "Give it a name." else { addGroup(it, first); say(if (first == null) "Group added. Hold a channel to put it in." else "Added to ${it.trim()}."); null } }
}

fun AppModel.customGroupMenu(g: CustomGroup) {
    popup = Popup.Choose(
        g.name,
        listOfNotNull(
            if (config.customGroups.size > 1) Option("Move group", "Change its place among your groups") { popup = Popup.MoveGroup(AppModel.OWN, g.id, g.name) } else null,
            Option("Rename group") { popup = Popup.Ask("Rename group", "Name", g.name) { if (it.isBlank()) "Give it a name." else { renameGroup(g.id, it); null } } },
            Option("Delete group", "Its channels stay where they are") { removeGroup(g.id) },
        ),
        "To change the order of its channels, hold a channel in this group and choose Move channel.",
    )
}

fun AppModel.groupMenu(g: Group) {
    val locked = g.key in config.lockedGroups
    val hidden = g.key in config.hiddenGroups
    val name = groupName(g.name).ifBlank { "No group" }
    popup = Popup.Choose(
        name,
        listOfNotNull(
            if (!hidden && g.name.isNotBlank()) Option("Move group", "Change its place in the list") { popup = Popup.MoveGroup(AppConfig.GROUPS, g.name, name) } else null,
            Option(if (hidden) "Show group" else "Hide group") { setHidden(listOf(g.key), !hidden) },
            Option(if (locked) "Unlock group" else "Lock group") { lockGroup(g.key, !locked) },
            if (screen != Screen.GROUPS) Option("Manage groups") { groupsOpen = false; screen = Screen.GROUPS } else null,
        ),
    )
}

private fun AppModel.renameChannel(c: Channel) {
    popup = Popup.Ask("Rename channel", "Name", c.name, "Leave it blank to go back to the provider's name.") { rename(c, it); null }
}

fun shiftText(m: Int) = when {
    m == 0 -> "No shift"
    else -> (if (m > 0) "+" else "-") + Math.abs(m).let { a -> listOfNotNull(if (a >= 60) "${a / 60} h" else null, if (a % 60 > 0) "${a % 60} min" else null).joinToString(" ") }
}

fun AppModel.chooseShift(current: Int, set: (Int) -> Unit) {
    popup = Popup.Choose("Shift guide times", (-720..720 step 30).map { m -> Option(shiftText(m), selected = m == current) { set(m) } }, "Use this when programs show at the wrong time.")
}

@OptIn(UnstableApi::class)
fun AppModel.audioMenu() {
    val t = player.tracks(C.TRACK_TYPE_AUDIO)
    if (t.isEmpty()) return say("There are no audio tracks to choose from.")
    popup = Popup.Choose("Audio track", t.map { Option(it.name, selected = it.selected, pick = it.select) })
}

@OptIn(UnstableApi::class)
fun AppModel.subtitleMenu() {
    val t = player.tracks(C.TRACK_TYPE_TEXT)
    if (t.isEmpty()) return say("There are no subtitles.")
    popup = Popup.Choose("Subtitles", listOf(Option("Off", selected = t.none { it.selected }) { player.subtitlesOff() }) + t.map { Option(it.name, selected = it.selected, pick = it.select) })
}

fun AppModel.nextPicture() {
    val next = Picture.entries[(settings.picture.ordinal + 1) % Picture.entries.size]
    change(settings.copy(picture = next))
    say(next.label)
}

fun AppModel.sleepMenu() {
    val left = sleepAt?.let { ((it - System.currentTimeMillis()) / 60_000).coerceAtLeast(1) }
    popup = Popup.Choose(
        "Sleep timer", listOf(0, 15, 30, 45, 60, 90, 120, 180).map { m -> Option(if (m == 0) "Off" else "$m minutes", selected = m == 0 && left == null) { sleepIn(m) } },
        left?.let { "Playback stops in about $it minutes." }.orEmpty(),
    )
}

fun AppModel.factsPopup() {
    popup = Popup.Choose("Stream details", player.facts().map { (k, v) -> Option(k, v) {} })
}

/** The menu while watching. [pip] is null where the device has no picture-in-picture. */
fun AppModel.playerMenu(pip: (() -> Unit)?) {
    val c = player.channel ?: return
    popup = Popup.Choose(
        c.name,
        listOfNotNull(
            if (player.archive != null) Option("Back to live") { player.goLive() } else null,
            Option("Program list") { popup = Popup.Programs(c) },
            Option(if (recordingOn(c) != null) "Stop recording" else "Record") { recordMenu(c, epg[c.key]?.let { GuideLayout.current(it, now) }) },
            Option("Multiview", "Watch other channels next to this one") { openMultiview() },
            Option(if (c.key in config.favorites) "Remove from favorites" else "Add to favorites") { toggleFavorite(c) },
            Option("Audio track") { audioMenu() },
            Option("Subtitles") { subtitleMenu() },
            Option("Picture size", settings.picture.label) { nextPicture() },
            Option("Sleep timer") { sleepMenu() },
            pip?.let { Option("Picture-in-picture", pick = it) },
            Option("Stream details") { factsPopup() },
            Option("Channel options") { channelMenu(c) },
            Option("Settings") { openSettings() },
        ),
    )
}

/** The menu while watching a movie, episode or recording. */
fun AppModel.filmPlayerMenu(pip: (() -> Unit)?) {
    val f = player.film ?: return
    popup = Popup.Choose(
        f.title,
        listOfNotNull(
            Option("Start over") { player.seekFilm(0) },
            nextEpisode()?.let { n -> Option("Next episode", n.subtitle) { play(n, 0) } },
            Option("Speed", speedName(player.speed)) {
                popup = Popup.Choose("Speed", listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).map { x -> Option(speedName(x), selected = x == player.speed) { player.setSpeed(x) } })
            },
            Option("Audio track") { audioMenu() },
            Option("Subtitles") { subtitleMenu() },
            Option("Picture size", settings.picture.label) { nextPicture() },
            Option("Sleep timer") { sleepMenu() },
            pip?.let { Option("Picture-in-picture", pick = it) },
            Option("Stream details") { factsPopup() },
        ),
        f.subtitle,
    )
}

private fun speedName(x: Float) = if (x == 1f) "Normal" else "${x.toString().removeSuffix(".0")}x"

fun AppModel.openSettings() {
    if (settings.lockSettings) withPin { screen = Screen.SETTINGS } else screen = Screen.SETTINGS
}

fun AppModel.openServers() {
    if (settings.lockSettings) withPin { screen = Screen.SERVERS } else screen = Screen.SERVERS
}
