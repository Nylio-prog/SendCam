package com.nylio.sendcam

import android.content.Intent
import android.graphics.SurfaceTexture
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nylio.sendcam.camera.Quality
import com.nylio.sendcam.camera.Recorded
import com.nylio.sendcam.camera.Recorder
import com.nylio.sendcam.camera.canFilm
import com.nylio.sendcam.camera.saveTo
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** With the phone's real camera: a clip must contain the seconds before it was asked for. Camera access must be allowed. */
@RunWith(AndroidJUnit4::class)
class RecorderTest {
    @Test fun fullHd() = clipStartsBeforeItWasAskedFor(Quality.FullHd)

    @Test fun phoneMicrophone() = clipStartsBeforeItWasAskedFor(Quality.FullHd, phoneMic = true)

    @Test fun uhd() {
        val able = canFilm(InstrumentationRegistry.getInstrumentation().targetContext, Quality.Uhd)
        android.util.Log.i("RecorderTest", "4K: $able")
        assumeTrue("this phone can't film in 4K", able)
        clipStartsBeforeItWasAskedFor(Quality.Uhd)
    }

    private fun clipStartsBeforeItWasAskedFor(quality: Quality, phoneMic: Boolean = false) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        // Android only gives the camera to an app that is on screen.
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val lateBy = Collections.synchronizedList(mutableListOf<Double>())
        var error: Int? = null
        val recorder = Recorder(context, { shot -> lateBy += System.nanoTime() / 1e9 - shot.t }, quality = quality, phoneMic = phoneMic) { error = it }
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
                assertTrue("too few pictures for the climb detection: ${lateBy.size}", lateBy.size > round * 13 * 7)
                assertTrue("pictures and clock disagree", lateBy.all { abs(it) < 0.5 })
                val (video, audio) = MediaExtractor().run {
                    setDataSource(file.path)
                    val formats = (0 until trackCount).map { getTrackFormat(it) }
                    assertEquals(quality.width, formats.first { it.containsKey(MediaFormat.KEY_WIDTH) }.getInteger(MediaFormat.KEY_WIDTH))
                    val kinds = (0 until trackCount).map { getTrackFormat(it).getString(MediaFormat.KEY_MIME)!! }
                    release()
                    kinds.count { it.startsWith("video") } to kinds.count { it.startsWith("audio") }
                }
                assertEquals(1 to 1, video to audio)
                recorder.stop()
            }
            // Two rounds of about 13 s, with the camera off in between, saved after it stopped
            val rewind = recorder.rewind!!
            val begun = System.nanoTime()
            val saved = rewind.saveTo(file)!!
            android.util.Log.i("RecorderTest", "rewind: ${rewind.lengthMs()} ms, ${file.length() / 1_000_000} MB, saved in ${(System.nanoTime() - begun) / 1_000_000} ms")
            assertTrue("${rewind.lengthMs()} ms", rewind.lengthMs() in 22_000..29_000)
            MediaMetadataRetriever().run {
                setDataSource(file.path)
                val length = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
                assertEquals((saved.endUs - saved.startUs) / 1000f, length.toFloat(), 300f)
                for (at in listOf(1_000L, length / 2, length - 1_000)) assertNotNull("picture at $at ms", getFrameAtTime(at * 1000))
                release()
            }
        } finally {
            recorder.release()
            file.delete()
            activity.finish()
        }
    }
}
