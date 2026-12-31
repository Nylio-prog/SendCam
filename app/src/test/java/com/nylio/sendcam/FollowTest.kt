package com.nylio.sendcam

import com.nylio.sendcam.data.CROP_HEIGHT
import com.nylio.sendcam.data.CropPath
import com.nylio.sendcam.data.FollowCrop
import com.nylio.sendcam.data.follow
import com.nylio.sendcam.detect.ClimbDetector
import com.nylio.sendcam.detect.Event
import com.nylio.sendcam.detect.Person
import com.nylio.sendcam.detect.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/** The crop that moves with the climber. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // for real matrices
@Config(sdk = [34], application = android.app.Application::class)
class FollowTest {
    private fun person(x: Float, y: Float, reach: Float = .15f) = Person(List(33) { Pt(x, when (it) { 11, 12 -> y - .08f; 15, 16 -> y - reach; in 27..32 -> y + reach; else -> y }) })

    /** 5 s on the ground, 10 s up, 5 s at the top, then the fall. */
    private fun climb(second: Double) = when {
        second < 5 -> .75f
        second < 15 -> .75f - .05f * (second - 5).toFloat()
        second < 20 -> .25f
        else -> .75f
    }

    private fun looks(x: (Double) -> Float = { .5f }, y: (Double) -> Float = ::climb) = List(250) { it * 100L to person(x(it / 10.0), y(it / 10.0)) }

    @Test fun goesUpWithTheClimberAndStaysInThePicture() {
        val path = follow(looks(), 1f)!!
        val lowest = 1 - CROP_HEIGHT / 2
        assertEquals(1f, path.zoom)
        assertEquals("at the bottom", lowest, path.at(0).y, .01f)
        assertEquals("at the top", CROP_HEIGHT / 2, path.at(17_500).y, .01f)
        assertEquals("back down", lowest, path.at(24_900).y, .01f)
        for (ms in 0L..25_000L step 100) {
            val p = path.at(ms)
            assertEquals("full width", .5f, p.x, .001f)
            assertTrue(p.y in CROP_HEIGHT / 2 - .001f..lowest + .001f)
            assertTrue("a jump at $ms", abs(path.at(ms + 100).y - p.y) < .035f)
        }
    }

    @Test fun ignoresSmallMovementsAndWrongPoses() {
        val path = follow(looks(y = { if (it.toInt() == 7 && it % 1 < .15) .1f else .5f + .02f * (it.toInt() % 2) }), 1f)!!
        val all = (0L..24_900L step 100).map { path.at(it).y }
        assertTrue("moved by ${all.max() - all.min()}", all.max() - all.min() < .01f)
    }

    @Test fun zoomsInOnlyWhileTheClimberFits() {
        val small = follow(looks({ .3f + .02f * it.toFloat() }, { .5f }), 1.25f)!!
        assertEquals(1.25f, small.zoom)
        assertEquals(.4f, small.width / 2, .001f)
        assertTrue("sideways too", small.at(24_000).x > small.at(0).x + .1f)
        assertEquals("a climber as tall as the crop", 1f, follow(List(250) { it * 100L to person(.5f, .5f, .33f) }, 1.25f)!!.zoom)
        val near = List(250) { it * 100L to person(.5f, .5f, if (it < 200) .15f else .4f) } // walks up to the phone afterwards
        assertEquals(listOf(1f, 1.25f), listOf(follow(near, 1.25f)!!.zoom, follow(near, 1.25f, 0L..19_000L)!!.zoom))
    }

    @Test fun hiddenClimber() {
        val hidden = looks().map { (ms, p) -> ms to p.takeIf { ms !in 8000..11_000 } }
        assertEquals(follow(looks(), 1f)!!.at(9_500).y, follow(hidden, 1f)!!.at(9_500).y, .03f)
        assertNull(follow(List(250) { it * 100L to null }, 1f))
        assertNull(follow(emptyList(), 1f))
    }

    @Test fun isKeptInAFile() {
        val file = File.createTempFile("climb", ".path")
        val path = follow(looks(), 1.25f)!!
        path.write(file)
        val read = CropPath.read(file)!!
        assertEquals(path.zoom, read.zoom)
        for (ms in listOf(0L, 7_050L, 21_000L, 99_000L)) assertEquals(path.at(ms).y, read.at(ms).y, .0002f)
        assertEquals("the first 6 s were cut off", path.at(9_000).y, read.shifted(-6_000).at(3_000).y, .0002f)
        file.writeText("broken")
        assertNull(CropPath.read(file))
        file.delete()
        assertNull(CropPath.read(file))
    }

    /** What the export does with each picture: the corners of the crop must land in the corners of the post. */
    @Test fun exportShowsTheCrop() {
        for (zoom in listOf(1f, 1.25f)) {
            val path = follow(looks({ .3f + .02f * it.toFloat() }, { .6f - .01f * it.toFloat() }), zoom)!!
            val crop = FollowCrop(path, 4_000)
            crop.configure(1080, 1920).let { assertEquals(1080 / zoom, it.width.toFloat(), 1f); assertEquals(1350 / zoom, it.height.toFloat(), 1f) }
            for (second in 0..15) {
                val middle = path.at(4_000 + second * 1000L)
                fun corner(x: Float, y: Float) = floatArrayOf(2 * x - 1, 1 - 2 * y) // as the graphics card counts
                val points = corner(middle.x - path.width / 2, middle.y - path.height / 2) + corner(middle.x + path.width / 2, middle.y + path.height / 2)
                crop.getMatrix(second * 1_000_000L).mapPoints(points)
                points.zip(floatArrayOf(-1f, 1f, 1f, -1f)).forEach { (got, want) -> assertEquals(want, got, .001f) }
            }
        }
    }

    /** On real recordings, if there are any on this PC (not in git). The paths go to app/build/follow. */
    @Test fun keepsRealClimbersInThePicture() {
        val files = File("../data/parity").listFiles { f -> f.name.endsWith("_rtm.csv") }.orEmpty().sorted()
        assumeTrue("no recordings", files.isNotEmpty())
        val out = File("build/follow").apply { mkdirs() }
        for (f in files) for (most in listOf(1f, 1.25f)) {
            val d = ClimbDetector()
            val spans = mutableListOf<Pair<Double, Double>>()
            val looks = f.readLines().drop(1).groupBy { it.substringBefore(",") }.map { (t, rows) ->
                val people = rows.mapNotNull { r -> r.split(",").drop(1).takeIf { it.size == 66 }?.map { it.toFloat() }?.chunked(2)?.let { p -> Person(p.map { Pt(it[0], it[1]) }) } }
                if (d.step(t.toDouble(), people) == Event.END) d.nextClimb().let { spans += it.start - 1.5 to it.end + 1 }
                (t.toDouble() * 1000).toLong() to d.climber
            }
            d.stop()
            if (d.climb != null) d.nextClimb().let { spans += it.start - 1.5 to it.end + 1 }
            val path = follow(looks, most, spans.minOf { (it.first * 1000).toLong() }..spans.maxOf { (it.second * 1000).toLong() }) ?: continue
            path.write(File(out, "${f.name.removeSuffix("_rtm.csv")}_$most.csv"))
            val climbing = looks.filter { (ms, p) -> p != null && spans.any { ms / 1000.0 in it.first..it.second } }
            val whole = climbing.count { (ms, p) ->
                val m = path.at(ms)
                listOf(11, 12, 15, 16, 23, 24, 27, 28).all { abs(p!!.points[it].y - m.y) <= path.height / 2 && abs(p.points[it].x - m.x) <= path.width / 2 }
            }
            val all = climbing.map { path.at(it.first).y }
            val fastest = climbing.maxOfOrNull { (ms, _) -> abs(path.at(ms + 500).y - path.at(ms - 500).y) } ?: 0f
            println("FOLLOW %s most %.2f: zoom %.2f, whole body in %.1f%%, moves %.2f, fastest %.2f a second".format(f.name, most, path.zoom, 100.0 * whole / maxOf(1, climbing.size), (all.maxOrNull() ?: 0f) - (all.minOrNull() ?: 0f), fastest))
            assertTrue("${f.name}: $whole of ${climbing.size}", whole >= .9 * climbing.size)
        }
    }
}
