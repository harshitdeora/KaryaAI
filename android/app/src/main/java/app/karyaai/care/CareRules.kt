package app.karyaai.care

import kotlinx.serialization.Serializable

/** What the user asked KaryaAI to look after. Everything is off until they turn it on. */
@Serializable
data class Plan(
    val water: Boolean = false,
    val waterEvery: Int = 120,
    val breaks: Boolean = false,
    val breakAfter: Int = 45,
    val sleep: Boolean = false,
    /** Minutes after midnight. */
    val bedtime: Int = 22 * 60 + 30,
    val limits: List<Limit> = emptyList(),
) {
    /** These need to know how long apps are open. */
    val watches get() = breaks || sleep || limits.isNotEmpty()
}

/** Minutes a day the user wants to spend in one app. */
@Serializable
data class Limit(val packageName: String, val label: String, val minutes: Int)

/** What happened today, and when we last spoke up. Times are in milliseconds. */
@Serializable
data class Day(
    val date: String = "",
    val glasses: Int = 0,
    val focused: Int = 0,
    val lastWater: Long = 0,
    val lastBreak: Long = 0,
    val lastSleep: Long = 0,
    /** Minutes already used in an app when we last said that its time was up. */
    val told: Map<String, Int> = emptyMap(),
) {
    /** Counts start again each day, but a reminder at 23:55 still counts at 00:05. */
    fun on(today: String) = if (date == today) this else Day(today, lastWater = lastWater, lastBreak = lastBreak, lastSleep = lastSleep)
}

sealed interface Nudge {
    data object Water : Nudge
    data class Break(val minutes: Int) : Nudge
    data object Sleep : Nudge
    data class TimeUp(val limit: Limit, val used: Int) : Nudge
}

/** How the phone was used today. [front] is the app open now, and [sitting] how long it has been used without a rest. */
data class Use(val spent: Map<String, Long>, val front: String?, val sitting: Long) {
    fun minutes(packageName: String) = ((spent[packageName] ?: 0L) / MINUTE).toInt()
}

data class Opening(val time: Long, val packageName: String, val screen: String, val kind: Kind) {
    enum class Kind { Opened, Closed, PhoneOff }
}

/** When to speak up. Plain code, so that it can be tested, and so that nothing about the user's day has to leave the phone. */
object CareRules {
    private const val MORNING = 8 * 60
    private const val EVENING = 22 * 60
    private const val DAWN = 5 * 60
    private const val DAY = 24 * 60

    /** This long away from the phone counts as a rest. */
    private const val REST = 5 * MINUTE

    /** Say it once, then leave them alone for this many minutes. */
    private const val LIMIT_AGAIN = 10
    private const val SLEEP_AGAIN = 30 * MINUTE

    /** The one thing worth saying now, if any. [minute] is the time of day. */
    fun due(plan: Plan, day: Day, now: Long, minute: Int, use: Use?): Nudge? {
        if (use?.front != null) {
            plan.limits.firstOrNull { it.packageName == use.front }?.let { limit ->
                val used = use.minutes(limit.packageName)
                val told = day.told[limit.packageName]
                if (used >= limit.minutes && (told == null || used >= told + LIMIT_AGAIN)) return Nudge.TimeUp(limit, used)
            }
            if (plan.sleep && isNight(minute, plan.bedtime)) return Nudge.Sleep.takeIf { now - day.lastSleep >= SLEEP_AGAIN }
            val sat = use.sitting / MINUTE
            if (plan.breaks && sat >= plan.breakAfter && now - day.lastBreak >= plan.breakAfter * MINUTE) return Nudge.Break(sat.toInt())
        }
        if (plan.water && minute in MORNING until EVENING && now - day.lastWater >= plan.waterEvery * MINUTE) return Nudge.Water
        return null
    }

    /** From bedtime until five in the morning, also when bedtime is after midnight. */
    fun isNight(minute: Int, bedtime: Int): Boolean =
        Math.floorMod(minute - bedtime, DAY) < Math.floorMod(DAWN - bedtime, DAY)

    /** How long until the next water reminder. Never at night: then it waits for the morning. */
    fun untilWater(plan: Plan, day: Day, now: Long, minute: Int): Long {
        val wait = (day.lastWater + plan.waterEvery * MINUTE - now).coerceAtLeast(0)
        val then = Math.floorMod(minute + (wait / MINUTE), DAY.toLong()).toInt()
        return if (then in MORNING until EVENING) wait else wait + Math.floorMod(MORNING - then, DAY) * MINUTE
    }

    /** Adds up what was open since [midnight]. The list may start earlier, for someone who has been up since before that. */
    fun tally(events: List<Opening>, midnight: Long, now: Long): Use {
        val spent = HashMap<String, Long>()
        var open: Opening? = null
        var since = 0L
        var lastSeen = Long.MIN_VALUE / 2
        fun close(at: Long) {
            val it = open ?: return
            val length = at - maxOf(it.time, midnight)
            if (length > 0) spent.merge(it.packageName, length, Long::plus)
            lastSeen = at
            open = null
        }
        for (e in events) when (e.kind) {
            Opening.Kind.Opened -> {
                if (open == null && e.time - lastSeen >= REST) since = e.time
                close(e.time)
                open = e
            }
            // An app often opens its next page before it closes the last one.
            Opening.Kind.Closed -> if (open?.packageName == e.packageName && open?.screen == e.screen) close(e.time)
            Opening.Kind.PhoneOff -> close(e.time)
        }
        val front = open?.packageName
        close(now)
        return Use(spent, front, if (front == null) 0 else now - since)
    }
}

const val MINUTE = 60_000L
