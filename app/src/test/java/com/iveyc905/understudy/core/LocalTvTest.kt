package com.iveyc905.understudy.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uses the real files that ship in the app. */
class LocalTvTest {
    private val dir = listOf("src/main/assets/local", "app/src/main/assets/local").map(::File).first { it.exists() }
    private val tv = LocalTv(File(dir, "zips.bin").readBytes(), File(dir, "stations.tsv").readText())

    private fun near(zip: String, vararg names: String): LocalChannels =
        tv.match(tv.area(zip)!!, names.map { Channel(key = it, name = it.substringAfter('~'), category = it.substringBefore('~', "")) })
    private fun List<Channel>.names() = map { it.name }

    @Test fun findsTheArea() {
        fun place(zip: String) = tv.area(zip)!!.let { "${it.city}, ${it.state}" }
        assertEquals("Chicago, IL", place("60601"))
        assertEquals("New York, NY", place("10001"))
        assertEquals("Washington, DC", place("20001"))
        assertEquals("Seattle, WA", place("98101"))
        assertEquals("Boston, MA", place("02108"))
        assertNotNull("A ZIP code for one building", tv.area("10118"))
        for (bad in listOf("", "123", "00000", "abcde", "606011")) assertNull(bad, tv.area(bad))
    }

    @Test fun everywhereHasTheMainNetworks() {
        for (zip in listOf("60601", "59301", "79830", "04619", "83001", "33040", "57701", "96813")) {
            val on = tv.area(zip)!!.stations.flatMap { it.networks }
            for (n in listOf("ABC", "CBS", "NBC", "Fox", "PBS")) assertTrue("$n near $zip", n in on)
        }
    }

    @Test fun localStations() {
        val c = near(
            "60601", "US: Grit", "US: CBS 2 Chicago WBBM HD", "ABC7 Chicago", "US| NBC (WMAQ-TV) FHD", "WGNTV", "US: ABC 7 New York WABC", "FOX 5 Atlanta", "PBS HD", "US | FOX 32 CHICAGO IL",
            "Chicago Fire 24/7", "UK: ABC Chicago", "Wild West", "CNN",
        )
        assertEquals(listOf("ABC7 Chicago", "US: CBS 2 Chicago WBBM HD", "US| NBC (WMAQ-TV) FHD", "US | FOX 32 CHICAGO IL", "PBS HD", "WGNTV", "US: Grit"), c.local.names())
        assertEquals(listOf("CNN"), c.cable.names())
    }

    @Test fun sameCityInAnotherState() {
        val names = arrayOf("FOX PORTLAND OR", "ABC Portland ME", "CBS 13 Portland, Maine WGME", "NBC 8 Portland KGW")
        assertEquals(listOf("ABC Portland ME", "CBS 13 Portland, Maine WGME"), near("04101", *names).local.names())
        assertEquals(setOf("NBC 8 Portland KGW", "FOX PORTLAND OR"), near("97201", *names).local.names().toSet())
    }

    @Test fun callSignsThatAreWords() {
        assertEquals(listOf("NBC WAVE 3 Louisville"), near("40202", "NBC WAVE 3 Louisville", "Heat Wave", "Wave Music").local.names())
        assertEquals(emptyList<String>(), near("79602", "How the West Was Won", "Who Wants To Be a Millionaire").local.names())
    }

    @Test fun cable() {
        val c = near(
            "60601", "US: HGTV FHD", "USA Network HD", "US ESPN 2 HD", "ESPN", "E! Entertainment", "A&E (East)", "The History Channel", "ESPN ᴴᴰ", "ESPN 4 Brasil", "UK: Discovery HD", "UK | Kids~Cartoon Network", "HBO", "CA: CNN",
            "Marquee Sports Network", "YES Network", "FanDuel Sports Network Detroit",
        )
        assertEquals(
            listOf("ESPN", "ESPN ᴴᴰ", "US ESPN 2 HD", "USA Network HD", "A&E (East)", "E! Entertainment", "US: HGTV FHD", "The History Channel", "Marquee Sports Network"), c.cable.names(),
        )
        assertEquals(emptyList<String>(), c.local.names())
        assertEquals(listOf("YES Network"), near("10001", "YES Network", "Marquee Sports Network").cable.names())
    }

    @Test fun quickEnoughForBigPlaylists() {
        val area = tv.area("60601")!!
        val many = (1..40_000).map { Channel(key = "$it", name = "US: Some Channel $it HD", category = "US | Sports") }
        tv.match(area, many.take(2_000))
        val t = System.nanoTime()
        tv.match(area, many)
        val ms = (System.nanoTime() - t) / 1_000_000
        println("40,000 channels in $ms ms")
        assertTrue("$ms ms", ms < 5_000)
    }
}
