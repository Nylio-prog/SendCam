package com.nylio.sendcam

import com.nylio.sendcam.detect.Climb
import com.nylio.sendcam.detect.ClimbDetector
import com.nylio.sendcam.detect.Event
import com.nylio.sendcam.detect.Part
import com.nylio.sendcam.detect.Person
import com.nylio.sendcam.detect.Pt
import com.nylio.sendcam.detect.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

private fun run(d: ClimbDetector, frames: Sequence<Pair<Double, List<Person>>>): List<Climb> {
    val climbs = mutableListOf<Climb>()
    for ((t, people) in frames) if (d.step(t, people) == Event.END) climbs += d.nextClimb()
    d.stop()
    if (d.climb != null) climbs += d.nextClimb()
    return climbs
}

class ClimbDetectorTest {
    /** feet: distance below the hips. */
    private fun person(x: Float, hips: Float, feet: Float, hands: Float, torso: Float = .1f) = Person(
        List(33) { Pt(x, when (it) { 11, 12 -> hips - torso; in 15..20 -> hands; in 25..32 -> hips + feet; else -> hips }) },
    )
    private val standing = person(.4f, .67f, .16f, .62f)
    private val pulledOn = person(.4f, .68f, .05f, .6f)
    private val middle = person(.45f, .5f, .1f, .38f)
    private val top = person(.5f, .32f, .12f, .18f)
    private val fallen = person(.5f, .68f, .22f, .75f, .14f) // lands closer to the phone

    private fun play(vararg parts: Pair<Double, Person?>): List<Climb> {
        val frames = parts.flatMap { (s, p) -> List((s * 10).toInt()) { listOfNotNull(p) } }
        return run(ClimbDetector(), frames.asSequence().mapIndexed { i, p -> i / 10.0 to p })
    }

    private val up = arrayOf(3.0 to standing, 2.0 to pulledOn, 3.0 to middle)

    @Test fun send() {
        val c = play(*up, 2.0 to top, 3.0 to middle, 3.0 to standing).single() // climbs down after the top
        assertEquals(3.0, c.start, .11)
        assertEquals(8.0, c.topAt, .01)
        assertEquals(13.0, c.end, .01)
        assertEquals(Result.SEND, c.result)
    }

    @Test fun sendKnowsWhenTheClimberLetsGo() {
        for (after in listOf(arrayOf(3.0 to middle, 3.0 to standing), arrayOf(2.0 to fallen), arrayOf(0.6 to null, 2.0 to fallen))) {
            assertEquals(11.9, play(*up, 4.0 to top, *after).single().letGo, .01)
        }
        assertTrue("the recording stops at the top", play(*up, 4.0 to top).single().letGo.isNaN())
    }

    @Test fun fallEndsAtTheFirstContact() {
        val onTheBack = person(.5f, .76f, -.12f, .7f)
        assertEquals(8.0, play(*up, 0.4 to fallen, 2.0 to onTheBack, 3.0 to standing).single().end, .01)
        assertEquals(8.0, play(*up, 0.4 to fallen, 12.0 to null).single().end, .01) // out of the picture
    }

    @Test fun looksCloselyOnlyWhereTheClimberJustWas() {
        val d = ClimbDetector()
        assertEquals(null, d.focus(0.0, false, 360, 640)) // nobody was seen yet
        d.focus(0.1, true, 360, 640)
        d.step(0.1, listOf(person(.9f, .5f, .1f, .4f)))
        assertEquals(null, d.focus(0.2, true, 360, 640))
        assertEquals(Part(0, 140, 360), d.focus(0.5, false, 360, 640)) // as wide as the picture
        d.focus(2.0, true, 360, 640)
        d.step(2.0, listOf(person(.9f, .9f, .1f, .8f, .05f)))
        assertEquals(Part(104, 384, 256), d.focus(2.1, false, 360, 640)) // stays inside the picture
        assertEquals(null, d.focus(3.1, false, 360, 640)) // too long ago
    }

    @Test fun severalTries() {
        val c = play(*up, 2.0 to fallen, *up, 2.0 to fallen, *up, 2.0 to top, 2.0 to fallen)
        assertEquals(listOf(Result.ATTEMPT, Result.ATTEMPT, Result.SEND), c.map { it.result })
        assertEquals(listOf(3.0, 13.0, 23.0), c.map { Math.round(it.start).toDouble() })
    }

    @Test fun touchingTheTopIsNoSend() = assertEquals(Result.ATTEMPT, play(*up, 0.3 to top, 2.0 to fallen).single().result)

    @Test fun standingAndWalkingDoNotStart() {
        assertTrue(play(20.0 to standing).isEmpty())
        // walks from the phone to the wall: gets smaller, the feet rise in the picture but the hips hardly do
        val walk = (0..20).map { i -> 0.1 to Person(List(33) { k -> val s = 1.5f - .5f * i / 20; Pt(.4f, when (k) { 11, 12 -> .67f - .1f * s; in 15..20 -> .7f; in 25..32 -> .67f + .16f * s; else -> .67f }) }) }
        assertTrue(play(2.0 to walk.first().second, *walk.toTypedArray(), 5.0 to standing).isEmpty())
    }

    @Test fun hiddenClimberKeepsFilming() {
        assertEquals(Result.SEND, play(*up, 6.0 to null, 1.0 to middle, 2.0 to top, 2.0 to fallen).single().result)
    }

    @Test fun someoneElseOnTheWallDoesNotStart() = assertTrue(play(10.0 to middle, 5.0 to top, 5.0 to middle).isEmpty())

    /** Same results as the Python prototype on real recordings. The files are local, see prototype/export_parity.py. */
    @Test fun sameAsPrototype() {
        val files = File("../data/parity").listFiles()?.filter { it.extension == "csv" }.orEmpty()
        assumeTrue("no recordings", files.isNotEmpty())
        for (f in files) {
            val lines = f.readLines()
            val want = lines[0].split(";").filter { it.isNotBlank() }
            val frames = lines.drop(1).groupBy { it.substringBefore(",") }.map { (t, rows) ->
                t.toDouble() to rows.mapNotNull { row ->
                    row.split(",").drop(1).takeIf { it.size == 66 }?.map { it.toFloat() }?.chunked(2)?.let { p -> Person(p.map { Pt(it[0], it[1]) }) }
                }
            }
            val got = run(ClimbDetector(), frames.asSequence()).map { "%.1f %.1f %s %.2f %.1f".format(java.util.Locale.ROOT, it.start, it.end, it.result, it.topY, if (it.letGo.isNaN()) -1.0 else it.letGo) }
            assertEquals(f.name, want, got)
        }
    }
}
