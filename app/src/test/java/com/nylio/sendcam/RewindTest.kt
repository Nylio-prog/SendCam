package com.nylio.sendcam

import com.nylio.sendcam.data.Kind
import android.app.Application
import android.media.MediaFormat
import com.nylio.sendcam.camera.Quality
import com.nylio.sendcam.camera.RecordController
import com.nylio.sendcam.camera.Rewind
import com.nylio.sendcam.camera.saveTo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import kotlin.random.Random

private const val SECOND = 1_000_000L

/** The last two minutes. Everything but the camera and the phone's own mp4 writer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RewindTest {
    @get:Rule val folder = TemporaryFolder()
    private val app = RuntimeEnvironment.getApplication()
    private val file by lazy { folder.newFile("rewind.bin") }

    /** The content says which part it is, so that a mix-up shows. */
    private fun content(n: Int, size: Int) = ByteArray(size) { (n * 31 + it).toByte() }

    /** 10 pictures a second, each with a sound, a key picture twice a second. */
    private fun Rewind.film(from: Int, count: Int, clockUs: Long = 0, size: (Int) -> Int = { 100 }, wallMs: Long = 0) = repeat(count) { i ->
        val n = from + i
        add(content(n, size(n)), clockUs + n * 100_000L, n % 5 == 0, true, wallMs + n * 100)
        add(content(n, 7), clockUs + n * 100_000L + 10, false, false, wallMs + n * 100)
    }

    @Test fun keepsTheLastMinutesAndBeginsWithAKeyPicture() {
        val rewind = Rewind(file, 10_000_000)
        rewind.film(0, 3000) // 5 minutes
        val last = rewind.last()
        assertTrue(last.first().key && last.first().video)
        assertEquals(120.0, (last.last().timeUs - last.first().timeUs) / 1e6, .6)
        assertEquals(2999 * 100L, last.last().wallMs)
        assertArrayEquals(content(2999, 7), rewind.read(last.last()))
    }

    @Test fun lengthCanBeChosen() {
        val rewind = Rewind(file, 10_000_000, 60 * SECOND)
        rewind.film(0, 3000)
        assertEquals(60_000.0, rewind.lengthMs().toDouble(), 600.0)
        val gb = 1024L * 1024 * 1024
        assertEquals(5, Rewind.fitting(5, 20 * gb))
        assertEquals("less if the phone is rather full", 3, Rewind.fitting(5, gb))
        assertNull(Rewind.fitting(5, gb / 2))
        assertEquals("4K needs three times as much", 1, Rewind.fitting(5, gb, Quality.Uhd))
        val first = Rewind.open(app, 2)
        assertTrue("the same while the setting stays", first === Rewind.open(app, 2))
        assertFalse(first === Rewind.open(app, 3))
        assertFalse("4K does not fit in the old one", Rewind.open(app, 3) === Rewind.open(app, 3, Quality.Uhd))
        assertEquals("one file at a time", 1, app.cacheDir.list()!!.count { it.startsWith("rewind") })
    }

    @Test fun goesRoundWithoutMixingUpParts() {
        val sizes = Random(1).let { r -> List(5000) { 20 + r.nextInt(900) } }
        val rewind = Rewind(file, 60_000)
        for (n in 0 until 5000 step 50) {
            rewind.film(n, 50, size = { sizes[it] })
            val last = rewind.last()
            for (part in last) {
                val i = (part.wallMs / 100).toInt()
                assertArrayEquals(content(i, if (part.video) sizes[i] else 7), rewind.read(part))
            }
            assertEquals("nothing missing in between", last.count { it.video }, ((last.last().wallMs - last.first().wallMs) / 100).toInt() + 1)
        }
        assertTrue("stays small", file.length() <= 60_000)
        assertTrue("uses its space", rewind.last().sumOf { it.size } > 50_000)
    }

    @Test fun footageSurvivesACameraRestartWithoutAGap() {
        val rewind = Rewind(file, 10_000_000)
        rewind.film(0, 100)
        rewind.resume(now = 100 * 100L + 60_000) // a minute in another app, and the clock of the camera starts again
        rewind.film(0, 50, clockUs = 777 * SECOND, wallMs = 70_000)
        val video = rewind.last().filter { it.video }
        assertEquals(150, video.size)
        assertTrue(video.zipWithNext().all { (a, b) -> b.timeUs - a.timeUs in 1..150_000 })
        rewind.resume(now = 70_000 + 11 * 60_000L)
        assertEquals("too old to be the climb just missed", 0, rewind.last().size)
    }

    @Test fun freezesWhileTheUserDecides() {
        val rewind = Rewind(file, 10_000_000)
        rewind.film(0, 100)
        rewind.hold(true)
        val before = rewind.last().last().wallMs
        rewind.film(100, 52) // the menu is open for 5 seconds
        assertEquals("the footage ends when the button was pressed", before, rewind.last().last().wallMs)
        rewind.hold(false)
        rewind.film(152, 50)
        val after = rewind.last().first { it.wallMs > before }
        assertTrue("goes on with a key picture", after.key && after.video)
        assertEquals(15_500L, after.wallMs)
        assertTrue(rewind.last().filter { it.video }.zipWithNext().all { (a, b) -> b.timeUs - a.timeUs in 1..150_000 })
    }

    @Test fun canBeReadWhileTheCameraGoesOn() {
        val rewind = Rewind(file, 100_000)
        rewind.film(0, 1000)
        var stop = false
        val camera = thread { var n = 1000; while (!stop) { rewind.film(n, 1); n++ } }
        try {
            repeat(200) {
                for (part in rewind.last()) rewind.read(part)?.let { data ->
                    assertArrayEquals(content((part.wallMs / 100).toInt(), if (part.video) 100 else 7), data)
                }
            }
        } finally { stop = true; camera.join() }
    }

    @Test fun aFullPhoneDoesNotStopTheFilming() {
        val rewind = Rewind(file, 1000)
        rewind.film(0, 10)
        rewind.close()
        rewind.film(10, 10) // no exception
        assertEquals(0, rewind.last().size)
        assertFalse(file.exists())
    }

    @Test fun missedClimbBecomesAClip() {
        assertNull("nothing filmed yet", Rewind(file, 1000).saveTo(File(folder.root, "none.mp4")))
        val rewind = Rewind.open(app, 2)!!
        val format = MediaFormat.createVideoFormat("video/hevc", 1920, 1080).apply { setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(1, 2, 3))) }
        rewind.setVideoFormat(format)
        rewind.film(0, 300, wallMs = System.currentTimeMillis() - 30_000)
        rewind.setVideoFormat(MediaFormat.createVideoFormat("video/hevc", 1920, 1080).apply { setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(1, 2, 3))) })
        assertEquals("the same encoder again keeps the footage", 29_900.0, rewind.lengthMs().toDouble(), 100.0)
        val saved = rewind.saveTo(File(folder.root, "saved.mp4"))!!
        assertEquals(29.9, (saved.endUs - saved.startUs) / 1e6, .1)
        assertTrue(saved.file.length() > 0)
        rewind.setVideoFormat(MediaFormat.createVideoFormat("video/hevc", 1920, 1080).apply { setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(9))) })
        assertEquals("another setup can't be mixed in", 0L, rewind.lengthMs())
        Rewind.rest()
        Rewind.tidy(app)
        assertNotNull("still in use, so it is not tidied away", Rewind.open(app, 2))
        assertTrue(File(app.cacheDir, "rewind.bin").exists())
        RecordController(app, 1).run { assertNull("no camera yet", rewindMs()); rescue(Kind.SEND); assertFalse(state.value.rescuing) }
    }
}
