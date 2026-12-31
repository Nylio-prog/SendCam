package com.nylio.sendcam.detect

import kotlin.math.hypot

/** A point in fractions of the frame: x to the right, y down. */
data class Pt(val x: Float, val y: Float)

/** The 33 MediaPipe landmarks of one person. */
class Person(val points: List<Pt>)

enum class Result { SEND, ATTEMPT, LOST }

class Climb(val start: Double, val groundY: Double) {
    var end = Double.NaN
    var result: Result? = null
    var topAt = Double.NaN // when both hands reached their highest point
    var topY = 1.0 // that point
    var letGo = Double.NaN // when the climber left the top of a send, NaN if that was not seen
}

/** A square part of a picture, in pixels. */
data class Part(val x: Int, val y: Int, val side: Int)

/** CANCEL: what started was not a climb. */
enum class Event { START, END, CANCEL }

/** Explained in prototype/sendcam/detector.py. */
data class DetectorConfig(
    val aspect: Double = 9.0 / 16,
    val straight: Double = 1.3,
    val steady: Double = 0.8,
    val band: Double = 0.018,
    val smaller: Double = 1.5,
    val memory: Double = 10.0,
    val rise: Double = 0.28,
    val off: Double = 0.4,
    val unseen: Double = 1.5,
    val back: Double = 3.0,
    val settle: Double = 1.0,
    val together: Double = 0.3,
    val tuck: Double = 1.0,
    val up: Double = 0.5,
    val tucked: Int = 3,
    val reached: Int = 5,
    val land: Double = 0.2,
    val on: Double = 0.5,
    val fallen: Double = 0.5,
    val lost: Double = 8.0,
    val sunk: Double = 0.3,
    val top: Double = 0.25,
    val hold: Double = 0.7,
    val leave: Double = 0.35,
    val gap: Double = 0.35,
    val jump: Double = 0.25,
    val away: Double = 1.0,
    val near: Double = 0.08,
    val edge: Double = 0.02,
    val around: Double = 6.0,
    val least: Double = 0.4,
    val follow: Double = 1.0,
)

/**
 * Decides when a climb starts and ends, one pose frame at a time, without knowing the route.
 *
 * The ground is learned from the climber: before each climb they stand still on straight legs in front of
 * the wall. The climb starts when the feet leave that level and ends when they are back. Both hands near
 * the top of the picture for a moment make it a send.
 *
 * Same logic as prototype/sendcam/detector.py, where it is measured on real videos. Keep both in step.
 */
class ClimbDetector(private val cfg: DetectorConfig = DetectorConfig()) {
    /** How long a condition has held, tolerating short contradictions and gaps. */
    private inner class Timer(private val unseen: Double = cfg.gap) {
        var since = Double.NaN
        private var last = Double.NaN

        /** Seconds the condition has held, or -1 when it does not hold now. */
        fun update(t: Double, ok: Boolean): Double {
            if (ok) {
                if (since.isNaN() || t - last > unseen + 1e-6) since = t
                last = t
                return t - since
            }
            if (!since.isNaN() && t - last > cfg.gap) since = Double.NaN
            return -1.0
        }
    }

    /** foot and hand are the lower ones of the two, high is the higher hand. */
    private class Body(
        val x: Double, val hip: Double, val torso: Double, val foot: Double, val hand: Double, val high: Double, val shoulder: Double,
    ) {
        val leg get() = (foot - hip) / maxOf(torso, 1e-3)
    }

    private class Still(val t: Double, val foot: Double, val torso: Double, val hip: Double)
    private class Ground(val foot: Double, val torso: Double, val hip: Double, val t: Double) {
        fun at(t: Double) = Ground(foot, torso, hip, t)
    }

    var climb: Climb? = null
        private set

    /** The climber stands in front of the wall and the ground is known. */
    val ready get() = ground != null

    private var x = 0.0
    private var hip = 0.0
    private var torso = 0.0
    private var seen = -99.0
    private var whole = -99.0 // last time someone was found in the whole picture
    private var ground: Ground? = null
    private var still = emptyList<Still>() // while on straight legs
    private var low = Double.NaN // last time seen on the ground
    private var off = Timer(cfg.unseen)
    private var on = Timer()
    private var high = Timer()
    private var best = Timer()
    private var climbed = 0
    private var reached = 0
    private var sent = false
    private var past = mutableListOf<Pair<Double, Body>>() // since the start, to look back at the end

    private fun waitFor(known: Ground?) {
        climb = null
        ground = known
        still = emptyList()
        low = Double.NaN
        off = Timer(cfg.unseen)
    }

    /**
     * Nobody was found in the whole picture: the part in which to look again, or null.
     * Only for a moment: in a part of the picture without a climber, the model sees people in the holds.
     */
    fun focus(t: Double, found: Boolean, width: Int, height: Int): Part? {
        if (found) whole = t
        if (found || seen < 0 || t - whole > cfg.follow) return null
        val side = minOf(maxOf(cfg.around * torso, cfg.least) * height, width.toDouble(), height.toDouble()).toInt()
        fun place(middle: Double, length: Int) = (middle * length - side / 2.0).coerceIn(0.0, (length - side).toDouble()).toInt()
        return Part(place(x, width), place(hip, height), side)
    }

    private fun body(p: Person): Body {
        fun x(a: Int, b: Int) = (p.points[a].x.toDouble() + p.points[b].x) / 2
        fun y(a: Int, b: Int) = (p.points[a].y.toDouble() + p.points[b].y) / 2
        return Body(
            x(23, 24), y(23, 24), hypot((x(23, 24) - x(11, 12)) * cfg.aspect, y(23, 24) - y(11, 12)),
            (27..32).maxOf { p.points[it].y.toDouble() }, maxOf(p.points[15].y, p.points[16].y).toDouble(),
            minOf(p.points[15].y, p.points[16].y).toDouble(), y(11, 12),
        )
    }

    private fun far(b: Body) = hypot((b.x - x) * cfg.aspect, b.hip - hip)
    private fun nearest(bodies: List<Body>) = bodies.minByOrNull(::far)?.takeIf { far(it) < cfg.jump }

    /** Is this the climber who was hidden for a while in front of the wall? */
    private fun same(b: Body): Boolean {
        val size = b.torso / (ground ?: return false).torso
        return far(b) < cfg.near && size > 0.75 && size < 1.33
    }

    /** Where the ground is and since when, if the climber has stood still on straight legs. */
    private fun standing(t: Double, b: Body, length: Double): Pair<Ground, Double>? {
        if (b.leg > cfg.straight) still = still + Still(t, b.foot, b.torso, b.hip)
        still = still.filter { t - it.t <= length }
        val n = still.size
        if (n < 4 || still.last().t - still.first().t < length * 0.6) return null
        val feet = still.map { it.foot }.sorted()
        val odd = (n + 4) / 10 // wrong poses to ignore at both ends
        if (feet[n - 1 - odd] - feet[odd] >= cfg.band) return null
        return Ground(feet[n / 2], still.map { it.torso }.sorted()[n / 2], still.map { it.hip }.sorted()[n / 2], t) to still.first().t
    }

    fun step(t: Double, people: List<Person>): Event? {
        val bodies = people.map(::body).filter { it.x > cfg.edge && it.x < 1 - cfg.edge }
        return if (climb == null) waiting(t, bodies) else climbing(t, bodies)
    }

    private fun waiting(t: Double, bodies: List<Body>): Event? {
        val b: Body
        if (t - seen > cfg.away) {
            b = bodies.maxByOrNull { it.torso } ?: return null // the climber is alone, or the closest
            if (!same(b)) waitFor(null)
        } else {
            b = nearest(bodies) ?: return null
        }
        x = b.x
        hip = b.hip
        torso = b.torso
        seen = t
        if (ground != null && t - ground!!.t > cfg.memory) ground = null
        ground?.let { g ->
            val lifted = b.foot < g.foot - cfg.rise * g.torso
            if (off.update(t, lifted) >= cfg.off - 1e-6) {
                climb = Climb(if (low.isNaN()) off.since else maxOf(low, off.since - cfg.back), g.foot)
                still = emptyList()
                climbed = 0
                reached = 0
                sent = false
                past = mutableListOf()
                on = Timer()
                high = Timer()
                best = Timer()
                return Event.START
            }
            if (!lifted) low = t
        }
        val s = standing(t, b, cfg.steady)
        if (s != null && off.since.isNaN()) ground = s.first
        return null
    }

    private fun climbing(t: Double, bodies: List<Body>): Event? {
        val g = ground!!
        val c = climb!!
        val b = nearest(bodies)
            // a fast fall can hide the climber: whoever stands on the ground now is the climber
            ?: bodies.filter { t - seen > cfg.fallen && it.foot > g.foot - cfg.land * g.torso }.maxByOrNull { it.torso }
            ?: return if (t - seen > cfg.lost) finish(seen, Result.LOST) else null
        x = b.x
        hip = b.hip
        torso = b.torso
        seen = t
        past += t to b
        if (b.leg < cfg.tuck || b.hip < g.hip - cfg.up * g.torso) climbed++
        if (b.hand < b.shoulder + 0.5 * b.torso) reached++
        if (climbed < cfg.tucked) {
            val s = standing(t, b, cfg.settle)?.first
            if (s != null && (g.hip - s.hip < cfg.together * maxOf(g.foot - s.foot, 0.0) || s.torso * cfg.smaller < g.torso)) {
                waitFor(s) // only walked to the wall
                return Event.CANCEL
            }
        }
        if (high.update(t, b.hand < cfg.top) >= cfg.hold - 1e-6) sent = true
        if (best.update(t, b.hand < c.topY - 0.03) >= 0.3 - 1e-6) { // both hands clearly higher than before
            c.topAt = best.since
            c.topY = b.hand
            best = Timer()
        }
        if (on.update(t, b.foot > g.foot - cfg.land * g.torso) >= cfg.on - 1e-6) return finish(on.since, Result.ATTEMPT)
        return null
    }

    private fun finish(t: Double, result: Result): Event {
        if (reached < cfg.reached || (result == Result.LOST && climbed < cfg.tucked)) {
            waitFor(if (result == Result.LOST) null else ground!!.at(t))
            return Event.CANCEL
        }
        climb!!.end = landed(t)
        climb!!.result = if (sent) Result.SEND else result
        if (sent) climb!!.letGo = letGo(result != Result.LOST)
        return Event.END
    }

    /** The first moment on the mat, looking back from the end: a climber who rolls over has the feet in the air again. */
    private fun landed(end: Double): Double {
        val g = ground!!
        var first = end
        for ((t, b) in past.asReversed()) {
            if (t > end) continue
            if (b.foot > g.foot - cfg.land * g.torso || b.hip > g.hip + cfg.sunk * g.torso) first = t
            else if (first - t > cfg.gap) break
        }
        return if (first > climb!!.start + cfg.settle) first else end
    }

    /** The last moment with a hand still at the top, or NaN if the climber was not seen leaving it. */
    private fun letGo(landed: Boolean): Double {
        val c = climb!!
        var last = Double.NaN
        if (c.topAt.isNaN()) return last
        for ((t, b) in past) if (t >= c.topAt && t <= c.end) {
            if (b.high < c.topY + cfg.leave * b.torso) last = t
            else if (t - last > cfg.gap) return last
        }
        return if (landed) last else Double.NaN // a fast drop is often not seen, only the landing
    }

    /** The recording stops: a climb in progress ends when the climber was last seen. It is dropped if it was none. */
    fun stop() {
        if (climb != null && climb!!.result == null) finish(seen, Result.LOST)
    }

    /** Returns the finished climb and waits for the next one. */
    fun nextClimb(): Climb = climb!!.also { waitFor(ground!!.at(seen)) } // the next try is likely at the same place
}
