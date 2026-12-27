package app.karyaai.care

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import java.util.Calendar

/** An app on the phone that can be opened. */
data class InstalledApp(val packageName: String, val label: String)

/** How long apps are open, from Android's own records. Not what is in them. None of it is ever sent to the server. */
class Usage(private val context: Context) {
    private val stats = context.getSystemService(UsageStatsManager::class.java)
    private val packages get() = context.packageManager

    /** The user turns this on in Android's settings. */
    val allowed: Boolean
        get() {
            val ops = context.getSystemService(AppOpsManager::class.java)
            val mode = if (Build.VERSION.SDK_INT >= 29) {
                ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            } else {
                @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            }
            return if (mode == AppOpsManager.MODE_DEFAULT) {
                context.checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
            } else mode == AppOpsManager.MODE_ALLOWED
        }

    fun askForAccess() {
        val page = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        // Straight to our own switch, on phones that can.
        for (intent in listOf(Intent(page).setData(Uri.parse("package:${context.packageName}")), page)) {
            try {
                return context.startActivity(intent)
            } catch (e: RuntimeException) {
                continue
            }
        }
    }

    /** Today so far, or null without access. Reads a whole day of records, so not on the main thread. */
    fun today(now: Long = System.currentTimeMillis()): Use? {
        if (!allowed) return null
        val midnight = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val use = CareRules.tally(events(midnight - 3 * 60 * MINUTE, now), midnight, now)
        // The home screen is not something anyone spends their day in.
        return use.copy(spent = use.spent - homes)
    }

    private val homes: Set<String> by lazy {
        packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0).map { it.activityInfo.packageName }.toSet()
    }

    internal fun events(from: Long, to: Long): List<Opening> {
        val found = mutableListOf<Opening>()
        val events = stats.queryEvents(from, to) ?: return found
        val event = UsageEvents.Event()
        while (events.getNextEvent(event)) {
            val kind = when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> Opening.Kind.Opened
                UsageEvents.Event.ACTIVITY_PAUSED -> Opening.Kind.Closed
                UsageEvents.Event.SCREEN_NON_INTERACTIVE, UsageEvents.Event.DEVICE_SHUTDOWN -> Opening.Kind.PhoneOff
                else -> continue
            }
            found += Opening(event.timeStamp, event.packageName.orEmpty(), event.className.orEmpty(), kind)
        }
        return found
    }

    /** Follows which app is open, a few seconds at a time, without reading the whole day again. */
    inner class Front {
        private var seen = System.currentTimeMillis() - 60 * MINUTE
        private var open: Opening? = null

        fun now(): String? {
            val now = System.currentTimeMillis()
            for (e in events(seen, now)) {
                if (e.kind == Opening.Kind.Opened) open = e
                else if (e.kind == Opening.Kind.PhoneOff || (open?.packageName == e.packageName && open?.screen == e.screen)) open = null
                seen = e.time + 1
            }
            return open?.packageName
        }
    }

    // -- apps ---------------------------------------------------------------

    fun apps(): List<InstalledApp> = packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { InstalledApp(it.activityInfo.packageName, it.loadLabel(packages).toString()) }
        .filter { it.packageName != context.packageName }
        .distinctBy { it.packageName }

    fun label(packageName: String): String = try {
        packages.getApplicationInfo(packageName, 0).loadLabel(packages).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        packageName
    }

    /** Social, video and game apps. Chats are left out: a message can matter, also while studying. */
    fun distracts(packageName: String): Boolean {
        if (packageName in CHATS) return false
        if (packageName in KNOWN) return true
        return try {
            packages.getApplicationInfo(packageName, 0).category in
                setOf(ApplicationInfo.CATEGORY_GAME, ApplicationInfo.CATEGORY_SOCIAL, ApplicationInfo.CATEGORY_VIDEO)
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }

    private companion object {
        val CHATS = setOf(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.google.android.apps.messaging", "com.facebook.orca",
            "com.google.android.gm", "com.google.android.dialer", "com.google.android.contacts", "com.microsoft.teams", "com.Slack",
        )
        val KNOWN = setOf(
            "com.instagram.android", "com.instagram.barcelona", "com.google.android.youtube", "com.facebook.katana", "com.facebook.lite",
            "com.snapchat.android", "com.twitter.android", "com.reddit.frontpage", "in.mohalla.sharechat", "in.mohalla.video", "com.eterno.shortvideos",
            "com.netflix.mediaclient", "in.startv.hotstar", "com.pinterest",
        )
    }
}
