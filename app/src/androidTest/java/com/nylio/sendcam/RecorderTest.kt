package com.nylio.sendcam

import android.content.Intent
import android.graphics.SurfaceTexture
import android.media.MediaExtractor
import android.media.MediaFormat
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nylio.sendcam.camera.Recorded
import com.nylio.sendcam.camera.Recorder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** With the phone's real camera: a clip must contain the seconds before it was asked for. Camera access must be allowed. */
@RunWith(AndroidJUnit4::class)
class RecorderTest {
    @Test fun clipStartsBeforeItWasAskedFor() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        // Android only gives the camera to an app that is on screen.
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val lateBy = Collections.synchronizedList(mutableListOf<Double>())
        var error: String? = null
        val recorder = Recorder(context, { _, timeUs -> lateBy += System.nanoTime() / 1e9 - timeUs / 1e6 }) { error = it }
        val texture = SurfaceTexture(0).apply { setDefaultBufferSize(1920, 1080); detachFromGLContext() }
        val file = File(context.cacheDir, "recorder_test.mp4")
        try {
            for (round in 1..2) { // twice: the camera is restarted when the app comes back
                recorder.start(Surface(texture), 1f)
                Thread.sleep(10_000)
                val asked = System.nanoTime() / 1000 - 6_000_000
                recorder.startClip(file, asked)
                Thread.sleep(3_000)
                var clip: Recorded? = null
                val done = CountDownLatch(1)
                recorder.finishClip { clip = it; done.countDown() }
                assertTrue(done.await(5, TimeUnit.SECONDS))
                assertEquals(null, error)
                assertNotNull(clip)
                val early = (asked - clip!!.startUs) / 1e6
                val length = (clip!!.endUs - clip!!.startUs) / 1e6
                android.util.Log.i("RecorderTest", "round $round: starts $early s before the asked time, $length s long, ${lateBy.size} pictures analysed, up to ${lateBy.max()} s late")
                assertTrue("starts $early s before the asked time", early in -0.1..0.7)
                assertEquals(9.0, length - early, 0.5)
                assertTrue("pictures and clock disagree", lateBy.all { abs(it) < 0.5 })
                val (video, audio) = MediaExtractor().run {
                    setDataSource(file.path)
                    val kinds = (0 until trackCount).map { getTrackFormat(it).getString(MediaFormat.KEY_MIME)!! }
                    release()
                    kinds.count { it.startsWith("video") } to kinds.count { it.startsWith("audio") }
                }
                assertEquals(1 to 1, video to audio)
                recorder.stop()
            }
        } finally {
            recorder.release()
            file.delete()
            activity.finish()
        }
    }
}
