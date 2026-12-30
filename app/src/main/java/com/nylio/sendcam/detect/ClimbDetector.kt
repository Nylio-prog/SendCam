package com.nylio.sendcam.detect

import kotlin.math.hypot

/** A point in fractions of the frame: x to the right, y down. */
data class Pt(val x: Float, val y: Float)

/** The 33 MediaPipe landmarks of one person. */
class Person(val points: List<Pt>)

data class Route(val start: List<Pt>, val finish: List<Pt>, val matY: Float)

enum class Result { SEND, ATTEMPT, LOST }

class Climb(val start: Double, var end: Double = Double.NaN, var result: Result? = null)

enum class Event { START, END }

data class DetectorConfig(
    val reach: Float = 0.10f, // hand to hold distance, in frame heights
    val startHoldMemory: Double = 1.5, // hands were on the start hold at most this long ago
    val offMat: Double = 0.5, // feet off the mat for this long = started
    val onMat: Double = 0.5, // feet back on the mat for this long = attempt over
    val finishHold: Double = 1.0, // both hands on the finish for this long = send
    val margin: Float = 0.01f, // raises the mat line: feet right at the wall look slightly above it
    val maxJump: Float = 0.25f, // the climber cannot move further than this between two sightings
    val lost: Double = 8.0, // give up only after this long without seeing the climber
    val gap: Double = 0.35, // a missed detection shorter than this does not reset a timer
)

/**
 * Decides when a climb starts and ends, one pose frame at a time.
 * Same logic as prototype/sendcam/detector.py, where it is measured on real videos. Keep both in step.
 */
class ClimbDetector(
    private val route: Route,
    private val aspect: Float = 9f / 16f,
    private val cfg: DetectorConfig = DetectorConfig(),
) {
    /** How long a condition has held, tolerating short detection gaps. */
    private inner class Timer {
        var since = Double.NaN
        private var last = Double.NaN

        /** Seconds the condition has held, or -1 when it does not hold now. */
        fun update(t: Double, ok: Boolean): Double {
            if (ok) {
                if (since.isNaN() || t - last > cfg.gap + 1e-6) since = t
                last = t
                return t - since
            }
            if (!since.isNaN() && t - last > cfg.gap) since = Double.NaN
            return -1.0
        }
    }

    var climb: Climb? = null
        private set
    private var atStart = emptyList<Pair<Double, Pt>>() // people recently seen holding the start
    private var hip = Pt(0f, 0f)
    private var seen = 0.0
    private var off = Timer()
    private var on = Timer()
    private var top = Timer()

    fun step(t: Double, people: List<Person>): Event? =
        if (climb == null) waiting(t, people) else climbing(t, people)

    private fun waiting(t: Double, people: List<Person>): Event? {
        val holding = people.filter { handsOn(it, route.start) }.map { t to hipOf(it) }
        atStart = (atStart + holding).filter { t - it.first <= cfg.startHoldMemory }
        val climber = atStart.lastOrNull()?.let { nearest(people, it.second) }
        if (climber == null) {
            off.update(t, false)
            return null
        }
        if (off.update(t, !onMat(climber)) >= cfg.offMat - 1e-6) {
            climb = Climb(off.since)
            hip = hipOf(climber)
            seen = t
            return Event.START
        }
        return null
    }

    private fun climbing(t: Double, people: List<Person>): Event? {
        val p = nearest(people, hip) ?: return if (t - seen > cfg.lost) finish(seen, Result.LOST) else null
        hip = hipOf(p)
        seen = t
        if (top.update(t, handsOn(p, route.finish)) >= cfg.finishHold - 1e-6) return finish(top.since, Result.SEND)
        if (on.update(t, onMat(p)) >= cfg.onMat - 1e-6) return finish(on.since, Result.ATTEMPT)
        return null
    }

    private fun finish(t: Double, result: Result): Event {
        climb!!.end = t
        climb!!.result = result
        return Event.END
    }

    /** The recording stops: a climb in progress ends when the climber was last seen. */
    fun stop() {
        if (climb != null && climb!!.result == null) finish(seen, Result.LOST)
    }

    /** Returns the finished climb and waits for the next one. */
    fun nextClimb(): Climb {
        val done = climb!!
        climb = null
        atStart = emptyList()
        off = Timer()
        on = Timer()
        top = Timer()
        return done
    }

    private fun dist(a: Pt, b: Pt) = hypot((a.x - b.x) * aspect, a.y - b.y)

    private fun handsOn(p: Person, holds: List<Pt>) =
        HANDS.all { hand -> hand.any { i -> holds.any { dist(p.points[i], it) < cfg.reach } } }

    private fun onMat(p: Person) = FEET.maxOf { p.points[it].y } > route.matY - cfg.margin

    private fun hipOf(p: Person) =
        Pt((p.points[23].x + p.points[24].x) / 2, (p.points[23].y + p.points[24].y) / 2)

    private fun nearest(people: List<Person>, from: Pt) =
        people.minByOrNull { dist(hipOf(it), from) }?.takeIf { dist(hipOf(it), from) < cfg.maxJump }

    private companion object {
        val HANDS = listOf(listOf(15, 17, 19), listOf(16, 18, 20)) // wrist, little finger, index finger
        val FEET = listOf(27, 28, 29, 30, 31, 32) // ankles, heels, toes
    }
}
