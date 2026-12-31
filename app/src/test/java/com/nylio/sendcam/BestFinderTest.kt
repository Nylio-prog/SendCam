package com.nylio.sendcam

import android.app.Application
import android.graphics.Bitmap
import com.nylio.sendcam.detect.BestFinder
import com.nylio.sendcam.detect.PeopleFinder
import com.nylio.sendcam.detect.Person
import com.nylio.sendcam.detect.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app must go on filming on a phone where RTMPose does not run or is too slow. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BestFinderTest {
    private var now = 0L
    private val picture = Bitmap.createBitmap(36, 64, Bitmap.Config.ARGB_8888)

    private inner class Fake(val x: Float, val ms: () -> Long, val fails: () -> Boolean = { false }) : PeopleFinder {
        var closed = false
        override fun find(picture: Bitmap, timeMs: Long): List<Person> {
            now += ms() * 1_000_000
            if (fails()) throw IllegalStateException()
            return listOf(Person(listOf(Pt(x, 0f))))
        }
        override fun close() { closed = true }
    }
    private fun BestFinder.who() = find(picture, 0).single().points[0].x
    private val lighter = Fake(2f, { 30 })

    @Test fun staysWhenFastEnough() {
        var n = 0
        val f = BestFinder({ Fake(1f, { if (n++ % 3 == 0) 400 else 60 }) }, { lighter }, { now }) // slow now and then
        repeat(500) { assertEquals(1f, f.who()) }
    }

    @Test fun changesWhenTooSlow() {
        val slow = Fake(1f, { 200 })
        val f = BestFinder({ slow }, { lighter }, { now })
        repeat(40) { assertEquals(1f, f.who()) }
        repeat(100) { assertEquals(2f, f.who()) }
        assertTrue(slow.closed)
    }

    @Test fun changesWhenItDoesNotStartOrFails() {
        assertEquals(2f, BestFinder({ throw UnsatisfiedLinkError() }, { lighter }, { now }).who())
        var n = 0
        val f = BestFinder({ Fake(1f, { 50 }, { n++ == 3 }) }, { lighter }, { now })
        assertEquals(listOf(1f, 1f, 1f, 2f, 2f), List(5) { f.who() })
    }
}
