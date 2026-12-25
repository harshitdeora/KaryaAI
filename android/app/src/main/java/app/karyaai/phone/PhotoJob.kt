package app.karyaai.phone

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.karyaai.KaryaApp

/** Goes on getting photos ready while the phone is charging, also when the app is closed. */
class PhotoJob : JobService() {
    private val photos get() = (application as KaryaApp).photos

    override fun onStartJob(params: JobParameters): Boolean {
        val work = photos.prepare(fullPower = true) ?: return false
        work.invokeOnCompletion { problem -> jobFinished(params, problem != null) }
        return true
    }

    /** Unplugged, or out of time. Android tries again later. */
    override fun onStopJob(params: JobParameters): Boolean {
        photos.pause()
        return true
    }

    companion object {
        private const val ID = 1

        fun schedule(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.allPendingJobs.any { it.id == ID }) return
            jobs.schedule(JobInfo.Builder(ID, ComponentName(context, PhotoJob::class.java)).setRequiresCharging(true).build())
        }
    }
}
