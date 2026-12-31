package com.nylio.sendcam.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/** Deletes old attempts every few hours, also when the app is not opened. Only scheduled while the setting is on. */
class CleanUpJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Library.get(this).deleteOldAttempts().invokeOnCompletion { jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val ID = 1

        fun schedule(context: Context, on: Boolean) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (on) jobs.schedule(
                JobInfo.Builder(ID, ComponentName(context, CleanUpJob::class.java))
                    .setPeriodic(4 * 3_600_000L).setPersisted(true).build(),
            ) else jobs.cancel(ID)
        }
    }
}
