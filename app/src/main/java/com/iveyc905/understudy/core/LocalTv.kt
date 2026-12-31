package com.iveyc905.understudy.core

import java.text.Normalizer
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/** A broadcast station. [networks] includes the ones on its extra channels, such as 7.2. */
data class Station(val call: String, val city: String, val state: String, val lat: Double, val lon: Double, val networks: List<String>)

/** What's on the air around a ZIP code, nearest first. */
data class TvArea(val zip: String, val city: String, val state: String, val stations: List<Station>)

data class LocalChannels(val local: List<Channel>, val cable: List<Channel>)

/**
 * Finds the channels in someone's list that they'd also get with an antenna or basic cable at a US
 * ZIP code. Works from files in the app, made by tools/make_local_tv.py, so nothing is looked up online.
 *
 * Playlists don't say which station a channel is, so it goes by name: a call sign ("WLS"), a network
 * and a nearby city ("ABC 7 Chicago"), or just a network ("Grit"). Exact cable lineups aren't public,
 * so [cable] is what nearly every US system carries, plus the area's sports networks.
 */
class LocalTv(private val zips: ByteArray, stations: String) {
    private val all = stations.lineSequence().filter { it.isNotBlank() }.map { line ->
        val f = line.split('\t')
        Station(f[0], f[1], f[2], f[3].toDouble(), f[4].toDouble(), f[5].split('|').filter { it.isNotEmpty() })
    }.toList()
    private val calls = all.mapTo(HashSet()) { it.call }

    /** Null if there's no such ZIP code. */
    fun area(zip: String): TvArea? {
        val (lat, lon) = locate(zip) ?: return null
        val byDistance = all.map { it to miles(lat, lon, it.lat, it.lon) }.sortedBy { it.second }
        val near = byDistance.filter { it.second <= NEAR }.map { it.first }.toMutableList()
        // Far from a city, cable carries the closest station of each main network.
        for (n in MAIN) if (near.none { n in it.networks }) byDistance.firstOrNull { n in it.first.networks && it.second <= FAR }?.let { near += it.first }
        // The city whose stations carry the most main networks. Of equals, the closest.
        val home = near.groupBy { it.city to it.state }.maxByOrNull { (_, s) -> s.flatMap { it.networks }.toSet().count { it in MAIN } }?.key
        return TvArea(zip, home?.first.orEmpty(), home?.second.orEmpty(), near)
    }

    fun match(area: TvArea, channels: List<Channel>): LocalChannels {
        val near = area.stations.associate { s -> s.call to (s.networks.minOfOrNull { rank(it) } ?: OTHER) }
        val states = area.stations.mapTo(HashSet()) { it.state }
        // Each network on the air here, under every name playlists use for it.
        val networks = LinkedHashMap<String, Int>()
        for (s in area.stations) for (n in s.networks) for (a in aliases(n)) networks.getOrPut(a) { rank(n) }
        val bare = networks.entries.associate { key(it.key) to it.value }
        val cities = area.stations.flatMap { s -> cityNames(s.city).map { it to s.state } }.groupBy({ it.first }, { it.second })
        val cable = CABLE.withIndex().flatMap { (i, names) -> names.split('|').map { key(it) to i } }.toMap()
        val sports = SPORTS.filter { (_, where) -> where.split(' ').any { it in states } }.flatMap { it.first.split('|') }.associate { key(it) to CABLE.size }

        val local = ArrayList<Pair<Int, Channel>>()
        val wired = ArrayList<Pair<Int, Channel>>()
        for (c in channels) {
            val words = words(c.name)
            if (words.isEmpty()) continue
            val prefix = PREFIX.find(c.name.uppercase(Locale.ROOT))?.groupValues?.get(1) ?: PREFIX.find(c.category.uppercase(Locale.ROOT))?.groupValues?.get(1)
            val abroad = prefix != null && prefix in ABROAD
            if (abroad && prefix !in STATES) continue
            val text = words.joinToString(" ", " ", " ")
            val network = networks.entries.filter { " ${it.key} " in text }.minByOrNull { it.value }?.value
            val inCity = network != null && cities.any { (city, where) -> cityFits(words, text, city, where, prefix) }
            val named = words.mapNotNull { callSign(it) }.filter { it !in WORDS || network != null }
            val k = key(words)
            when {
                named.isNotEmpty() -> named.firstNotNullOfOrNull { near[it] }?.let { local += (network ?: it) to c }
                inCity -> local += network!! to c
                abroad -> {}
                k in cable -> wired += cable.getValue(k) to c
                k in sports -> wired += sports.getValue(k) to c
                k in bare -> local += bare.getValue(k) to c
            }
        }
        return LocalChannels(local.sortedBy { it.first }.map { it.second }, wired.sortedBy { it.first }.map { it.second })
    }

    /** Whether the name puts the channel in [city], and not in a city of the same name in another state. */
    private fun cityFits(words: List<String>, text: String, city: String, where: List<String>, prefix: String?): Boolean {
        val at = text.indexOf(" $city ")
        if (at < 0) return false
        if (prefix != null && prefix in STATES && prefix !in ABROAD && prefix !in where) return false
        val next = words.getOrNull(text.substring(0, at + 1).count { it == ' ' } - 1 + city.count { it == ' ' } + 1)
        return next !in STATES || next in where
    }

    /** The call sign in "WLS", "WLSTV", "WLSDT2" or "KXYZHD". */
    private fun callSign(word: String): String? {
        if (word.length < 3 || (word[0] != 'K' && word[0] != 'W')) return null
        if (word in calls) return word
        return SUFFIX.replace(word, "").takeIf { it != word && it in calls }
    }

    private fun locate(zip: String): Pair<Double, Double>? {
        val want = zip.toIntOrNull()?.takeIf { zip.length == 5 } ?: return null
        var low = 0
        var high = zips.size / RECORD - 1
        while (low <= high) {
            val mid = (low + high) / 2
            val z = zipAt(mid)
            if (z == want) return place(mid)
            if (z < want) low = mid + 1 else high = mid - 1
        }
        // PO boxes and big buildings have ZIP codes with no area. Their neighbors share the first three digits.
        val i = listOf(high, low).filter { it in 0 until zips.size / RECORD && zipAt(it) / 100 == want / 100 }.minByOrNull { abs(zipAt(it) - want) } ?: return null
        return place(i)
    }

    private fun byte(i: Int) = zips[i].toInt() and 0xff
    private fun zipAt(n: Int) = (n * RECORD).let { (byte(it) shl 16) or (byte(it + 1) shl 8) or byte(it + 2) }
    private fun hundredths(i: Int) = ((byte(i) shl 8) or byte(i + 1)).toShort() / 100.0
    private fun place(n: Int) = hundredths(n * RECORD + 3) to hundredths(n * RECORD + 5)

    companion object {
        private const val RECORD = 7
        /** About how far a big station reaches, in miles. */
        private const val NEAR = 60.0
        private const val FAR = 200.0
        private const val OTHER = 50
        private val MAIN = listOf("ABC", "CBS", "NBC", "Fox", "PBS")

        private fun miles(lat1: Double, lon1: Double, lat2: Double, lon2: Double) =
            hypot(lat1 - lat2, (lon1 - lon2) * cos((lat1 + lat2) / 2 * PI / 180)) * 69.0

        private fun rank(network: String) = when (network) {
            in MAIN -> MAIN.indexOf(network)
            "The CW", "The CW Plus" -> 5
            "MNT" -> 6
            "Telemundo" -> 7
            "Univision" -> 8
            "ION TV" -> 9
            else -> 20
        }

        private fun aliases(network: String): List<String> = when (network) {
            "The CW", "The CW Plus" -> listOf("CW")
            "MNT" -> listOf("MNT", "MY", "MY NETWORK TV", "MYNETWORKTV", "MYTV")
            "ION TV" -> listOf("ION", "ION TELEVISION")
            "PBS Kids 24/7", "PBS Kids" -> listOf("PBS KIDS")
            "Heroes & Icons" -> listOf("HEROES ICONS", "H I")
            "Great Entertainment Television" -> listOf("GREAT TV", "GET TV", "GETTV", "GREAT ENTERTAINMENT TELEVISION")
            "Daystar TV" -> listOf("DAYSTAR")
            else -> listOf(words(network).joinToString(" "))
        }

        private fun cityNames(city: String): List<String> = words(city).joinToString(" ").let {
            when (it) {
                "NEW YORK" -> listOf(it, "NYC")
                "WASHINGTON" -> listOf(it, "DC")
                "SAN FRANCISCO" -> listOf(it, "BAY AREA")
                "PHILADELPHIA" -> listOf(it, "PHILLY")
                "DALLAS" -> listOf(it, "DFW")
                else -> listOf(it)
            }
        }

        private val MARKS = Regex("\\p{M}+")
        private val SPLIT = Regex("[^A-Z0-9]+")
        private val FEED = Regex("\\((E|W|EAST|WEST|EASTERN|PACIFIC)\\)")
        /** "ABC7" is the same as "ABC 7". */
        private val GLUED = Regex("^(ABC|CBS|NBC|FOX|CW|PBS|MY|ION|TELEMUNDO|UNIVISION)(\\d{1,2})$")

        private fun words(name: String): List<String> =
            MARKS.replace(Normalizer.normalize(name, Normalizer.Form.NFKD), "").uppercase(Locale.ROOT).replace(FEED, " ").split(SPLIT).filter { it.isNotEmpty() }
                .flatMap { w -> GLUED.find(w)?.let { listOf(it.groupValues[1], it.groupValues[2]) } ?: listOf(w) }
                .map { when (it) { "SAINT" -> "ST"; "FORT" -> "FT"; else -> it } }

        /** What's left of a name without picture quality and the like, so "US: ESPN 2 FHD" is "ESPN2". */
        private fun key(words: List<String>): String {
            val rest = words.filter { it !in NOISE }.ifEmpty { words }
            return rest.filter { it != "US" && it != "USA" }.ifEmpty { rest.takeLast(1) }.joinToString("")
        }

        private fun key(name: String) = key(words(name))

        private val NOISE = "HD FHD UHD QHD SD 4K 8K HEVC H264 H265 HDR RAW VIP LQ HQ 1080P 1080I 1080 720P 720 480P 60FPS 50FPS FPS BACKUP ALT EAST WEST THE CHANNEL NETWORK".split(' ').toSet()
        private val SUFFIX = Regex("(TV|DT|LD|CD|LP|HD)\\d?$")
        /** Call signs that are also words, so they need a network beside them. */
        private val WORDS = "KEEN KIDS KIN KING KISS KNOW KODE KONG WAND WANE WANT WARM WAR WAVE WAVY WEAR WEEK WELL WEST WHIZ WHO WILD WILL WIND WINK WIRE WIS WISE WISH WOLF WOOD WORD WORK WORLD".split(' ').toSet()
        private val PREFIX = Regex("^[^A-Z0-9]*([A-Z]{2,5})\\s*[:|\\-\\u2013\\u2022\\u2502\\u2503\\u258E\\]]")
        private val STATES = "AL AK AZ AR CA CO CT DE DC FL GA HI ID IL IN IA KS KY LA ME MD MA MI MN MS MO MT NE NV NH NJ NM NY NC ND OH OK OR PA RI SC SD TN TX UT VT VA WA WV WI WY PR".split(' ').toSet()
        private val ABROAD = ("UK GB IE CA AU NZ IN PK BD DE AT CH FR BE NL ES PT BR MX AR CO CL PE IT GR TR PL RO HU CZ SK BG RS HR SI BA MK AL SE NO DK FI IS RU UA IL IR IQ SA AE EG MA DZ TN " +
            "ZA NG KE GH PH VN TH ID MY CN HK TW JP KR LAT LATAM AFR ARA AF EXYU CAN GER FRA ITA ESP POR IND PAK").split(' ').toSet()

        /** In the order they're shown. Names for the same channel are split with a bar. */
        private val CABLE = """
            ESPN;ESPN 2;ESPNU;ESPNews|ESPN News;ESPN Deportes;SEC Network;ACC Network;Big Ten Network|BTN;FS1|Fox Sports 1;FS2|Fox Sports 2;CBS Sports Network|CBSSN;NBC Sports Network|NBCSN;NFL Network;NFL RedZone|RedZone;
            MLB Network;NBA TV;NHL Network;Golf Channel;Tennis Channel;Outdoor Channel;Sportsman Channel;Fox Deportes;TUDN;
            CNN;Fox News|Fox News Channel;MS NOW|MSNOW|MSNBC;CNBC;Fox Business|Fox Business Network;HLN|Headline News;NewsNation|News Nation;Newsmax|Newsmax TV;Bloomberg|Bloomberg TV|Bloomberg Television;BBC News|BBC World News;
            C-SPAN;C-SPAN 2;C-SPAN 3;Weather Channel;
            TNT;TBS;truTV;USA Network;FX;FXX;FXM|FX Movie Channel;AMC;A&E;Bravo;E!|E Entertainment;Syfy;Paramount Network;Comedy Central;Freeform;BBC America;IFC;SundanceTV|Sundance;WE tv;Lifetime;LMN|Lifetime Movies|Lifetime Movie Network;
            Hallmark|Hallmark Channel;Hallmark Mystery|Hallmark Movies & Mysteries;Hallmark Family|Hallmark Drama;Oxygen;TV Land;Pop|Pop TV;TCM|Turner Classic Movies;BET;BET Her;TV One;OWN|Oprah Winfrey Network;INSP;UPtv|UP;Reelz;Ovation;AXS TV;GSN|Game Show Network;
            Discovery;TLC;HGTV;Food Network;Cooking Channel;Magnolia Network;Travel Channel;Animal Planet;Investigation Discovery|ID;Science Channel;American Heroes Channel|AHC;Destination America;Discovery Life;MotorTrend|Motor Trend;
            History;History 2|H2;FYI;Vice|Vice TV|Viceland;National Geographic|Nat Geo;Nat Geo Wild|National Geographic Wild;Smithsonian Channel;RFD-TV;Cowboy Channel;
            Disney Channel;Disney Junior|Disney Jr;Disney XD;Nickelodeon|Nick;Nick Jr|Nick Junior;Nicktoons;TeenNick;Cartoon Network;Boomerang;Universal Kids;
            MTV;MTV2;VH1;CMT;Fuse;EWTN;Galavision;Universo;QVC;HSN
        """.split(';').map { it.trim() }.filter { it.isNotEmpty() }

        private val SPORTS = listOf(
            "YES|YES Network" to "NY NJ CT", "MSG|MSG 2|MSG Sportsnet|SNY|SportsNet New York" to "NY NJ CT", "NESN|NESN Plus|NBC Sports Boston" to "MA ME NH VT RI CT",
            "NBC Sports Philadelphia" to "PA NJ DE", "MASN|MASN 2" to "MD DC VA", "Monumental Sports|Monumental" to "DC MD VA", "SportsNet Pittsburgh" to "PA WV",
            "Marquee Sports|Chicago Sports|CHSN" to "IL IN IA", "NBC Sports Bay Area|NBC Sports California" to "CA NV", "Spectrum SportsNet|Spectrum SportsNet LA" to "CA NV HI",
            "Space City Home" to "TX", "Altitude|Altitude Sports" to "CO UT WY", "ROOT Sports|ROOT Sports Northwest" to "WA OR ID MT AK",
        ) + listOf(
            "Detroit" to "MI", "Ohio" to "OH", "Great Lakes" to "OH", "Midwest" to "MO IL", "Kansas City" to "KS MO", "North" to "MN ND SD", "Wisconsin" to "WI", "Florida" to "FL", "Sun" to "FL",
            "South" to "GA TN MS AL", "Southeast" to "GA SC NC", "Southwest" to "TX", "Oklahoma" to "OK", "Indiana" to "IN", "SoCal" to "CA", "West" to "CA",
        ).map { (where, states) -> "FanDuel Sports $where|FanDuel Sports Network $where|Bally Sports $where" to states }
    }
}
