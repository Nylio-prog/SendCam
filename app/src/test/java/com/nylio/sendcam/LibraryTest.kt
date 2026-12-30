package com.nylio.sendcam

import com.nylio.sendcam.data.CROP_HEIGHT
import com.nylio.sendcam.data.Session
import com.nylio.sendcam.data.cropCenterFor
import com.nylio.sendcam.data.fitsCrop
import com.nylio.sendcam.data.moveDays
import com.nylio.sendcam.data.parseVideoDate
import com.nylio.sendcam.data.sessionFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class LibraryTest {
    private fun at(day: Int, hour: Int) = LocalDateTime.of(2026, 12, day, hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val sessions = listOf(Session(3, at(30, 23), emptyList()), Session(2, at(30, 12), emptyList()), Session(1, at(28, 19), emptyList()))

    @Test fun videoGoesToTheSessionItWasFilmedIn() {
        assertEquals(2L, sessionFor(at(30, 13), sessions)?.id)
        assertEquals(1L, sessionFor(at(28, 9), sessions)?.id) // same day, other time
        assertEquals(3L, sessionFor(at(31, 1), sessions)?.id) // past midnight
        assertNull(sessionFor(at(25, 12), sessions))
    }

    @Test fun anotherDayKeepsTheTime() {
        val day = LocalDate.of(2026, 12, 30)
        assertEquals(at(27, 13), moveDays(at(30, 13), day, LocalDate.of(2026, 12, 27)))
        assertEquals(at(28, 1), moveDays(at(31, 1), day, LocalDate.of(2026, 12, 27))) // filmed past midnight
    }

    @Test fun videoDates() {
        assertEquals(1_798_602_551_000, parseVideoDate("20261230T034911.000Z"))
        assertNull(parseVideoDate("19040101T000000.000Z"))
        assertNull(parseVideoDate(null))
    }

    @Test fun cropHoldsTheWholeClimb() {
        val center = cropCenterFor(.13f, .78f) // a real recording whose finish a centred crop would cut
        assertTrue(center - CROP_HEIGHT / 2 < .13f - .04f && center + CROP_HEIGHT / 2 > .78f)
        assertTrue(fitsCrop(.13f, .78f))
        assertFalse(fitsCrop(.05f, .95f))
    }
}
