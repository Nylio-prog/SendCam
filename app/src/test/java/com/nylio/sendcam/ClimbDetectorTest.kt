package com.nylio.sendcam

import com.nylio.sendcam.detect.Climb
import com.nylio.sendcam.detect.ClimbDetector
import com.nylio.sendcam.detect.Event
import com.nylio.sendcam.detect.Person
import com.nylio.sendcam.detect.Pt
import com.nylio.sendcam.detect.Result
import com.nylio.sendcam.detect.Route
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
    private val route = Route(listOf(Pt(.3f, .6f)), listOf(Pt(.6f, .1f)), .9f)

    private fun person(hands: Pt, hip: Pt, feet: Pt) = Person(List(33) { if (it in 15..20) hands else if (it in 27..32) feet else hip })
    private val ready = person(Pt(.3f, .6f), Pt(.3f, .75f), Pt(.3f, .95f))
    private val onWall = person(Pt(.3f, .6f), Pt(.3f, .7f), Pt(.3f, .85f))
    private val middle = person(Pt(.45f, .35f), Pt(.45f, .5f), Pt(.45f, .65f))
    private val top = person(Pt(.6f, .1f), Pt(.6f, .3f), Pt(.6f, .45f))
    private val fallen = person(Pt(.45f, .6f), Pt(.45f, .7f), Pt(.45f, .95f))
    private val passerBy = person(Pt(.8f, .75f), Pt(.8f, .75f), Pt(.8f, .95f))

    private fun play(vararg parts: Pair<Int, List<Person>>): List<Climb> {
        val frames = parts.flatMap { (s, people) -> List(s * 10) { people } }
        return run(ClimbDetector(route), frames.asSequence().mapIndexed { i, p -> i / 10.0 to p })
    }

    @Test fun send() {
        val c = play(3 to listOf(ready), 2 to listOf(onWall), 5 to listOf(middle), 3 to listOf(top)).single()
        assertEquals(3.0, c.start, .01)
        assertEquals(10.0, c.end, .01)
        assertEquals(Result.SEND, c.result)
    }

    @Test fun severalTries() {
        val one = arrayOf(3 to listOf(ready), 2 to listOf(onWall), 3 to listOf(middle), 3 to listOf(fallen))
        val c = play(*one, *one, 3 to listOf(ready), 2 to listOf(onWall), 3 to listOf(middle), 3 to listOf(top))
        assertEquals(listOf(Result.ATTEMPT, Result.ATTEMPT, Result.SEND), c.map { it.result })
    }

    @Test fun waitingAndPassersByDoNotStart() {
        assertTrue(play(20 to listOf(ready)).isEmpty())
        assertTrue(play(20 to listOf(passerBy)).isEmpty())
    }

    @Test fun hiddenClimberKeepsFilming() {
        val c = play(1 to listOf(ready), 2 to listOf(onWall), 1 to listOf(middle), 6 to listOf(passerBy), 2 to listOf(middle), 3 to listOf(top))
        assertEquals(Result.SEND, c.single().result)
    }

    /** Same results as the Python prototype on real recordings. The files are local, see prototype/export_parity.py. */
    @Test fun sameAsPrototype() {
        val files = File("../data/parity").listFiles()?.filter { it.extension == "csv" }.orEmpty()
        assumeTrue("no recordings", files.isNotEmpty())
        for (f in files) {
            val lines = f.readLines()
            val r = lines[0].split(",").map { it.toFloat() }
            val rt = Route(r.subList(4, r.size).chunked(2).map { Pt(it[0], it[1]) }, listOf(Pt(r[0], r[1])), r[2])
            val want = lines[1].split(";").filter { it.isNotBlank() }
            val frames = lines.drop(2).groupBy { it.substringBefore(",") }.map { (t, rows) ->
                t.toDouble() to rows.mapNotNull { row ->
                    row.split(",").drop(1).takeIf { it.size == 66 }?.map { it.toFloat() }?.chunked(2)?.let { p -> Person(p.map { Pt(it[0], it[1]) }) }
                }
            }
            val got = run(ClimbDetector(rt, r[3]), frames.asSequence()).map { "%.1f %.1f %s".format(java.util.Locale.ROOT, it.start, it.end, it.result) }
            assertEquals(f.name, want, got)
        }
    }
}
