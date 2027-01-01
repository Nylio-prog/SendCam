package com.nylio.sendcam

import com.nylio.sendcam.detect.Body
import com.nylio.sendcam.detect.Box
import com.nylio.sendcam.detect.Pace
import com.nylio.sendcam.detect.Picture
import com.nylio.sendcam.detect.PoseImage
import com.nylio.sendcam.detect.RtmPose
import com.nylio.sendcam.detect.Tracker
import com.nylio.sendcam.detect.Yolox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.hypot

class TrackerTest {
    private val picture = Picture(360, 640, IntArray(0))

    /** A body of 40 x 100 pixels around here. */
    private fun body(x: Float, y: Float, sure: Float = .8f) = Body(FloatArray(26) { x - 20 + it % 2 * 40 }, FloatArray(26) { y - 50 + it * 4 }, FloatArray(26) { sure })
    private fun box(x: Float, y: Float) = Box(x - 20, y - 50, x + 20, y + 50)

    /** A world with people at these places. A pose is only right when its box is on somebody. */
    private inner class World(var people: List<Pair<Float, Float>>) {
        var found = 0
        var hidden = false // from the person finder
        val tracker = Tracker(
            { _, b ->
                val (x, y) = (b.left + b.right) / 2 to (b.top + b.bottom) / 2
                people.minByOrNull { hypot(it.first - x, it.second - y) }?.takeIf { hypot(it.first - x, it.second - y) < 30 }?.let { body(it.first, it.second) } ?: body(x, y, .1f)
            },
            { found++; if (hidden) emptyList() else people.map { box(it.first, it.second) } },
        )
        fun find() = tracker.find(picture).map { (it.box!!.left + it.box!!.right) / 2 to (it.box!!.top + it.box!!.bottom) / 2 }
    }

    @Test fun looksForPeopleOnlyNowAndThen() {
        val w = World(listOf(100f to 300f))
        repeat(30) { assertEquals(1, w.find().size) }
        assertEquals(3, w.found)
        w.people = emptyList()
        repeat(10) { assertTrue(w.find().isEmpty()) }
        assertEquals("nobody left: looks every time", 13, w.found)
    }

    @Test fun followsAFallThatGetsFaster() {
        val w = World(listOf(100f to 100f))
        w.find()
        w.hidden = true // the person finder does not help
        var y = 100f
        for (step in 1..8) {
            y += step * 8 // 64 pixels in the last picture: more than from where the climber was
            w.people = listOf(100f to y)
            assertEquals("step $step", y, w.find().single().second, 1f)
        }
    }

    @Test fun findsAClimberAgainWhoWasHiddenForAMoment() {
        val w = World(listOf(100f to 300f))
        w.find()
        w.hidden = true
        w.people = emptyList()
        repeat(4) { assertTrue(w.find().isEmpty()) }
        w.people = listOf(110f to 305f)
        assertEquals(1, w.find().size)
    }

    @Test fun followsOnlyTheClimber() {
        val w = World(listOf(100f to 300f, 250f to 300f))
        var looks = 0
        val tracker = Tracker({ p, b -> looks++; body((b.left + b.right) / 2, (b.top + b.bottom) / 2).also { assertEquals(360, p.width) } }, { w.found++; w.people.map { box(it.first, it.second) } })
        var climber = tracker.find(picture).last()
        looks = 0; w.found = 0
        repeat(30) { climber = tracker.find(picture, climber).single() }
        assertEquals("one look per picture, at one person", 30, looks)
        assertEquals(0, w.found)
        assertEquals(250f, (climber.box!!.left + climber.box!!.right) / 2, 1f)
        assertEquals("the others are found again", 2, generateSequence { tracker.find(picture) }.take(11).last().size)
    }

    @Test fun climberIsFoundAgainWhenLost() {
        val w = World(listOf(100f to 300f))
        val climber = w.tracker.find(picture).single()
        w.people = listOf(250f to 500f) // too fast to follow
        assertEquals(250f, w.tracker.find(picture, climber).single().box!!.let { (it.left + it.right) / 2 }, 1f)
    }

    private val dark = FloatArray(720) { 80f }
    private fun Pace.looks(from: Double, seconds: Int, climbing: Boolean, anyone: Boolean, light: (Int) -> FloatArray): Map<Pace.Do, Int> =
        (0 until seconds * 10).groupingBy { next(from + it / 10.0, light(it), climbing, anyone) }.eachCount()

    @Test fun looksLessWhenNothingHappens() {
        fun moving(i: Int) = dark.copyOf().also { it[300] = 80f + i % 7 * 20 }
        assertEquals("climbing: every picture", mapOf(Pace.Do.LOOK to 100), Pace().looks(0.0, 10, true, true, ::moving))
        Pace().looks(0.0, 10, false, true, ::moving).let { assertEquals("waiting: $it", 50f, it[Pace.Do.LOOK]!!.toFloat(), 1f) }
        Pace().looks(0.0, 10, false, false, ::moving).let { assertEquals("nobody there: $it", 20f, it[Pace.Do.LOOK]!!.toFloat(), 1f) }
        Pace().looks(0.0, 30, false, false) { dark }.let { assertEquals("nothing moves: $it", 10f, it[Pace.Do.LOOK]!!.toFloat(), 1f) }
        Pace().looks(0.0, 30, true, true) { dark }.let { assertEquals("hangs still: $it", 30f, it[Pace.Do.LOOK]!!.toFloat(), 2f) }
        Pace().looks(0.0, 30, false, false) { i -> FloatArray(720) { 80f + i } }.let { assertEquals("only the light changes: $it", 10f, it[Pace.Do.LOOK]!!.toFloat(), 1f) }
    }

    @Test fun seesSomebodyWhoComesIn() {
        val pace = Pace()
        pace.looks(0.0, 10, false, false) { dark }
        val come = dark.copyOf().also { it[10] = 95f }
        val seen = (0..9).first { pace.next(10 + it / 10.0, come, false, false) == Pace.Do.LOOK }
        assertTrue("after $seen pictures", seen <= 5)
    }

    @Test fun lightIsTheMeanOfEachPart() {
        val light = Pace.light(640, 360) { x, y -> if (x >= 630 && y >= 350) 200 else x / 18 }
        assertEquals(36 * 20, light.size)
        assertEquals(0f, light[0], 0f)
        assertEquals(5f, light[36 * 7 + 5], 0f)
        assertEquals("half of this part is bright", (5 * 200 + 4 * 35) / 9f, light.last(), 1f)
    }

    @Test fun nobodyIsFoundTwice() {
        val w = World(listOf(100f to 300f, 250f to 300f))
        repeat(12) { assertEquals(2, w.find().size) }
        w.people = listOf(170f to 300f) // both followed to the same body
        repeat(12) { assertTrue(w.find().size <= 1) }
    }

    @Test fun partOfThePictureKeepsColoursAndPlace() {
        val p = Picture(300, 300, IntArray(300 * 300) { val (x, y) = it % 300 to it / 300; (0xFF shl 24) or (x / 2 shl 16) or (y / 2 shl 8) or 7 })
        val out = FloatArray(3 * PoseImage.WIDTH * PoseImage.HEIGHT)
        PoseImage.fill(p, Box(110f, 100f, 190f, 200f), out) // 133 pixels high with what is around it
        fun at(color: Int, x: Int, y: Int) = out[color * PoseImage.WIDTH * PoseImage.HEIGHT + y * PoseImage.WIDTH + x] * floatArrayOf(58.395f, 57.12f, 57.375f)[color] + floatArrayOf(123.675f, 116.28f, 103.53f)[color]
        assertEquals("red grows to the right", 75f, at(0, 96, 128), 1f)
        assertEquals("green grows down", 75f, at(1, 96, 128), 1f)
        assertEquals(7f, at(2, 96, 128), .1f)
        assertEquals((150 - 133.3f / 2) / 2, at(1, 96, 0), 1f)
    }

    /** Same bodies as the Python prototype in real pictures, with the real model. Local files, see prototype/export_tracker.py. */
    @Test fun sameAsPrototype() {
        fun model(name: String) = File("src/main/assets/$name.onnx")
        fun open(name: String) = RandomAccessFile(model(name), "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }
        val files = File("../data/parity/tracker").listFiles { f -> f.extension == "txt" }.orEmpty()
        assumeTrue("no pictures", files.isNotEmpty() && model("rtmpose_m_feet").exists())
        RtmPose(open("rtmpose_m_feet")).use { pose -> Yolox(open("yolox_nano")).use { yolox ->
            for (f in files) File(f.path.replace(".txt", ".rgb")).inputStream().buffered().use { rgb ->
                fun rows(s: String) = s.split(";").filter { it.isNotBlank() }.map { r -> r.split(" ").map { it.toFloat() } }
                val tracker = Tracker(pose::find, yolox::find)
                val off = mutableListOf<Float>()
                var last = emptyList<Body>()
                f.readLines().forEachIndexed { n, line ->
                    val (size, want) = line.split("|")
                    val (w, h) = size.split(" ").map { it.toInt() }
                    val bytes = rgb.readNBytes(w * h * 3)
                    val got = tracker.find(Picture(w, h, IntArray(w * h) { i -> (bytes[3 * i].toInt() and 255 shl 16) or (bytes[3 * i + 1].toInt() and 255 shl 8) or (bytes[3 * i + 2].toInt() and 255) }), last.firstOrNull()?.takeIf { n >= 18 })
                    last = got
                    val bodies = rows(want)
                    assertEquals("${f.name} $n", bodies.size, got.size)
                    for ((a, b) in bodies.zip(got)) for (i in Body.TRUNK_AND_LIMBS) if (a[3 * i + 2] > .5f) off += maxOf(abs(a[3 * i] - b.x[i]), abs(a[3 * i + 1] - b.y[i]))
                }
                off.sort()
                println("${f.name}: ${off.size} points, median ${off[off.size / 2]} pixels off, 99% ${off[off.size * 99 / 100]}")
                assertTrue(off.size > 200 && off[off.size / 2] < 1 && off[off.size * 95 / 100] < 4)
            }
        } }
    }
}
