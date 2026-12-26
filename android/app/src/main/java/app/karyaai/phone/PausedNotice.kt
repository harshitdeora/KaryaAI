package app.karyaai.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.provider.Settings
import app.karyaai.KaryaApp
import app.karyaai.R
import app.karyaai.localized

/** Says that screen access was switched off for a payment. A tap opens the page to turn it on again. */
object PausedNotice {
    private const val CHANNEL = "paused"
    private const val ID = 1

    fun show(app: KaryaApp) {
        val words = app.localized(app.prefs.language.value)
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, words.getString(R.string.paused_title), NotificationManager.IMPORTANCE_LOW))
        val settings = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val text = words.getString(R.string.paused_hint)
        manager.notify(
            ID,
            Notification.Builder(app, CHANNEL)
                .setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(words.getString(R.string.paused_title))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(app, 0, settings, PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                .build(),
        )
    }

    fun clear(app: KaryaApp) = app.getSystemService(NotificationManager::class.java).cancel(ID)
}
