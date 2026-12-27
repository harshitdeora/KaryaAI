package app.karyaai.care

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import app.karyaai.KaryaApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/** One focus session. While it runs, opening a distracting app gets a friendly call back. */
class FocusService : Service() {
    private val app get() = application as KaryaApp
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val screenOn = MutableStateFlow(true)
    private var screenReceiver: BroadcastReceiver? = null
    private val finished = AtomicBoolean(false)
    private var sessionMinutes = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DONE) {
            completeSession(intent.getIntExtra(MINUTES, sessionMinutes))
            return START_NOT_STICKY
        }
        val until = intent?.getLongExtra(UNTIL, 0) ?: 0
        val minutes = intent?.getIntExtra(MINUTES, 0) ?: 0
        val notice = CareNotice.focus(app, until)
        if (Build.VERSION.SDK_INT >= 34) startForeground(CareNotice.RUNNING_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(CareNotice.RUNNING_ID, notice)
        val left = until - System.currentTimeMillis()
        if (left <= 0) { // Android brought us back too late
            stopSelf()
            return START_NOT_STICKY
        }
        finished.set(false)
        sessionMinutes = minutes
        app.care.focusUntil.value = until
        CareNotice.clearFocus(app)
        scheduleEnd(until, minutes)
        val power = getSystemService(PowerManager::class.java)
        screenOn.value = power.isInteractive
        registerScreenReceiver()
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch {
            watch(until, power)
            completeSession(minutes)
        }
        return START_REDELIVER_INTENT
    }

    private fun registerScreenReceiver() {
        if (screenReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                screenOn.value = intent.action == Intent.ACTION_SCREEN_ON
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(receiver, filter)
        screenReceiver = receiver
    }

    private fun scheduleEnd(until: Long, minutes: Int) {
        val alarms = getSystemService(AlarmManager::class.java)
        // Without an exact alarm, Android may hold this back by most of the session's own length while the screen is off.
        val exact = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
        if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, until, doneAlarm(this, minutes))
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, until, doneAlarm(this, minutes))
    }

    private fun completeSession(minutes: Int) {
        if (!finished.compareAndSet(false, true)) return
        if (minutes > 0) {
            app.care.focused(minutes)
            CareNotice.focusDone(app, minutes)
        }
        stopSelf()
    }

    private suspend fun watch(until: Long, power: PowerManager) {
        val front = if (app.care.usage.allowed) app.care.usage.Front() else null
        val chosen = app.care.plan.value.limits.map { it.packageName }.toSet()
        var told: String? = null
        var toldAt = 0L
        while (true) {
            val now = System.currentTimeMillis()
            if (now >= until) return
            if (!power.isInteractive) {
                screenOn.value = false
                // Suspend with zero CPU wakeups while the screen is off; the AlarmManager alarm wakes us when `until` arrives.
                screenOn.first { it }
                continue
            }
            if (front != null) {
                val open = front.now()
                if (open != null && (open in chosen || app.care.usage.distracts(open))) {
                    if (open != told || now - toldAt >= 2 * MINUTE) {
                        CareNotice.updateFocus(app, until, app.care.usage.label(open))
                        told = open
                        toldAt = now
                    }
                } else if (told != null) {
                    // They came back, so the call has done its work. Going there again gets a new one.
                    CareNotice.updateFocus(app, until, null)
                    told = null
                }
            }
            delay(minOf(3_000L, until - now))
        }
    }

    override fun onDestroy() {
        scope.cancel()
        screenReceiver?.let {
            runCatching { unregisterReceiver(it) }
            screenReceiver = null
        }
        getSystemService(AlarmManager::class.java).cancel(doneAlarm(this, 0))
        app.care.focusUntil.value = 0
        super.onDestroy()
    }

    companion object {
        private const val UNTIL = "until"
        private const val MINUTES = "minutes"
        private const val ACTION_DONE = "app.karyaai.FOCUS_DONE"

        private fun doneAlarm(context: Context, minutes: Int): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, CareReceiver::class.java).setAction(CareReceiver.FOCUS_DONE).putExtra(MINUTES, minutes),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        /** False if Android does not let us start it now, because no screen of ours is open. */
        fun start(context: Context, minutes: Int): Boolean = try {
            context.startForegroundService(
                Intent(context, FocusService::class.java).putExtra(UNTIL, System.currentTimeMillis() + minutes * MINUTE).putExtra(MINUTES, minutes),
            )
            true
        } catch (e: IllegalStateException) {
            false
        }

        fun finish(context: Context, minutes: Int) {
            val app = context.applicationContext as KaryaApp
            if (app.care.focusUntil.value > 0L) {
                context.startService(Intent(context, FocusService::class.java).setAction(ACTION_DONE).putExtra(MINUTES, minutes))
            }
        }

        fun stop(context: Context) {
            context.getSystemService(AlarmManager::class.java).cancel(doneAlarm(context, 0))
            CareNotice.clearFocus(context)
            context.stopService(Intent(context, FocusService::class.java))
        }
    }
}
