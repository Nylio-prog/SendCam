package com.nylio.sendcam.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

/** Copies waiting clips to the gallery, also after the app is left. Stops as soon as the camera is needed. */
class GalleryCopyJob : JobService() {
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val library = Library.get(this)
        running = true
        work = CoroutineScope(Dispatchers.Default).launch {
            val again = copyAll(library) { updateCopy(this@GalleryCopyJob, library, it) }
            running = false
            jobFinished(params, again)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        running = false
        return true
    }

    companion object {
        private const val ID = 2
        @Volatile private var running = false

        /** Waits a little, as the trim or the guess is often corrected right away. */
        fun schedule(context: Context) {
            if (running) return // it looks for new clips itself, and scheduling again would stop it
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(ID, ComponentName(context, GalleryCopyJob::class.java)).setMinimumLatency(5_000).setPersisted(true).build(),
            )
        }

        /** True if clips are left to try again later. While filming there is nothing to do: the camera starts the job when it stops. */
        @OptIn(ExperimentalCoroutinesApi::class)
        internal suspend fun copyAll(library: Library, copy: suspend (Clip) -> Unit): Boolean =
            library.filming.transformLatest { filming ->
                if (filming) return@transformLatest emit(false)
                val failed = mutableSetOf<Long>()
                while (true) {
                    val clip = library.nextToCopy(failed) ?: break
                    try {
                        copy(clip)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("GalleryCopyJob", "copy ${clip.id}", e)
                        failed += clip.id
                    }
                }
                emit(library.nextToCopy(emptySet()) != null)
            }.first()
    }
}
