package app.steadycast.player.core

/** Everything a person can change. Every field needs a default, so older saved settings still load. */
data class Settings(
    val startOn: StartOn = StartOn.GUIDE,
    val confirmExit: Boolean = true,
    val pipOnHome: Boolean = false,
    val refreshHours: Int = 12,
    val startOnBoot: Boolean = false,

    val theme: ThemeName = ThemeName.MIDNIGHT,
    val accent: Accent = Accent.AMBER,
    val textSize: Size = Size.MEDIUM,
    val clock: ClockStyle = ClockStyle.SYSTEM,

    val guideHours: Int = 2,
    val rowSize: Size = Size.MEDIUM,
    val sort: SortBy = SortBy.PLAYLIST,
    /** The group a TV opens on. */
    val firstGroup: FirstGroup = FirstGroup.FAVORITES,
    val showNumbers: Boolean = true,
    val showLogos: Boolean = true,
    val showPreview: Boolean = true,

    val panelSeconds: Int = 5,
    val panelOpacity: Int = 85,
    val clockInPlayer: Boolean = true,

    val buffer: Size = Size.MEDIUM,
    val stallSeconds: Int = 15,
    val softwareDecoder: Boolean = false,
    val tunneling: Boolean = false,
    val matchFrameRate: Boolean = false,
    val picture: Picture = Picture.FIT,
    val audioLanguage: String = "",
    val subtitleLanguage: String = "",
    val externalPlayer: Boolean = false,
    val skipSeconds: Int = 30,
    /** How much live TV to keep for pausing and rewinding. 0 turns it off. */
    val pauseMinutes: Int = 30,
    val nextEpisode: Boolean = true,
    val filmSort: FilmSort = FilmSort.PROVIDER,

    val recordEarly: Int = 1,
    val recordLate: Int = 3,
    /** Which storage recordings go to, as an index into the device's list. */
    val recordTo: Int = 0,

    /** Buttons someone changed. The rest do what [RemoteButton] says. */
    val remote: Map<RemoteButton, PlayerAction> = emptyMap(),
    val guideRemote: Map<RemoteButton, GuideAction> = emptyMap(),
    /** Buttons someone added, by Android key code. */
    val keys: Map<Int, PlayerAction> = emptyMap(),
    val guideKeys: Map<Int, GuideAction> = emptyMap(),

    val cleanNames: Boolean = false,
    val prefixes: List<String> = emptyList(),
    val suffixes: List<String> = emptyList(),
    val groupPrefixes: List<String> = emptyList(),
    val groupSuffixes: List<String> = emptyList(),

    val lockSettings: Boolean = false,
    val hideNewGroups: Boolean = false,
    val reminderSwitches: Boolean = false,
) {
    fun action(b: RemoteButton) = remote[b] ?: b.usual
    fun guideAction(b: RemoteButton) = guideRemote[b] ?: b.guide
}

enum class StartOn(val label: String) { GUIDE("TV guide"), LAST_CHANNEL("Last channel") }
enum class FirstGroup(val label: String) { FAVORITES("Favorites"), ALL("All channels") }
enum class ThemeName(val label: String) { MIDNIGHT("Midnight"), GRAPHITE("Graphite"), NAVY("Navy"), BLACK("Black") }
enum class Accent(val label: String) { AMBER("Amber"), TEAL("Teal"), BLUE("Blue"), CORAL("Coral"), WHITE("White") }
enum class Size(val label: String) { SMALL("Small"), MEDIUM("Medium"), LARGE("Large") }
enum class ClockStyle(val label: String) { SYSTEM("Same as device"), TWELVE("12-hour"), TWENTY_FOUR("24-hour") }
enum class SortBy(val label: String) { PLAYLIST("Playlist order"), NAME("Name"), NUMBER("Channel number") }
enum class Picture(val label: String) { FIT("Fit"), ZOOM("Zoom to fill"), STRETCH("Stretch") }
enum class StreamFormat(val label: String) { AUTO("Automatic"), TS("MPEG-TS"), HLS("HLS") }

/** [repeats] is for actions worth doing again and again while a button is held. */
enum class PlayerAction(val label: String, val repeats: Boolean = false) {
    NONE("Nothing"), INFO("Info and controls"), MENU("Player menu"), CHANNELS("Channel list"), CHANNELS_SMALL("Channel list with a small picture"),
    GUIDE("TV guide"), NEXT_CHANNEL("Next channel"), PREVIOUS_CHANNEL("Previous channel"), LAST_CHANNEL("Previous channel you watched"),
    NEXT_INFO("Info about the next channel", true), PREVIOUS_INFO("Info about the previous channel", true),
    HISTORY("History"), DESCRIPTION("Program description"), PROGRAMS("Program list"), SEARCH("Search"), FAVORITE("Add or remove favorite"),
    PICTURE("Picture size"), AUDIO("Audio track"), SUBTITLES("Subtitles"), PAUSE("Pause and play"), LIVE("Return to live"),
    REWIND("Skip back", true), FORWARD("Skip forward", true), RECORD("Record"), MULTIVIEW("Multiview"), STOP("Stop playback"),
}

enum class GuideAction(val label: String) {
    NONE("Nothing"), WATCH("Watch the channel"), MENU("Menu"), GROUPS("Groups"), PAST("Past programs"),
    LATER("Next programs"), LATER_BY_DAY("Next programs, then by day"), NOW("Current programs"),
    ROW_UP("Previous row"), ROW_DOWN("Next row"), PAGE_UP("Page up"), PAGE_DOWN("Page down"),
    DESCRIPTION("Program description"), PROGRAMS("Program list"), FULL_SCREEN("Return to full screen"), SEARCH("Search"),
    FAVORITE("Add or remove favorite"), RECORD("Record"), MULTIVIEW("Multiview"),
}

/** Remote buttons whose job can be changed, with what they do in full screen and in the guide until then. */
enum class RemoteButton(val label: String, val usual: PlayerAction, val guide: GuideAction) {
    OK("OK", PlayerAction.INFO, GuideAction.WATCH), HOLD_OK("Hold OK", PlayerAction.MENU, GuideAction.MENU),
    LEFT("Left", PlayerAction.CHANNELS, GuideAction.GROUPS), HOLD_LEFT("Hold Left", PlayerAction.CHANNELS_SMALL, GuideAction.PAST),
    RIGHT("Right", PlayerAction.LAST_CHANNEL, GuideAction.LATER), HOLD_RIGHT("Hold Right", PlayerAction.DESCRIPTION, GuideAction.LATER_BY_DAY),
    UP("Up", PlayerAction.NEXT_CHANNEL, GuideAction.ROW_UP), HOLD_UP("Hold Up", PlayerAction.HISTORY, GuideAction.ROW_UP),
    DOWN("Down", PlayerAction.PREVIOUS_CHANNEL, GuideAction.ROW_DOWN), HOLD_DOWN("Hold Down", PlayerAction.SEARCH, GuideAction.ROW_DOWN),
    CHANNEL_UP("Channel +", PlayerAction.NEXT_INFO, GuideAction.PAGE_UP), CHANNEL_DOWN("Channel \u2212", PlayerAction.PREVIOUS_INFO, GuideAction.PAGE_DOWN),
    PLAY("Play/Pause", PlayerAction.PAUSE, GuideAction.DESCRIPTION), HOLD_PLAY("Hold Play/Pause", PlayerAction.LIVE, GuideAction.DESCRIPTION),
    REWIND("Rewind", PlayerAction.REWIND, GuideAction.PAGE_UP), FORWARD("Fast forward", PlayerAction.FORWARD, GuideAction.PAGE_DOWN),
    HOLD_BACK("Hold Back", PlayerAction.STOP, GuideAction.FULL_SCREEN), MENU("Menu", PlayerAction.MENU, GuideAction.MENU),
}

data class Reminder(val channelKey: String = "", val channelName: String = "", val title: String = "", val start: Long = 0)

object Lineup {
    /** Applies the person's names, hidden items and order. Keys never change, so favorites keep working. */
    fun build(
        channels: List<Channel>, hiddenGroups: Set<String>, hiddenChannels: Set<String>, sort: SortBy,
    ): List<Channel> {
        val kept = if (hiddenGroups.isEmpty() && hiddenChannels.isEmpty()) channels
        else channels.filter { it.key !in hiddenChannels && Groups.key(it) !in hiddenGroups }
        return when (sort) {
            SortBy.PLAYLIST -> kept
            SortBy.NAME -> kept.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            SortBy.NUMBER -> kept.sortedBy { it.number }
        }
    }

    /**
     * Applies orders people chose, by group key. A group's channels swap places among themselves,
     * so other groups don't move. New channels keep their place at the end of the group.
     */
    fun arrange(channels: List<Channel>, orders: Map<String, List<String>>): List<Channel> {
        if (orders.isEmpty()) return channels
        val sorted = channels.groupBy { Groups.key(it) }.filterKeys { it in orders }.mapValues { (g, list) -> ordered(list, orders.getValue(g)).iterator() }
        return channels.map { c -> sorted[Groups.key(c)]?.next() ?: c }
    }

    fun ordered(channels: List<Channel>, order: List<String>): List<Channel> = ordered(channels, order) { it.key }

    /** [all] with the ones named in [order] first. The rest keep their places after those. */
    fun <T> ordered(all: List<T>, order: List<String>, name: (T) -> String): List<T> {
        if (order.isEmpty()) return all
        val at = HashMap<String, Int>()
        order.forEachIndexed { i, k -> at[k] = i }
        return all.sortedBy { at[name(it)] ?: Int.MAX_VALUE }
    }

    /** [keys] with [key] moved to position [to]. */
    fun move(keys: List<String>, key: String, to: Int): List<String> {
        if (key !in keys) return keys
        val rest = keys - key
        return rest.toMutableList().apply { add(to.coerceIn(0, rest.size), key) }
    }

    /** Moves [key] among [visible], leaving whatever else is in [all] where it was. */
    fun moveAmong(all: List<String>, visible: List<String>, key: String, to: Int): List<String> {
        val moved = move(visible, key, to).iterator()
        val some = visible.toSet()
        return all.map { if (it in some) moved.next() else it }
    }

    fun rename(channels: List<Channel>, names: Map<String, String>) =
        if (names.isEmpty()) channels else channels.map { c -> names[c.key]?.let { c.copy(name = it) } ?: c }

    /** Groups that weren't there last time. Empty on the first load, when everything is new. */
    fun newGroups(current: Set<String>, known: Set<String>, sourceId: String): Set<String> =
        if (known.none { it.startsWith("$sourceId|") }) emptySet() else current - known
}

object FrameRate {
    /** The display rate that shows [fps] most evenly: an exact multiple, and the lowest one. Null if none fits. */
    fun best(fps: Float, rates: List<Float>): Float? {
        if (fps < 10f) return null
        fun off(r: Float) = Math.round(r / fps).let { times -> if (times < 1) 1f else Math.abs(r - fps * times) / times }
        // Compare to a hundredth, so rounding in the reported rates doesn't outweigh picking the lower one.
        return rates.filter { off(it) < 0.05f }.minWithOrNull(compareBy({ Math.round(off(it) * 100) }, { it }))
    }
}
