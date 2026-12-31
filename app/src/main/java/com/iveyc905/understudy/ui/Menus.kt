package com.iveyc905.understudy.ui

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.iveyc905.understudy.AppModel
import com.iveyc905.understudy.Popup
import com.iveyc905.understudy.Popup.Option
import com.iveyc905.understudy.Screen
import com.iveyc905.understudy.core.Archive
import com.iveyc905.understudy.core.Channel
import com.iveyc905.understudy.core.Groups
import com.iveyc905.understudy.core.Picture
import com.iveyc905.understudy.core.Programme

/** The menu for a channel in the guide or a list. */
fun AppModel.channelMenu(c: Channel, p: Programme? = null) {
    val favorite = c.key in config.favorites
    val group = Groups.key(c)
    popup = Popup.Choose(
        c.name,
        listOfNotNull(
            Option("Watch") { play(c) { screen = Screen.PLAYER } },
            if (p != null && Archive.available(c, p, now)) Option("Watch from the start", p.title) { playProgramme(c, p) } else null,
            if (p != null && p.start > now) Option(if (config.reminders.any { it.channelKey == c.key && it.start == p.start }) "Remove reminder" else "Remind me", p.title) { remind(c, p) } else null,
            Option("Program list") { popup = Popup.Programs(c) },
            Option(if (favorite) "Remove from favorites" else "Add to favorites") { toggleFavorite(c) },
            Option("Rename channel") { renameChannel(c) },
            Option("Shift guide times", shiftText(config.guideShifts[c.key] ?: 0)) { chooseShift(config.guideShifts[c.key] ?: 0) { shiftGuide(c, it) } },
            Option(if (c.key in config.lockedChannels) "Unlock channel" else "Lock channel") { lockChannel(c, c.key !in config.lockedChannels) },
            Option("Hide channel") { hideChannel(c, true); say("${c.name} hidden. Bring it back in Settings, TV guide.") },
            Option("Hide group", c.category) { setHidden(listOf(group), true); say("Group hidden. Bring it back in Manage groups.") },
            Option("Play in another app", "Shares the stream address, including your login") { playOutside(c) },
        ),
    )
}

fun AppModel.groupMenu(key: String, name: String) {
    val locked = key in config.lockedGroups
    popup = Popup.Choose(
        name,
        listOf(
            Option("Hide group") { setHidden(listOf(key), true) },
            Option(if (locked) "Unlock group" else "Lock group") { lockGroup(key, !locked) },
            Option("Manage groups") { groupsOpen = false; screen = Screen.GROUPS },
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
    if (t.isEmpty()) return say("This channel has no audio tracks to choose from.")
    popup = Popup.Choose("Audio track", t.map { Option(it.name, selected = it.selected, pick = it.select) })
}

@OptIn(UnstableApi::class)
fun AppModel.subtitleMenu() {
    val t = player.tracks(C.TRACK_TYPE_TEXT)
    if (t.isEmpty()) return say("This channel has no subtitles.")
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

fun AppModel.openSettings() {
    if (settings.lockSettings) withPin { screen = Screen.SETTINGS } else screen = Screen.SETTINGS
}

fun AppModel.openServers() {
    if (settings.lockSettings) withPin { screen = Screen.SERVERS } else screen = Screen.SERVERS
}
