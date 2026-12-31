package com.nylio.sendcam

import com.nylio.sendcam.detect.Body
import com.nylio.sendcam.detect.Box
import com.nylio.sendcam.detect.Picture
import com.nylio.sendcam.detect.PoseImage
import com.nylio.sendcam.detect.RtmPose
import com.nylio.sendcam.detect.Tracker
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
        val model = File("src/main/assets/rtmpose_m_feet.onnx")
        val files = File("../data/parity/tracker").listFiles { f -> f.extension == "txt" }.orEmpty()
        assumeTrue("no pictures", files.isNotEmpty() && model.exists())
        RtmPose(RandomAccessFile(model, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }).use { pose ->
            for (f in files) File(f.path.replace(".txt", ".rgb")).inputStream().buffered().use { rgb ->
                fun rows(s: String) = s.split(";").filter { it.isNotBlank() }.map { r -> r.split(" ").map { it.toFloat() } }
                var people: List<Box>? = null
                val tracker = Tracker(pose::find) { people!!.also { people = null } }
                val off = mutableListOf<Float>()
                f.readLines().forEachIndexed { n, line ->
                    val (size, asked, want) = line.split("|")
                    val (w, h) = size.split(" ").map { it.toInt() }
                    val bytes = rgb.readNBytes(w * h * 3)
                    people = if (asked == "none") null else rows(asked).map { Box(it[0], it[1], it[2], it[3]) }
                    val got = tracker.find(Picture(w, h, IntArray(w * h) { i -> (bytes[3 * i].toInt() and 255 shl 16) or (bytes[3 * i + 1].toInt() and 255 shl 8) or (bytes[3 * i + 2].toInt() and 255) }))
                    assertEquals("${f.name} $n: looked for people", null, people)
                    val bodies = rows(want)
                    assertEquals("${f.name} $n", bodies.size, got.size)
                    for ((a, b) in bodies.zip(got)) for (i in Body.TRUNK_AND_LIMBS) if (a[3 * i + 2] > .5f) off += maxOf(abs(a[3 * i] - b.x[i]), abs(a[3 * i + 1] - b.y[i]))
                }
                off.sort()
                println("${f.name}: ${off.size} points, median ${off[off.size / 2]} pixels off, 99% ${off[off.size * 99 / 100]}")
                assertTrue(off.size > 200 && off[off.size / 2] < 1 && off[off.size * 95 / 100] < 4)
            }
        }
    }
}
