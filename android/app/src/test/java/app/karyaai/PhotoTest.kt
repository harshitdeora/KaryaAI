package app.karyaai

import app.karyaai.phone.Photo
import app.karyaai.phone.PhotoFinder
import app.karyaai.phone.PhotoQuery
import app.karyaai.phone.Tokenizer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

class PhotoTest {
    private fun day(text: String) = LocalDate.parse(text)

    /** The wanted numbers come from the model's original tokenizer. */
    @Test fun `words are cut the way the model learned them`() {
        val tokenizer = Tokenizer.fromJson(File("../photo-model/tokenizer.json").readText())
        val known = mapOf(
            "temple" to listOf(7282),
            "Birthday cake, with candles!" to listOf(2853, 3097, 275, 13134),
            "electricity bill (BSES)" to listOf(4437, 2512, 262, 402, 264, 288, 264),
            "xylophone  2026" to listOf(262, 497, 322, 389, 298, 7742, 705, 4234),
            "दाल" to listOf(262, 2),
        )
        for ((text, wanted) in known) {
            val all = (listOf(262, 266, 1304, 267) + wanted).map { it.toLong() }
            assertArrayEquals(text, (all + List(64 - all.size) { 1L }).toLongArray(), tokenizer.ids("a photo of $text", 64))
        }
        assertEquals(64, tokenizer.ids("temple ".repeat(100), 64).size)
    }

    @Test fun `dates narrow the search`() {
        val yesterday = PhotoQuery.of("any", "2026-12-24", "2026-12-24")
        assertEquals("", yesterday.about)
        assertTrue(yesterday.covers(day("2026-12-24")))
        assertFalse(yesterday.covers(day("2026-12-25")) || yesterday.covers(day("2026-12-23")))
        assertEquals(PhotoQuery("temple"), PhotoQuery.of("temple", "any", ""))
        assertEquals(PhotoQuery("", day("2026-12-20"), day("2026-12-20")), PhotoQuery.of("latest", "sunday", "Sunday", today = day("2026-12-25")))
        assertEquals(PhotoQuery("temple", day("2026-09-01"), day("2026-09-30")), PhotoQuery.of("temple", "2026-09-30", "2026-09-01"))
    }

    @Test fun `the first photo of a day comes first, and photos taken come before pictures saved`() {
        val (morning, noon, screenshot) = listOf(Photo(1, 100), Photo(2, 200), Photo(3, 50, fromCamera = false))
        val all = listOf(noon, morning, screenshot)
        val day = day("2026-12-23")
        assertEquals(listOf(morning, noon, screenshot), PhotoQuery("", day, day, oldestFirst = true).inOrder(all))
        assertEquals(listOf(noon, morning, screenshot), PhotoQuery("", day, day).inOrder(all))
        assertEquals(listOf(noon, morning), PhotoQuery("").inOrder(all))
        assertEquals(listOf(screenshot), PhotoQuery("").inOrder(listOf(screenshot)))
        assertTrue(PhotoQuery.of("any", "2026-12-23", "2026-12-23", "oldest").oldestFirst)
    }

    @Test fun `only photos that fit are shown, best first`() {
        assertEquals(listOf("b", "a"), PhotoFinder.best(mapOf("a" to 0.08, "b" to 0.12, "c" to 0.06)))
        assertEquals(emptyList<String>(), PhotoFinder.best(mapOf("a" to 0.04, "b" to 0.01)))
        assertEquals(emptyList<String>(), PhotoFinder.best(emptyMap<String, Double>()))
    }
}
