package app.karyaai

import app.karyaai.care.CareRules
import app.karyaai.care.Day
import app.karyaai.care.Limit
import app.karyaai.care.MINUTE
import app.karyaai.care.Nudge
import app.karyaai.care.Opening
import app.karyaai.care.Opening.Kind
import app.karyaai.care.Plan
import app.karyaai.care.Use
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CareTest {
    private val now = 1_000 * MINUTE
    private val noon = 12 * 60
    private val insta = Limit("insta", "Instagram", 30)
    private fun use(front: String? = "insta", minutes: Int = 0, sitting: Int = 0) = Use(mapOf("insta" to minutes * MINUTE), front, sitting * MINUTE)
    private fun due(plan: Plan, day: Day = Day(), minute: Int = noon, use: Use? = null) = CareRules.due(plan, day, now, minute, use)

    @Test fun `nothing is said until it is turned on`() = assertNull(due(Plan(), use = use(minutes = 500, sitting = 500)))

    @Test fun `water comes after its time, and only in the day`() {
        val plan = Plan(water = true, waterEvery = 60)
        assertEquals(Nudge.Water, due(plan, Day(lastWater = now - 60 * MINUTE)))
        assertNull(due(plan, Day(lastWater = now - 59 * MINUTE)))
        assertNull(due(plan, minute = 23 * 60))
        assertNull(due(plan, minute = 6 * 60))
    }

    @Test fun `the next water reminder waits for the morning`() {
        val plan = Plan(water = true, waterEvery = 60)
        assertEquals(20 * MINUTE, CareRules.untilWater(plan, Day(lastWater = now - 40 * MINUTE), now, noon))
        assertEquals(10 * 60 * MINUTE + 30 * MINUTE, CareRules.untilWater(plan, Day(lastWater = now), now, 21 * 60 + 30))
        assertEquals(2 * 60 * MINUTE, CareRules.untilWater(plan, Day(), now, 6 * 60))
    }

    @Test fun `a limit speaks up once, then again after ten more minutes`() {
        val plan = Plan(limits = listOf(insta))
        assertNull(due(plan, use = use(minutes = 29)))
        assertEquals(Nudge.TimeUp(insta, 30), due(plan, use = use(minutes = 30)))
        assertNull(due(plan, Day(told = mapOf("insta" to 30)), use = use(minutes = 39)))
        assertEquals(Nudge.TimeUp(insta, 40), due(plan, Day(told = mapOf("insta" to 30)), use = use(minutes = 40)))
        assertNull(due(plan, use = use(front = "maps", minutes = 90)))
        assertNull(due(plan, use = use(front = null, minutes = 90)))
    }

    @Test fun `a break is for someone who has not rested`() {
        val plan = Plan(breaks = true, breakAfter = 45)
        assertNull(due(plan, use = use(sitting = 44)))
        assertEquals(Nudge.Break(50), due(plan, use = use(sitting = 50)))
        assertNull(due(plan, Day(lastBreak = now - 20 * MINUTE), use = use(sitting = 65)))
    }

    @Test fun `night lasts until five, whenever it starts`() {
        assertTrue(CareRules.isNight(23 * 60, 22 * 60 + 30))
        assertTrue(CareRules.isNight(2 * 60, 22 * 60 + 30))
        assertFalse(CareRules.isNight(5 * 60, 22 * 60 + 30))
        assertFalse(CareRules.isNight(22 * 60, 22 * 60 + 30))
        assertTrue(CareRules.isNight(60, 30))
        assertFalse(CareRules.isNight(23 * 60, 30))
    }

    @Test fun `at night only sleep is mentioned, and not if the phone is lying there`() {
        val plan = Plan(sleep = true, water = true, breaks = true)
        assertEquals(Nudge.Sleep, due(plan, minute = 23 * 60, use = use(sitting = 90)))
        assertNull(due(plan, Day(lastSleep = now - 10 * MINUTE), minute = 23 * 60, use = use(sitting = 90)))
        assertNull(due(plan, minute = 23 * 60, use = use(front = null)))
    }

    @Test fun `counts start again each day`() {
        val old = Day("2026-12-27", glasses = 5, lastWater = 7, told = mapOf("insta" to 30))
        assertEquals(old, old.on("2026-12-27"))
        assertEquals(Day("2026-12-28", lastWater = 7), old.on("2026-12-28"))
    }

    private fun e(minute: Int, app: String, kind: Kind, screen: String = "main") = Opening(minute * MINUTE, app, screen, kind)

    @Test fun `time in each app is added up`() {
        val use = CareRules.tally(
            listOf(
                e(0, "insta", Kind.Opened), e(10, "insta", Kind.Opened, "reels"), e(10, "insta", Kind.Closed), e(20, "insta", Kind.Closed, "reels"),
                e(20, "maps", Kind.Opened), e(25, "", Kind.PhoneOff), e(40, "insta", Kind.Opened),
            ), 0, 45 * MINUTE,
        )
        assertEquals(mapOf("insta" to 25 * MINUTE, "maps" to 5 * MINUTE), use.spent)
        assertEquals("insta", use.front)
        assertEquals(5 * MINUTE, use.sitting) // fifteen minutes away was a rest
    }

    @Test fun `a short look away is no rest, and only today counts`() {
        val use = CareRules.tally(listOf(e(0, "a", Kind.Opened), e(30, "a", Kind.Closed), e(32, "b", Kind.Opened)), 20 * MINUTE, 60 * MINUTE)
        assertEquals(60 * MINUTE, use.sitting)
        assertEquals(10 * MINUTE, use.spent["a"])
        val away = CareRules.tally(listOf(e(0, "a", Kind.Opened), e(30, "a", Kind.Closed)), 0, 60 * MINUTE)
        assertNull(away.front)
        assertEquals(0L, away.sitting)
    }
}

class KeptReplyTest {
    @Test fun `what the phone says about the user's day is not sent on later`() {
        val chat = Conversation()
        chat.said("aaj kitna phone chalaya")
        chat.reply("Instagram 2 h", "hi-IN", kept = true)
        assertEquals(listOf("aaj kitna phone chalaya" to "I told you."), chat.now.value.entries.asked())
    }

    @Test fun `a bedtime is a real time or nothing`() {
        assertEquals(22 * 60 + 30, minuteOfDay("22:30"))
        assertNull(minuteOfDay("any"))
        assertNull(minuteOfDay("25:00"))
    }
}
