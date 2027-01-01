package com.nylio.sendcam

import com.nylio.sendcam.data.Kind
import android.content.Intent
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.util.Log
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nylio.sendcam.camera.RecordController
import com.nylio.sendcam.data.Clip
import com.nylio.sendcam.data.CropPath
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.detect.PeopleFinder
import com.nylio.sendcam.detect.Shot
import com.nylio.sendcam.detect.Person
import com.nylio.sendcam.detect.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The real camera with a scripted climber: a send, a fall, a walk to the wall, and leaving the app in the middle of a climb. */
@RunWith(AndroidJUnit4::class)
class AutoFilmTest {
    private fun person(hips: Float, feet: Float, hands: Float, size: Float = 1f) = Person(
        List(33) { Pt(.45f, when (it) { 11, 12 -> hips - .1f * size; in 15..20 -> hands; in 25..32 -> hips + feet * size; else -> hips }) },
    )
    private val standing = person(.67f, .16f, .62f)
    private val near = person(.68f, .16f, .75f, 1.4f)
    private val pulledOn = person(.68f, .05f, .6f)
    private val middle = person(.5f, .1f, .38f)
    private val top = person(.32f, .12f, .18f)

    private val script = listOf(
        3 to standing, 2 to pulledOn, 3 to middle, 2 to top, 7 to middle, 5 to standing, // send at 8 s, lets go at 10 s, down at 17 s
        2 to pulledOn, 3 to middle, 4 to near, // fall, 22 to 27 s
        6 to standing, // walked back from near the phone: not a climb
        2 to pulledOn, 60 to middle, // from 37 s, the app is left at 42 s
    )

    private inner class Actor : PeopleFinder {
        private var first = -1L
        override fun find(shot: Shot, climbing: Boolean, climber: Person?): List<Person> {
            val timeMs = System.nanoTime() / 1_000_000
            if (first < 0) first = timeMs
            var left = (timeMs - first) / 1000.0
            for ((seconds, p) in script) { if (left < seconds) return listOf(p); left -= seconds }
            return emptyList()
        }
        override fun close() = Unit
    }

    @Test fun climbsBecomeClips() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val library = Library.get(context)
        val filesBefore = library.folder.list()!!.toSet()
        val followed = library.follows.value
        library.setFollows(true)
        val session = library.newSession()
        fun clips(): List<Clip> = library.sessions.value!!.first { it.id == session }.clips
        val controller = RecordController(context, session) { Actor() }
        val texture = SurfaceTexture(0).apply { setDefaultBufferSize(1920, 1080); detachFromGLContext() }
        try {
            controller.start(Surface(texture), 1f)
            Thread.sleep(22_000)
            assertEquals(1, clips().size)
            assertTrue(controller.state.value.saved!!.kind == Kind.SEND)
            controller.correct(Kind.ATTEMPT)
            Thread.sleep(300)
            assertFalse("one tap corrects the guess", clips().single().isSend)
            controller.correct(Kind.SEND)
            Thread.sleep(20_000)
            controller.pause()
            Thread.sleep(1_500)
            assertEquals(null, controller.state.value.error)
            val all = clips()
            all.forEach { Log.i("AutoFilm", "send ${it.isSend}, unsure ${it.unsure}, file ${it.durationMs} ms, shown ${it.trimStartMs}-${it.trimEndMs}, crop ${it.cropCenter}") }
            assertEquals(listOf(true, false, false), all.map { it.isSend })
            // the send: 1.5 s before the start at 3 s, until 1 s after letting go at 10 s
            assertEquals(9_500f, all[0].lengthMs.toFloat(), 500f)
            // the fall: 1.5 s before and after a climb of 5 s
            assertEquals(8_000f, all[1].lengthMs.toFloat(), 500f)
            assertTrue("left in the middle", all[2].unsure)
            for (c in all) {
                assertTrue("spare seconds before the climb", c.trimStartMs > 1_000)
                assertTrue("movements", File(library.moves, "climbs.csv").readText().contains(",${c.trimStartMs},${c.trimEndMs},"))
                assertTrue(c.trimEndMs <= c.durationMs && c.thumb.exists())
                assertTrue("the crop follows", c.follows && CropPath.read(c.path) != null)
                MediaMetadataRetriever().run {
                    setDataSource(c.file.path)
                    assertEquals(c.durationMs.toFloat(), extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toFloat(), 300f)
                    release()
                }
            }
            assertEquals("nothing left of the false start", 9, (library.folder.list()!!.toSet() - filesBefore).size) // 3 videos, 3 pictures, 3 paths
        } finally {
            controller.release()
            library.setFollows(followed)
            library.deleteSession(library.sessions.value!!.first { it.id == session })
            activity.finish()
        }
    }
}
