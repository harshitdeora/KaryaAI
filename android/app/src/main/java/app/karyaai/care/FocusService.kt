package app.karyaai.care

import android.app.Service
import android.content.Context
import android.content.Intent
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
import kotlinx.coroutines.launch

/** One focus session. While it runs, opening a distracting app gets a friendly call back. */
class FocusService : Service() {
    private val app get() = application as KaryaApp
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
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
        app.care.focusUntil.value = until
        CareNotice.clearFocus(app)
        val power = getSystemService(PowerManager::class.java)
        awake?.release()
        // With the phone lying there, as it should be, the countdown would otherwise stop with the processor.
        awake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "karyaai:focus").apply {
            setReferenceCounted(false)
            acquire(left + MINUTE)
        }
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch {
            watch(until, power)
            app.care.focused(minutes)
            CareNotice.focusDone(app, minutes)
            stopSelf()
        }
        return START_REDELIVER_INTENT
    }

    private suspend fun watch(until: Long, power: PowerManager) {
        val front = if (app.care.usage.allowed) app.care.usage.Front() else null
        val chosen = app.care.plan.value.limits.map { it.packageName }.toSet()
        var told: String? = null
        var toldAt = 0L
        while (true) {
            val now = System.currentTimeMillis()
            if (now >= until) return
            val on = power.isInteractive
            if (on && front != null) {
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
            delay(minOf(if (on) 3_000L else 15_000L, until - now))
        }
    }

    override fun onDestroy() {
        scope.cancel()
        awake?.release()
        app.care.focusUntil.value = 0
        super.onDestroy()
    }

    companion object {
        private const val UNTIL = "until"
        private const val MINUTES = "minutes"

        /** False if Android does not let us start it now, because no screen of ours is open. */
        fun start(context: Context, minutes: Int): Boolean = try {
            context.startForegroundService(
                Intent(context, FocusService::class.java).putExtra(UNTIL, System.currentTimeMillis() + minutes * MINUTE).putExtra(MINUTES, minutes),
            )
            true
        } catch (e: IllegalStateException) {
            false
        }

        fun stop(context: Context) {
            CareNotice.clearFocus(context)
            context.stopService(Intent(context, FocusService::class.java))
        }
    }
}
