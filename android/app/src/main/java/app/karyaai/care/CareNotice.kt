package app.karyaai.care

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.karyaai.KaryaApp
import app.karyaai.MainActivity
import app.karyaai.R
import app.karyaai.ui.Mood
import app.karyaai.ui.buddyPicture

/** What KaryaAI says by itself, as notifications with its face on them. */
object CareNotice {
    private const val GENTLE = "care"
    private const val NOW = "care_now"
    private const val ID = 2
    private const val FOCUS_ID = 3
    const val RUNNING_ID = 4

    fun show(app: KaryaApp, nudge: Nudge, glasses: Int) {
        val words = app.words()
        when (nudge) {
            Nudge.Water -> {
                val lines = listOf(R.string.nudge_water_1, R.string.nudge_water_2, R.string.nudge_water_3)
                val drank = Notification.Action.Builder(null, words.getString(R.string.care_drank), broadcast(app, CareReceiver.DRANK)).build()
                post(app, ID, GENTLE, Mood.Thirsty, words.getString(R.string.nudge_water), words.getString(lines[glasses % lines.size]), drank)
            }
            is Nudge.Break -> post(app, ID, NOW, Mood.Happy, words.getString(R.string.nudge_break), words.getString(R.string.nudge_break_text, words.length(nudge.minutes)))
            Nudge.Sleep -> post(app, ID, NOW, Mood.Sleepy, words.getString(R.string.nudge_sleep), words.getString(R.string.nudge_sleep_text))
            is Nudge.TimeUp -> post(
                app, ID, NOW, Mood.Worried, words.getString(R.string.nudge_limit, nudge.limit.label),
                words.getString(R.string.nudge_limit_text, words.length(nudge.limit.minutes), words.length(nudge.used)), leave(app, words),
            )
        }
    }

    fun focusDone(app: KaryaApp, minutes: Int) {
        val words = app.words()
        post(app, FOCUS_ID, NOW, Mood.Happy, words.getString(R.string.nudge_done), words.getString(R.string.nudge_done_text, words.length(minutes)))
    }

    /**
     * Stays while a focus session runs, with the time that is left. When a [distraction] is open, the same notification
     * pops up again and calls the user back. Android would fold two into one and hide the face.
     */
    fun focus(app: KaryaApp, until: Long, distraction: String? = null): Notification {
        val words = app.words()
        val end = Notification.Action.Builder(null, words.getString(R.string.care_focus_stop), broadcast(app, CareReceiver.END_FOCUS)).build()
        val notice = if (distraction == null) build(app, NOW, Mood.Calm, words.getString(R.string.care_focus), words.getString(R.string.care_focus_hint), end) else {
            val left = ((until - System.currentTimeMillis() + MINUTE - 1) / MINUTE).toInt()
            build(app, NOW, Mood.Worried, words.getString(R.string.nudge_focus), words.getString(R.string.nudge_focus_text, distraction, words.length(left)), leave(app, words)).addAction(end)
        }
        return notice.setOngoing(true).setOnlyAlertOnce(distraction == null)
            .setWhen(until).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true).build()
    }

    fun updateFocus(app: KaryaApp, until: Long, distraction: String?) =
        app.getSystemService(NotificationManager::class.java).notify(RUNNING_ID, focus(app, until, distraction))

    fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)

    fun clearFocus(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(FOCUS_ID)

    /** Goes to the home screen, which is as much as we do about an app: the user presses this, we don't close anything. */
    private fun leave(app: KaryaApp, words: Context): Notification.Action {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return Notification.Action.Builder(null, words.getString(R.string.nudge_leave), PendingIntent.getActivity(app, 1, home, PendingIntent.FLAG_IMMUTABLE)).build()
    }

    private fun broadcast(app: KaryaApp, action: String) =
        PendingIntent.getBroadcast(app, 0, Intent(app, CareReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    private fun post(app: KaryaApp, id: Int, channel: String, mood: Mood, title: String, text: String, action: Notification.Action? = null) =
        app.getSystemService(NotificationManager::class.java)
            .notify(id, build(app, channel, mood, title, text, action).setAutoCancel(true).setTimeoutAfter(30 * MINUTE).build())

    private fun build(app: KaryaApp, channel: String, mood: Mood, title: String, text: String, action: Notification.Action?): Notification.Builder {
        val words = app.words()
        app.getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(GENTLE, words.getString(R.string.care_channel), NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(NOW, words.getString(R.string.care_channel_now), NotificationManager.IMPORTANCE_HIGH),
            ),
        )
        val open = Intent(app, MainActivity::class.java).putExtra(MainActivity.CARE, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return Notification.Builder(app, channel)
            .setSmallIcon(R.drawable.ic_buddy)
            .setColor(app.getColor(R.color.ink_blue))
            .setLargeIcon(buddyPicture(app, mood))
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(PendingIntent.getActivity(app, 2, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .apply { if (action != null) addAction(action) }
    }
}
