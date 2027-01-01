package com.nylio.sendcam

import com.nylio.sendcam.data.Kind
import android.app.Application
import com.nylio.sendcam.data.Choice
import com.nylio.sendcam.data.Cut
import com.nylio.sendcam.data.Decision
import com.nylio.sendcam.data.Habits
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.Look
import com.nylio.sendcam.data.decision
import com.nylio.sendcam.detect.Climb
import com.nylio.sendcam.detect.Person
import com.nylio.sendcam.detect.Pt
import com.nylio.sendcam.detect.Result
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.GZIPInputStream

/** Learning from the user how clips should be trimmed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HabitsTest {
    private val app = RuntimeEnvironment.getApplication().also { // without copies to the gallery
        it.getSharedPreferences("settings", 0).edit().putString("album_sends", "").putString("album_attempts", "").commit()
    }
    private val library = Library(app)
    private val session = library.newSession()

    /** Climbs from 8 to 20 s. A send lets go of the top at 19 s. */
    private fun made(send: Boolean) = Decision(8000, 20_000, if (send) 19_000 else null, 17_000, if (send) Result.SEND else Result.ATTEMPT, 6500, if (send) 20_000 else 21_500)
    private val someone = Person(List(33) { Pt(.5f, it / 100f) })

    private fun film(send: Boolean = false): Long {
        val m = made(send)
        val file = File(library.folder, "${System.nanoTime()}.mp4").apply { writeText("video") }
        val id = library.addClip(session, file, 1000, 23_000, m.fromMs, m.toMs, if (send) Kind.SEND else Kind.ATTEMPT)
        done(library.remember(id, m, listOf(Look(0, emptyList()), Look(100, listOf(someone, someone)))))
        return id
    }
    private fun done(job: Job) = runBlocking { job.join() }
    private fun trim(id: Long, from: Long, to: Long) = done(library.setCut(id, from, to, .5f))
    private fun clip(id: Long) = library.sessions.value!!.flatMap { it.clips }.single { it.id == id }
    private fun list() = File(library.moves, "climbs.csv").readLines().drop(1)
    private fun moves() = library.moves.list()!!.filter { it.endsWith(".gz") }.sorted()

    private fun climb(end: Double, top: Double = Double.NaN, letGo: Double = Double.NaN, result: Result = Result.SEND) =
        Climb(8.0, .8).apply { this.end = end; topAt = top; this.letGo = letGo; this.result = result }

    @Test fun usualTrims() {
        val h = Habits()
        assertEquals(6.5 to 21.5, h.trim(climb(20.0, 15.0, result = Result.ATTEMPT)))
        assertEquals("1 s after letting go", 6.5 to 20.0, h.trim(climb(25.0, 15.0, 19.0)))
        assertEquals("drops: the landing is shown", 6.5 to 20.75, h.trim(climb(20.25, 15.0, 19.0)))
        assertEquals("the user wants it to end at the top", 18.0, Habits(afterTop = -1.0).trim(climb(20.25, 15.0, 19.0)).second, 0.0)
        assertEquals("not seen leaving the top", 6.5 to 19.0, h.trim(climb(25.0, 15.0)))
        assertEquals("the recording stopped at the top", 6.5 to 17.5, h.trim(climb(16.0, 15.0)))
        assertEquals("never before the top", 15.5, Habits(afterTop = -5.0).trim(climb(25.0, 15.0, 17.0)).second, 0.0)
    }

    @Test fun learnsOnlyAfterFiveClipsAndFromTheLastOnes() {
        fun choices(n: Int, before: Long) = List(n) { Choice(made(false), 8000 - before, 21_500, false) }
        assertEquals(Habits(), Habits.learn(choices(4, 2500)))
        assertEquals(Habits(before = 2.5), Habits.learn(choices(5, 2500)))
        assertEquals("one odd trim changes nothing", 2.5, Habits.learn(choices(1, 7000) + choices(5, 2500)).before, 0.0)
        assertEquals("newest first", 1.0, Habits.learn(choices(20, 1000) + choices(300, 3000)).before, 0.0)
        assertEquals("within limits", 3.0, Habits.learn(choices(9, 7000)).before, 0.0)
        assertEquals("the start was found too late", Habits(), Habits.learn(choices(9, 8000)))
        assertEquals("within limits", 0.0, Habits.learn(choices(9, -4000)).before, 0.0)
    }

    @Test fun trimsTeachTheApp() {
        repeat(5) { trim(film(send = true), 5000, 18_000) } // 3 s before, and it stops 1 s before letting go
        assertEquals(Habits(before = 3.0, afterTop = -1.0), library.habits)
        repeat(5) { trim(film(), 5000, 20_500) }
        repeat(20) { done(library.setSaved(film(), "content://x")) } // left as they are: nothing to learn
        assertEquals(Habits(before = 3.0, after = .5, afterTop = -1.0), library.habits)
        val again = Library(app) // the next start of the app
        while (again.habits == Habits()) Thread.sleep(5)
        assertEquals(library.habits, again.habits)
    }

    @Test fun onlyChosenTrimsCount() {
        repeat(9) { film() }
        val id = film()
        trim(id, 6500, 21_500) // only the 4:5 crop moved
        assertTrue(list().all { it.endsWith(",0") })
        done(library.setSaved(id, "content://x")) // posted as it is
        assertEquals(1, list().count { !it.endsWith(",0") })
        assertEquals(Habits(), library.habits)
    }

    @Test fun switchingSendAndAttemptIsKept() {
        val id = film()
        assertTrue(list().single().endsWith(",ATTEMPT,6500,21500,6500,21500,0,0"))
        done(library.setKind(listOf(id), Kind.SEND))
        assertTrue(list().single().endsWith(",ATTEMPT,6500,21500,6500,21500,1,0"))
        trim(id, 5000, 19_000)
        assertTrue(list().single().endsWith(",ATTEMPT,6500,21500,5000,19000,1,1"))
    }

    @Test fun timesStayRightAfterTheRestIsDeleted() {
        val id = film()
        trim(id, 5000, 20_500)
        repeat(2) { // the new file begins 300 ms before the trim, and later 500 ms before
            assertTrue(runBlocking { library.cut(clip(id)) { _, to, start, end -> to.writeText("short"); Cut(300L + 200 * it, end - start + 500) } })
            assertTrue(list().single().contains(",5000,20500,0,"))
        }
        trim(id, 1500, 10_000) // 1 s later than now
        assertTrue(list().single().contains(",6000,14500,0,"))
    }

    @Test fun deletedClips() {
        val old = film(); val unwanted = film()
        trim(old, 5000, 20_500); trim(unwanted, 5000, 20_500)
        assertEquals(2, moves().size)
        done(library.deleteClips(listOf(clip(unwanted))))
        assertEquals("deleted by the user: the movements go", listOf("1.csv.gz"), moves())
        done(library.run { setDeletesAttempts(true); deleteOldAttempts(System.currentTimeMillis() + 25 * 3_600_000L) })
        assertTrue(library.sessions.value!!.single().clips.isEmpty())
        assertEquals("deleted after 24 hours: they stay", listOf("1.csv.gz"), moves())
        assertEquals(2, list().count { it.contains(",5000,20500,0,") })
        val next = film() // may get the number of a deleted clip, but is another climb
        trim(next, 7000, 21_000)
        assertEquals(1, list().count { it.contains(",7000,21000,0,") })
        assertEquals(2, list().count { it.contains(",5000,20500,0,") })
    }

    @Test fun movementsAreSmallAndLimited() {
        val m = made(false)
        done(library.remember(1, m, List(600) { t -> Look(t * 100L, listOf(Person(List(33) { Pt((Math.random() * .02 + .4).toFloat(), (Math.random() * .02 + it / 50.0).toFloat()) }))) }))
        val bytes = File(library.moves, "1.csv.gz").length()
        assertTrue("$bytes bytes for a minute", bytes < 60_000)
        repeat(503) { film() }
        assertEquals(500, moves().size)
        assertFalse("1.csv.gz" in moves())
        assertEquals(500, list().size)
    }

    @Test fun movementsOfThePeople() {
        film()
        val lines = GZIPInputStream(File(library.moves, "1.csv.gz").inputStream()).bufferedReader().readLines()
        assertEquals(3, lines.size)
        assertEquals("0", lines[0])
        assertEquals("100,5000,1100,5000,1200,5000,1500,5000,1600,5000,2300,5000,2400,5000,2700,5000,2800,5000,2900,5000,3000,5000,3100,5000,3200", lines[1])
    }

    @Test fun timesAreCountedFromTheFile() {
        assertEquals(Decision(8000, 20_000, 19_000, 15_000, Result.SEND, 1, 2), decision(Climb(108.0, .8).apply { end = 120.0; topAt = 115.0; letGo = 119.0; result = Result.SEND }, 100.0, 1, 2))
        assertEquals(null, decision(climb(20.0), 0.0, 1, 2).letGoMs)
    }
}
