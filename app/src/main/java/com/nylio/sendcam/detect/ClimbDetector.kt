package com.nylio.sendcam.detect

import kotlin.math.hypot

/** A point in fractions of the frame: x to the right, y down. */
data class Pt(val x: Float, val y: Float)

/** The 33 points of one person, numbered like in MediaPipe. */
class Person(val points: List<Pt>)

enum class Result { SEND, ATTEMPT, LOST }

class Climb(start: Double, val groundY: Double) {
    var start = start // more exact once the climb is over
        internal set
    var end = Double.NaN
    var result: Result? = null
    var topAt = Double.NaN // when both hands reached their highest point
    var topY = 1.0 // that point
    var letGo = Double.NaN // when the climber left the top of a send, NaN if that was not seen
}

/** CANCEL: what started was not a climb. */
enum class Event { START, END, CANCEL }

/** Explained in prototype/sendcam/detector.py. */
data class DetectorConfig(
    val aspect: Double = 9.0 / 16,
    val straight: Double = 1.3,
    val steady: Double = 0.8,
    val band: Double = 0.018,
    val memory: Double = 10.0,
    val larger: Double = 2.0,
    val closer: Double = 1.5,
    val rise: Double = 0.28,
    val off: Double = 0.4,
    val unseen: Double = 1.5,
    val back: Double = 3.0,
    val before: Double = 8.0,
    val after: Double = 8.0,
    val wait: Double = 2.0,
    val sure: Double = 10.0,
    val settle: Double = 1.0,
    val together: Double = 0.3,
    val lift: Double = 0.2,
    val never: Double = 0.4,
    val shrink: Double = 0.64,
    val bent: Double = 0.25,
    val tuck: Double = 1.0,
    val up: Double = 0.5,
    val tucked: Int = 3,
    val reached: Int = 5,
    val short: Double = 1.0,
    val raised: Double = 0.5,
    val land: Double = 0.2,
    val on: Double = 0.5,
    val fallen: Double = 0.5,
    val lost: Double = 4.0,
    val hidden: Double = 8.0,
    val left: Double = 2.0,
    val side: Double = 0.1,
    val sunk: Double = 0.3,
    val hold: Double = 0.7,
    val tall: Double = 5.0,
    val top: Double = 0.22,
    val beyond: Double = 0.5,
    val leave: Double = 0.35,
    val gap: Double = 0.35,
    val other: Double = 0.5,
    val beside: Double = 0.06,
    val slow: Double = 4.0,
    val jump: Double = 0.25,
    val away: Double = 1.0,
    val near: Double = 0.08,
    val edge: Double = 0.02,
)

/**
 * Decides when a climb starts and ends, one pose frame at a time, without knowing the route.
 *
 * The ground is learned from the climber: before each climb they stand still on straight legs in front of
 * the wall. The climb starts when the feet leave that level and ends when they are back. Somebody who walks
 * to the wall can look the same at first, so the start is looked for again once more is known: it is the
 * moment that looks most like a first step onto the wall. Both hands at the highest point, high above the
 * ground for the size of the climber, are a send.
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
        val person: Person, val x: Double, val hip: Double, val torso: Double, val foot: Double, val hand: Double, val high: Double, val shoulder: Double,
        val size: Double, // torso and the longer leg
    ) {
        val leg get() = (foot - hip) / maxOf(torso, 1e-3)
    }

    private class Still(val t: Double, val foot: Double, val torso: Double, val hip: Double)
    private class Ground(val foot: Double, val torso: Double, val hip: Double, val t: Double) {
        fun at(t: Double) = Ground(foot, torso, hip, t)
    }

    var climb: Climb? = null
        private set

    /** Who the climber is in the last picture. Null if not seen in it. */
    var climber: Person? = null
        private set

    /** The climber stands in front of the wall and the ground is known. */
    val ready get() = ground != null

    private var x = 0.0
    private var hip = 0.0
    private var seen = -99.0
    private var ground: Ground? = null
    private var still = emptyList<Still>() // while on straight legs
    private var low = Double.NaN // last time seen on the ground
    private var off = Timer(cfg.unseen)
    private var on = Timer()
    private var best = Timer()
    private var climbed = 0
    private var reached = 0
    private var front = Timer() // somebody much larger is there
    private var size = 0.0
    private var past = mutableListOf<Pair<Double, Body>>() // during the climb and the seconds before it
    private var look = 0.0 // when to look for the first step again
    private var since = 0.0 // the start and the ground as they were known then
    private var came: Ground? = null

    private fun waitFor(known: Ground?) {
        climb = null
        ground = known
        still = emptyList()
        low = Double.NaN
        off = Timer(cfg.unseen)
        front = Timer()
    }

    private fun body(p: Person): Body {
        fun x(a: Int, b: Int) = (p.points[a].x.toDouble() + p.points[b].x) / 2
        fun y(a: Int, b: Int) = (p.points[a].y.toDouble() + p.points[b].y) / 2
        val torso = hypot((x(23, 24) - x(11, 12)) * cfg.aspect, y(23, 24) - y(11, 12))
        return Body(
            p, x(23, 24), y(23, 24), torso,
            (27..32).maxOf { p.points[it].y.toDouble() }, maxOf(p.points[15].y, p.points[16].y).toDouble(),
            minOf(p.points[15].y, p.points[16].y).toDouble(), y(11, 12),
            torso + (27..32).maxOf { hypot((p.points[it].x - x(23, 24)) * cfg.aspect, p.points[it].y - y(23, 24)) },
        )
    }

    private fun far(b: Body) = hypot((b.x - x) * cfg.aspect, b.hip - hip)
    private fun nearest(bodies: List<Body>) = bodies.minByOrNull(::far)?.takeIf { far(it) < cfg.jump }

    private fun follow(t: Double, b: Body) {
        val passed = (t - seen) / cfg.slow
        size = if (passed < 1) maxOf(b.size, size * (1 - passed)) else b.size
        x = b.x
        hip = b.hip
        climber = b.person
        seen = t
    }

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
        climber = null
        return if (climb == null) waiting(t, bodies) else climbing(t, bodies)
    }

    private fun waiting(t: Double, bodies: List<Body>): Event? {
        var b: Body
        if (t - seen > cfg.away) {
            b = bodies.maxByOrNull { it.torso } ?: return null // the climber is alone, or the closest
            if (!same(b)) waitFor(null)
        } else {
            b = nearest(bodies) ?: return null
            val first = bodies.maxBy { it.size }
            if (front.update(t, first.size > cfg.larger * b.size) >= cfg.closer) { // the one followed is far behind
                b = first
                waitFor(null)
            }
        }
        follow(t, b)
        past.removeAll { t - it.first > cfg.before }
        past += t to b
        if (ground != null && t - ground!!.t > cfg.memory) ground = null
        ground?.let { g ->
            val lifted = b.foot < g.foot - cfg.rise * g.torso
            if (off.update(t, lifted) >= cfg.off - 1e-6) {
                since = if (low.isNaN()) off.since else maxOf(low, off.since - cfg.back)
                came = g
                look = t + cfg.wait
                climb = Climb(since, g.foot)
                still = emptyList()
                climbed = 0
                reached = 0
                on = Timer()
                best = Timer()
                return Event.START
            }
            if (!lifted) low = t
        }
        val s = standing(t, b, cfg.steady)
        if (s != null && off.since.isNaN()) ground = s.first
        return null
    }

    /** Does the climber who stands still do so on the ground, and not on holds? Further away the feet are higher in the picture too. */
    private fun walked(s: Ground): Boolean {
        val g = ground!!
        val rise = g.hip - s.hip
        return rise < cfg.together * maxOf(g.foot - s.foot, 0.0) && rise / g.torso < cfg.lift + cfg.shrink * (1 - s.torso / g.torso) &&
            (s.foot - s.hip) / s.torso > (g.foot - g.hip) / g.torso - cfg.bent
    }

    private fun grounded(b: Body) = ground!!.let { b.foot > it.foot - cfg.land * it.torso }

    private fun climbing(t: Double, all: List<Body>): Event? {
        val g = ground!!
        val c = climb!!
        val bodies = all.filter { it.size > cfg.other * size || far(it) < cfg.beside } // the others are far behind
        val b = nearest(bodies)
            // a fast fall can hide the climber: whoever of that size stands on the ground now is the climber
            ?: bodies.filter { t - seen > cfg.fallen && grounded(it) && it.size < cfg.larger * size }.maxByOrNull { it.torso }
        if (b == null) {
            val away = if (bodies.isNotEmpty()) cfg.hidden else if (x > cfg.side && x < 1 - cfg.side) cfg.lost else cfg.left
            return if (t - seen > away) finish(seen, Result.LOST) else null
        }
        follow(t, b)
        past += t to b
        if (b.leg < cfg.tuck || (g.hip - b.hip) / g.torso > cfg.up + cfg.shrink * maxOf(1 - b.torso / g.torso, 0.0)) climbed++
        if (b.hand < b.shoulder + 0.5 * b.torso) reached++
        val s = standing(t, b, cfg.settle)?.first
        if (s != null && walked(s)) {
            if (climbed < cfg.tucked) {
                waitFor(s)
                return Event.CANCEL
            }
            ground = s
        }
        if (t >= look && t - c.start < cfg.sure) {
            look = t + 1
            // the ground at the wall, which is higher in the picture than where the climber came from
            firstStep(t)?.let { ground = stood(it).at(t) }
        }
        if (best.update(t, b.hand < c.topY - 0.03) >= 0.3 - 1e-6) { // both hands clearly higher than before
            c.topAt = best.since
            c.topY = b.hand
            best = Timer()
        }
        if (on.update(t, grounded(b)) >= cfg.on - 1e-6) return finish(on.since, Result.ATTEMPT)
        return null
    }

    private fun finish(t: Double, result: Result): Event {
        if (!climbed(t, result)) {
            waitFor(if (result == Result.LOST) null else ground!!.at(t))
            return Event.CANCEL
        }
        if (topped()) {
            climb!!.result = Result.SEND
            climb!!.letGo = letGo(result != Result.LOST)
        }
        return Event.END
    }

    /** Was it a climb? Also finds out when it really started and ended. */
    private fun climbed(t: Double, result: Result): Boolean {
        val c = climb!!
        if (reached < cfg.reached || (result == Result.LOST && climbed < cfg.tucked)) return false
        c.end = landed(t)
        c.result = result
        firstStep(c.end)?.let { c.start = it }
        val highest = past.filter { it.first >= c.start && it.first <= c.end }.minOfOrNull { it.second.foot } ?: 1.0
        return c.end - c.start >= cfg.short && ground!!.foot - highest >= cfg.raised * ground!!.torso
    }

    /** The first moment on the mat, looking back from the end: a climber who rolls over has the feet in the air again. */
    private fun landed(end: Double): Double {
        val g = ground!!
        var first = end
        for ((t, b) in past.asReversed()) {
            if (t > end || t < climb!!.start) continue
            if (grounded(b) || b.hip > g.hip + cfg.sunk * g.torso) first = t
            else if (first - t > cfg.gap) break
        }
        if (first <= climb!!.start + cfg.settle) first = end
        val before = past.lastOrNull { it.first < first }?.first ?: first
        return if (first - before <= cfg.away) first else before + cfg.fallen // out of the picture when landing
    }

    /** How the climber stood in the moments before. */
    private fun stood(at: Double): Ground {
        val b = past.filter { at - it.first in 0.0..0.5 }.map { it.second }
        return Ground(middle(b) { it.foot }, middle(b) { it.torso }, middle(b) { it.hip }, at)
    }

    /** Looks back for the first step onto the wall. Null if there is no moment like that. */
    private fun firstStep(end: Double): Double? {
        val g = came!!
        var best = Double.NEGATIVE_INFINITY
        var at: Double? = null
        for (i in 0 until past.size - 1) {
            val t = past[i].first
            if (t < since - cfg.before || t > minOf(since + cfg.after, end - 0.3)) continue
            val signs = signs(i, end) ?: continue
            val score = signs.indices.sumOf { STEP[it] * signs[it] }
            if (score <= best) continue
            val s = stood(t)
            val back = Timer() // came down again: that was another try
            if (g.hip - s.hip < g.torso * (cfg.never + cfg.shrink * (1 - s.torso / g.torso)) && past.subList(i + 1, past.size).none { (u, b) ->
                    u > t + 0.15 && u < end - 0.1 && back.update(u, b.foot > s.foot - cfg.land * s.torso) >= cfg.on
                }) {
                best = score
                at = t
            }
        }
        return at
    }

    /** What is seen when the lower foot goes up after moment i, in torsos. Null when it does not go up. */
    private fun signs(i: Int, end: Double): DoubleArray? {
        val t = past[i].first
        var first = i
        while (first > 0 && t - past[first - 1].first <= 0.7) first--
        val walk = past.subList(first, i + 1)
        val before = walk.filter { t - it.first <= 0.5 }.map { it.second }
        val after = ArrayList<Body>()
        for (k in i + 1 until past.size) {
            val (u, b) = past[k]
            if (u - t > 0.7) break
            if (u - t > 0.15 && u < end) after += b
        }
        if (before.size < 2 || after.size < 2) return null
        val foot = middle(before) { it.foot }
        val torso = middle(before) { it.torso }
        if (foot - middle(after) { it.foot } < 0.25 * torso || past[i + 1].second.foot > foot - 0.1 * torso) return null
        val hip = middle(before) { it.hip }
        val hip2 = middle(after) { it.hip }
        val torso2 = middle(after) { it.torso }
        val later = past.subList(i + 1, past.size).filter { it.first - t > 0.15 && it.first < end }
        val soon = later.filter { it.first - t < 3 }
        /** How often the feet are down again. */
        fun down(of: List<Pair<Double, Body>>) = of.filter { it.first < end - 0.1 }.let { l -> l.count { it.second.foot > foot - 0.2 * torso } / maxOf(l.size, 1).toDouble() }
        fun range(of: (Body) -> Double) = (walk.maxOf { of(it.second) } - walk.minOf { of(it.second) }) / torso
        val same = past.subList(0, i + 1).map { it.second }.filter { it.torso > 0.8 * torso && it.torso < 1.25 * torso }.ifEmpty { listOf(past[i].second) }
        val leg = (foot - hip) / torso
        return doubleArrayOf(
            minOf((foot - middle(after) { it.foot }) / torso, 1.2),
            ((hip - hip2) / torso).coerceIn(-0.5, 1.0),
            1 - torso2 / torso,
            leg,
            (middle(after) { it.foot } - hip2) / torso2,
            minOf(torso / middle(soon.map { it.second }) { it.torso }, 2.5),
            minOf(range { it.foot }, 1.0),
            minOf(range { it.x * cfg.aspect }, 1.5),
            down(soon),
            down(later),
            (middle(before) { it.hand - it.shoulder } / torso).coerceIn(-1.5, 1.5),
            (middle(after) { it.hand - it.shoulder } / torso).coerceIn(-1.5, 1.5),
            maxOf(0.0, 1.3 - leg),
            minOf((same.maxOf { it.foot } - foot) / torso, 1.5),
            minOf((same.map { it.hip }.sorted()[same.size * 9 / 10] - hip) / torso, 1.5),
        )
    }

    /** Did both hands stay at the top of the route? It is high up, and nothing was reached for above it. */
    private fun topped(): Boolean {
        val c = climb!!
        val on = past.filter { it.first >= c.start && it.first <= c.end }
        var best = Double.NaN
        for (i in on.indices) {
            val t = on[i].first
            if (c.end - t < cfg.hold) break
            val held = on.subList(i, minOf(i + 60, on.size)).filter { it.first <= t + cfg.hold + 1e-6 }
            if (held.size < 3 || held.last().first - t < cfg.hold - 0.2) continue
            val y = held.maxOf { it.second.hand }
            if (best.isNaN() || y < best) best = y
        }
        if (best.isNaN()) return false
        val torso = middle(on.map { it.second }) { it.torso }
        val high = on.map { it.second.high }.sorted()[on.size / 50]
        return (best < cfg.top || ground!!.hip - best > cfg.tall * torso) && best - high < cfg.beyond * torso
    }

    private fun middle(of: List<Body>, what: (Body) -> Double) = of.map(what).sorted()[of.size / 2]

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
    fun nextClimb(): Climb = climb!!.also {
        past.clear()
        waitFor(ground!!.at(seen)) // the next try is likely at the same place
    }

    private companion object {
        /** How much each sign says that the climber steps from the ground onto the wall. Learned in the prototype. */
        val STEP = doubleArrayOf(1.14, 1.00, 8.88, 3.90, -0.81, -4.82, -3.27, -1.80, -2.89, -2.94, -2.44, 0.01, -8.88, 0.50, -4.14)
    }
}
