package app.karyaai.care

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.edit
import app.karyaai.KaryaApp
import app.karyaai.R
import app.karyaai.localized
import app.karyaai.screen.Guard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.LocalTime

/**
 * KaryaAI looking after the user: water, breaks, bedtime, time in apps, and focus. It only speaks up, it never blocks
 * anything. It works without screen access, and which apps the user opens never leaves the phone.
 */
class Care(private val app: KaryaApp) {
    private val store = app.getSharedPreferences("care", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val alarms = app.getSystemService(AlarmManager::class.java)
    val usage = Usage(app)

    private val _plan = MutableStateFlow(read("plan") ?: Plan())
    val plan: StateFlow<Plan> = _plan

    private val _day = MutableStateFlow((read("day") ?: Day()).on(date()))
    val day: StateFlow<Day> = _day

    /** When the focus session that is running ends, or 0. */
    val focusUntil = MutableStateFlow(0L)

    val canNotify get() = app.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    private inline fun <reified T> read(key: String): T? = try {
        store.getString(key, null)?.let { json.decodeFromString<T>(it) }
    } catch (e: IllegalArgumentException) {
        null // from another version
    }

    private fun date() = LocalDate.now().toString()
    private fun minute() = LocalTime.now().toSecondOfDay() / 60

    @Synchronized
    fun change(edit: (Plan) -> Plan) {
        val old = _plan.value
        val new = edit(old)
        _plan.value = new
        store.edit { putString("plan", json.encodeToString(new)) }
        // Someone who turns it on now has the first reminder one full wait from now, not at once.
        if (new.water && !old.water) note { it.copy(lastWater = System.currentTimeMillis()) }
        schedule()
    }

    @Synchronized
    private fun note(edit: (Day) -> Day) {
        _day.value = edit(_day.value.on(date()))
        store.edit { putString("day", json.encodeToString(_day.value)) }
    }

    fun setLimit(app: InstalledApp, minutes: Int) {
        change { p -> p.copy(limits = p.limits.filter { it.packageName != app.packageName } + if (minutes > 0) listOf(Limit(app.packageName, app.label, minutes)) else emptyList()) }
        // A new limit counts from what has been used already, so let it speak up again.
        note { it.copy(told = it.told - app.packageName) }
    }

    fun drank() {
        note { it.copy(glasses = it.glasses + 1, lastWater = System.currentTimeMillis()) }
        CareNotice.clear(app)
        schedule()
    }

    fun focused(minutes: Int) = note { it.copy(focused = it.focused + minutes) }

    /** The page may still show yesterday's counts. */
    fun refresh() = note { it }

    // -- speaking up ----------------------------------------------------------

    /** Look whether there is something to say. Called by our own alarms, never on the main thread. */
    @Synchronized
    fun check() {
        val plan = _plan.value
        val now = System.currentTimeMillis()
        val use = if (plan.watches) usage.today(now) else null
        note { it }
        // Never in the middle of a payment, and a focus session has its own reminders.
        val nudge = if (focusUntil.value > now || use?.front?.let(Guard::isMoneyApp) == true) null else CareRules.due(plan, _day.value, now, minute(), use)
        if (nudge != null && canNotify) {
            CareNotice.show(app, nudge, _day.value.glasses)
            note {
                when (nudge) {
                    Nudge.Water -> it.copy(lastWater = now)
                    Nudge.Sleep -> it.copy(lastSleep = now)
                    is Nudge.Break -> it.copy(lastBreak = now)
                    is Nudge.TimeUp -> it.copy(told = it.told + (nudge.limit.packageName to nudge.used))
                }
            }
        }
        schedule()
    }

    /**
     * Two alarms. Looking at app use every few minutes does not wake a sleeping phone, because nobody is using it then.
     * Water does, once it is due.
     */
    fun schedule() {
        val now = System.currentTimeMillis()
        val plan = _plan.value
        val look = alarm(CareReceiver.LOOK)
        val water = alarm(CareReceiver.WATER)
        if (plan.watches) alarms.set(AlarmManager.RTC, now + LOOK_EVERY, look) else alarms.cancel(look)
        if (plan.water) {
            val wait = CareRules.untilWater(plan, _day.value, now, minute()).coerceAtLeast(MINUTE)
            // Without a window, Android may keep an hourly reminder waiting for another 45 minutes. This is the smallest it takes.
            alarms.setWindow(AlarmManager.RTC_WAKEUP, now + wait, 10 * MINUTE, water)
        } else alarms.cancel(water)
    }

    private fun alarm(action: String) = PendingIntent.getBroadcast(app, 0, Intent(app, CareReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    // -- words ------------------------------------------------------------------

    /** The user's time on the phone today, in words, or null without access. */
    fun todayInWords(words: Context): String? {
        val use = usage.today() ?: return null
        val total = words.getString(R.string.care_today, words.length((use.spent.values.sum() / MINUTE).toInt()))
        val most = use.spent.entries.sortedByDescending { it.value }.take(3).filter { it.value >= MINUTE }
            .joinToString(", ") { "${usage.label(it.key)} ${words.length((it.value / MINUTE).toInt())}" }
        return if (most.isEmpty()) total else "$total ${words.getString(R.string.care_most, most)}"
    }

    private companion object {
        const val LOOK_EVERY = 3 * MINUTE
    }
}

/** "1 h 5 min", in the language of this context. */
fun Context.length(minutes: Int): String = when {
    minutes < 60 -> getString(R.string.time_minutes, minutes)
    minutes % 60 == 0 -> getString(R.string.time_hours, minutes / 60)
    else -> getString(R.string.time_both, minutes / 60, minutes % 60)
}

/** Our alarms, the buttons on our reminders, and the phone starting up, which forgets all alarms. */
class CareReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as KaryaApp
        val done = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                when (intent.action) {
                    LOOK, WATER -> app.care.check()
                    DRANK -> app.care.drank()
                    END_FOCUS -> FocusService.stop(app)
                    FOCUS_DONE -> FocusService.finish(app, intent.getIntExtra("minutes", 0))
                    Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> app.care.schedule()
                }
            } finally {
                done.finish()
            }
        }
    }

    companion object {
        const val LOOK = "app.karyaai.LOOK"
        const val WATER = "app.karyaai.WATER"
        const val DRANK = "app.karyaai.DRANK"
        const val END_FOCUS = "app.karyaai.END_FOCUS"
        const val FOCUS_DONE = "app.karyaai.FOCUS_DONE"
    }
}

/** This app's text in the language the user chose. */
internal fun KaryaApp.words(): Context = localized(prefs.language.value)
