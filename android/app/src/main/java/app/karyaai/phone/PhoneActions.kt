package app.karyaai.phone

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import app.karyaai.Prefs
import app.karyaai.care.InstalledApp
import app.karyaai.net.Outcome
import kotlinx.coroutines.delay
import java.util.Calendar
import kotlin.math.abs

/** Things the phone can do directly, without tapping through menus. */
class PhoneActions(private val context: Context, private val prefs: Prefs) {

    // -- text size --------------------------------------------------------

    val canChangeSettings: Boolean get() = Settings.System.canWrite(context)

    fun askToChangeSettings() = launchSettings(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))

    suspend fun setTextSize(level: String): Outcome {
        if (!canChangeSettings) {
            askToChangeSettings()
            return Outcome.failed("permission needed: the user must turn on the switch now on screen, then ask again")
        }
        val now = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        val target = nextTextSize(now, level, max = if (Build.VERSION.SDK_INT >= 34) 2f else 1.5f)
        if (abs(target - now) < 0.01f) return Outcome.done("the text was already at that size, nothing changed")
        Settings.System.putFloat(context.contentResolver, Settings.System.FONT_SCALE, target)
        delay(300)
        val after = Settings.System.getFloat(context.contentResolver, Settings.System.FONT_SCALE, 1f)
        return if (abs(after - target) < 0.01f) Outcome.done("text size changed") else Outcome.failed("the phone did not accept the new size")
    }

    // -- alarm ------------------------------------------------------------

    private val alarms = context.getSystemService(AlarmManager::class.java)

    /** The app that set the next alarm. */
    private val nextAlarmApp: String? get() = alarms.nextAlarmClock?.showIntent?.creatorPackage

    suspend fun setAlarm(hour: Int, minute: Int, label: String): Outcome {
        val time = "%02d:%02d".format(hour, minute)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, label)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        val packages = context.packageManager
        val clocks = packages.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }.distinct()
        if (nextAlarmApp in clocks && alarmCheck(hour, minute) == true) return Outcome.done("an alarm for $time was already set, nothing changed")

        val default = packages.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        val clock = pickClock(clocks, default, nextAlarmApp, prefs.clockApp)
        if (!launch(intent.setPackage(clock))) return Outcome.failed("this phone has no clock app that takes alarms")

        // With no clock picked, Android is asking the user to choose one, and that takes a person some time.
        // Android only tells us the next alarm. If ours is due first, that proves it was set.
        repeat(if (clock == null) 100 else 20) {
            delay(300)
            when (alarmCheck(hour, minute)) {
                true -> {
                    nextAlarmApp?.takeIf { it in clocks }?.let { prefs.clockApp = it }
                    return Outcome.done("alarm set for $time")
                }
                false -> Unit
                null -> return Outcome.shown("asked the clock app for an alarm at $time; another alarm comes first, so tell the user to check it in the clock app")
            }
        }
        // Not seeing it is no proof that it failed, and trying again could set it twice.
        return Outcome.shown("asked the clock app for an alarm at $time, but could not confirm it; tell the user to check it in the clock app")
    }

    /** True if the next alarm is ours, null if a different one comes sooner, false if there is none before ours. */
    private fun alarmCheck(hour: Int, minute: Int): Boolean? {
        val next = alarms.nextAlarmClock?.triggerTime ?: return false
        val ours = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        return when {
            abs(next - ours) < 60_000 -> true
            next < ours -> null
            else -> false
        }
    }

    /** Ask the clock app to start a timer; Android does not confirm that it was started. */
    fun setTimer(seconds: Int): Outcome {
        if (seconds !in 1..86400) return Outcome.failed("the timer duration is invalid")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        return if (launch(intent)) Outcome.shown("asked the clock app to start a timer for $seconds seconds; the user should check it")
        else Outcome.failed("this phone has no clock app that takes timers")
    }

    /** Android lets no app change these settings itself. [wholePage]: not the small Wi-Fi panel at the bottom of the screen. */
    fun openSystemSetting(setting: String, direction: String, wholePage: Boolean = false): Outcome {
        if (direction !in setOf("on", "off")) return Outcome.failed("the requested setting is invalid")
        val target = when (setting) {
            "wifi" -> if (Build.VERSION.SDK_INT >= 29 && !wholePage) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "dark mode" -> Settings.ACTION_DISPLAY_SETTINGS
            else -> return Outcome.failed("the requested setting is not supported")
        }
        val wanted = direction == "on"
        if (isOn(setting) == wanted) return Outcome.done("$setting was already $direction")
        return if (launchSettings(Intent(target))) Outcome.shown("opened $setting settings; the user must turn it $direction themselves")
        else Outcome.failed("this phone could not open $setting settings")
    }

    /** Whether Wi-Fi or Bluetooth is on. Null if the phone does not say. */
    fun isOn(setting: String): Boolean? {
        val name = when (setting) {
            "wifi" -> Settings.Global.WIFI_ON
            "bluetooth" -> Settings.Global.BLUETOOTH_ON
            else -> return null
        }
        return Settings.Global.getInt(context.contentResolver, name, -1).takeIf { it >= 0 }?.let { it > 0 }
    }

    suspend fun setBrightness(percent: Int): Outcome {
        if (percent !in 0..100) return Outcome.failed("the brightness is invalid")
        if (!canChangeSettings) {
            askToChangeSettings()
            return Outcome.failed("permission needed: the user must turn on the switch now on screen, then ask again")
        }
        val resolver = context.contentResolver
        val mode = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        if (mode != Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL) return Outcome.failed("automatic brightness is on; the user must change it first")
        val target = (percent * 255 / 100).coerceIn(0, 255)
        if (!Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, target)) return Outcome.failed("the phone did not accept the brightness")
        delay(300)
        val after = Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS, -1)
        return if (after == target) Outcome.done("screen brightness set to $percent percent") else Outcome("unsure", detail = "asked for $percent percent brightness but could not verify the exact value")
    }

    /** Only for addresses that the server has on its own list. */
    fun openSite(url: String): Boolean =
        url.startsWith("https://") && launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))

    // -- apps -------------------------------------------------------------

    private data class App(val label: String, val packageName: String, val activity: String)

    fun openApp(name: String): Outcome {
        val app = findApp(name) ?: return Outcome.failed("there is no app called $name on this phone")
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(app.packageName, app.activity)
        return if (launch(intent)) Outcome.done("${app.label} is open") else Outcome.failed("${app.label} did not open")
    }

    fun appNamed(name: String): InstalledApp? = findApp(name)?.let { InstalledApp(it.packageName, it.label) }

    /** What people call this app. Empty for KaryaAI itself, or if it is not known. */
    fun nameOf(packageName: String?): String {
        if (packageName == null || packageName == context.packageName) return ""
        val home = context.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        if (packageName == home?.activityInfo?.packageName) return "Home screen"
        return try {
            context.packageManager.getApplicationInfo(packageName, 0).loadLabel(context.packageManager).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            ""
        }
    }

    /** Whether an app named by the planner is already the foreground app. */
    fun isAppOpen(name: String, packageName: String): Boolean =
        name.isNotBlank() && findApp(name)?.packageName == packageName

    /** Whether an app has exactly this name. */
    fun hasApp(name: String): Boolean =
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .any { it.loadLabel(context.packageManager).toString().trim().equals(name.trim(), ignoreCase = true) }

    private fun findApp(name: String): App? {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = context.packageManager.queryIntentActivities(intent, 0).map {
            App(it.loadLabel(context.packageManager).toString(), it.activityInfo.packageName, it.activityInfo.name)
        }
        val found = bestApp(name, apps.map { it.label to it.packageName })?.let(apps::get) ?: return null
        // With two apps called Clock, the user means the one that has their alarms.
        val clocks = context.packageManager.queryIntentActivities(Intent(AlarmClock.ACTION_SET_ALARM), PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }
        val used = sameApp(found.packageName, apps.filter { it.label.equals(found.label, ignoreCase = true) || name.trim().lowercase() in setOf("clock", "alarm", "alarms") }.map { it.packageName }, clocks, nextAlarmApp, prefs.clockApp)
        return apps.first { it.packageName == used }
    }

    /** If Settings is already open on some page, Android would show that page again instead of the one asked for. */
    private fun launchSettings(intent: Intent) = launch(intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))

    fun launch(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: RuntimeException) { // no such activity, or the app refuses
        false
    }
}

private val steps = listOf(0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)

/** "larger" goes up from wherever the user is now, by enough to notice. */
fun nextTextSize(now: Float, level: String, max: Float): Float = when (level) {
    "smaller" -> steps.lastOrNull { it < now - 0.01f } ?: steps.first()
    "larger" -> minOf(steps.firstOrNull { it >= now + 0.14f } ?: max, max)
    "largest" -> max
    else -> 1f
}

/** The clock app to use, or null to let the user choose. Some phones come with one clock and people add another. */
fun pickClock(clocks: List<String>, default: String?, nextAlarmApp: String?, lastUsed: String?): String? =
    clocks.singleOrNull() ?: listOf(default, nextAlarmApp, lastUsed).firstOrNull { it in clocks }

/** Of several clock apps with the same name, the one that rings next or that last took an alarm from us. Any other app stays as it is. */
fun sameApp(found: String, sameName: List<String>, clocks: List<String>, nextAlarmApp: String?, lastUsed: String?): String =
    if (found !in clocks) found else listOf(nextAlarmApp, lastUsed).firstOrNull { it in clocks && it in sameName } ?: found

/** Position of the app the user means, or null if nothing really matches. Pairs are (label, package). */
fun bestApp(name: String, apps: List<Pair<String, String>>): Int? {
    fun clean(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    val wanted = clean(name)
    if (wanted.isEmpty()) return null
    val labels = apps.map { clean(it.first) }
    // The app's label may be in another language, so its package name helps too: com.android.settings.
    val packages = apps.map { (_, pkg) -> pkg.lowercase().split('.').map(::clean) }
    return labels.indexOf(wanted).takeIf { it >= 0 }
        ?: packages.indexOfFirst { it.last() == wanted }.takeIf { it >= 0 }
        ?: packages.indexOfFirst { wanted in it }.takeIf { it >= 0 && wanted.length > 3 }
        ?: labels.withIndex().filter { wanted.length >= 3 && it.value.startsWith(wanted) }.minByOrNull { it.value.length }?.index
        ?: labels.withIndex().filter { wanted.length >= 4 && wanted in it.value }.minByOrNull { it.value.length }?.index
}
