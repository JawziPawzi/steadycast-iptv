package app.steadycast.player.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShowcaseTest {
    private val now = 1_790_000_000_000L // September 2026
    private val day = 86_400_000L
    private fun film(title: String, group: String = "Drama", rating: Float = 6f, daysAgo: Int = 400, genre: String = "") =
        FilmItem("s|movie|${title.lowercase()}|$group", "s", FilmKind.MOVIE, title, title, group, "p", rating, now - daysAgo * day, genre = genre)
    private fun rows(all: List<FilmItem>, seen: Map<String, Progress> = emptyMap(), language: String = "en") =
        Showcase.rows(all, seen, emptySet(), language, now).associate { r -> r.title to r.items.map { it.title } }

    @Test fun yearsAndLanguages() {
        assertEquals(2021, Showcase.year(film("The Long Platform (2021)")))
        assertEquals(1999, Showcase.year(film("Harbor - 1999")))
        assertEquals(0, Showcase.year(film("Blade 2049"))); assertEquals(0, Showcase.year(film("1917")))
        assertEquals("fr", Showcase.language("FR| ACTION")); assertEquals("en", Showcase.language("[UK] Drama")); assertEquals("ar", Showcase.language("Arabic Movies"))
        assertNull(Showcase.language("Action")); assertNull(Showcase.language("Based on a true story")); assertNull(Showcase.language("4K | Movies")); assertNull(Showcase.language("No Time to Waste"))
        assertTrue(Showcase.adult("XXX | Movies")); assertTrue(Showcase.adult("For Adults")); assertTrue(Showcase.adult("18+ VOD")); assertFalse(Showcase.adult("Adulthood Comedies"))
    }

    @Test fun putsRelevantTitlesFirst() {
        val all = listOf(film("Aardvark", rating = 3f), film("Abacus", rating = 10f)) + (1..30).map { film("Filler $it", rating = 5f) } +
            listOf(film("Great (1994)", rating = 8.9f), film("Good (1990)", rating = 8f), film("Fine (2001)", rating = 7.5f)) +
            listOf(film("Now (2026)", rating = 7f), film("Lately (2026)", rating = 6f), film("Last Year (2025)")) + film("Just In", daysAgo = 1)
        val r = rows(all)
        assertEquals(listOf("Now (2026)", "Lately (2026)", "Last Year (2025)"), r["New releases"])
        assertEquals("A perfect 10 is usually two votes", listOf("Great (1994)", "Good (1990)", "Fine (2001)", "Now (2026)"), r["Highly rated"])
        assertEquals("Just In", r.getValue("Recently added").first())
        assertEquals(listOf("Now (2026)", "Great (1994)"), r.getValue("Drama").take(2))
        assertEquals(24, r.getValue("Drama").size)
        assertFalse("Nothing was watched yet", r.keys.any { it.startsWith("Because") || it == "Continue watching" })
        assertEquals("The same all day", r, rows(all))
    }

    @Test fun learnsFromWhatWasWatched() {
        val watched = film("Winter Cup", "Sports")
        val all = listOf(watched, film("Winter Cup 2", "Sequels", 4f), film("Racing", "Sports", 8f), film("Rowing", "Sports", 5f), film("Elsewhere", "Drama", 9f), film("Dull", "Drama"), film("Plain", "Drama"))
        val seen = mapOf(watched.key to Progress(600_000, 6_000_000, now))
        val made = Showcase.rows(all, seen, setOf(all[4].key), "en", now)
        val r = made.associate { x -> x.title to x.items.map { it.title } }
        assertEquals(listOf("Winter Cup"), r["Continue watching"])
        assertEquals(listOf("Winter Cup 2", "Racing", "Rowing"), r["Because you watched Winter Cup"])
        assertEquals(listOf("Elsewhere"), r["Your favorites"])
        assertEquals("Sports", made.first { it.group != null }.title)
        assertEquals(made.size, made.map { it.id }.toSet().size)
    }

    @Test fun leavesOutOtherLanguagesAdultsAndCopies() {
        val all = (1..4).flatMap { listOf(film("English $it", "EN| Action"), film("French $it", "FR| Action"), film("Blue $it", "XXX")) } + film("EN - English 1 4K", "EN| Action", 9f) + film("Any", "Kids")
        assertEquals(setOf("EN| Action", "Kids"), rows(all).keys.filter { '|' in it || it == "Kids" || it == "XXX" }.toSet())
        assertTrue(rows(all).values.flatten().none { it.startsWith("French") || it.startsWith("Blue") })
        assertEquals("The better copy stays", 4, rows(all).getValue("EN| Action").size)
        assertTrue("FR| Action" in rows(all, language = "fr"))
        val french = all.first { it.title == "French 1" }
        assertTrue("They watch it, so show it", "FR| Action" in rows(all, mapOf(french.key to Progress(1, 2, now))))
        assertTrue("Something beats nothing", rows(all.filter { it.category == "FR| Action" }).isNotEmpty())
        assertTrue(rows(emptyList()).isEmpty())
    }
}
