package com.nylio.sendcam.detect

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** A picture as rows of ARGB numbers. */
class Picture(val width: Int, val height: Int, val pixels: IntArray) {
    /** Red (0), green (1) and blue (2) between the pixels. Outside of the picture it is black, or like the nearest pixel. */
    inline fun at(x: Float, y: Float, near: Boolean, use: (Int, Float) -> Unit) {
        val left = floor(x).toInt()
        val top = floor(y).toInt()
        val fx = x - left
        val fy = y - top
        val a = pixel(left, top, near)
        val b = pixel(left + 1, top, near)
        val c = pixel(left, top + 1, near)
        val d = pixel(left + 1, top + 1, near)
        for (color in 0..2) {
            val s = 16 - 8 * color
            val upper = (a shr s and 255) * (1 - fx) + (b shr s and 255) * fx
            val lower = (c shr s and 255) * (1 - fx) + (d shr s and 255) * fx
            use(color, upper * (1 - fy) + lower * fy)
        }
    }

    fun pixel(x: Int, y: Int, near: Boolean) = when {
        x in 0 until width && y in 0 until height -> pixels[y * width + x]
        near -> pixels[y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)]
        else -> 0
    }
}

/** left, top, right, bottom in pixels of the picture. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    private val area get() = (right - left) * (bottom - top)

    fun moved(x: Float, y: Float) = Box(left + x, top + y, right + x, bottom + y)

    /** Shared area, as a fraction of the area of both together. */
    fun overlap(o: Box): Float {
        val shared = max(min(right, o.right) - max(left, o.left), 0f) * max(min(bottom, o.bottom) - max(top, o.top), 0f)
        return shared / max(area + o.area - shared, 1e-6f)
    }
}

/** The 26 points of RTMPose in pixels of the picture, and how sure the model is about each. */
class Body(val x: FloatArray, val y: FloatArray, val score: FloatArray) {
    /** How sure it is that this is a person: the mean of the points without the head. */
    val sure = TRUNK_AND_LIMBS.map { score[it] }.average().toFloat()

    /** Around the points that were found. Null if there are too few. */
    val box: Box? = score.indices.filter { score[it] > SEEN }.takeIf { it.size >= 6 }?.let { s ->
        Box(s.minOf { x[it] }, s.minOf { y[it] }, s.maxOf { x[it] }, s.maxOf { y[it] })
    }

    /** The 33 points the detector knows (numbered like in MediaPipe). The ones RTMPose does not have are at the left hip. */
    fun toPerson(width: Int, height: Int) = Person(List(33) { i -> (AT[i] ?: 11).let { Pt(x[it] / width, y[it] / height) } })

    companion object {
        const val SEEN = 0.3f
        val TRUNK_AND_LIMBS = intArrayOf(5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 20, 21, 24, 25)
        private val AT = mapOf(
            0 to 0, 7 to 3, 8 to 4, 11 to 5, 12 to 6, 13 to 7, 14 to 8, 15 to 9, 16 to 10, 23 to 11, 24 to 12, 25 to 13, 26 to 14,
            27 to 15, 28 to 16, 29 to 24, 30 to 25, 31 to 20, 32 to 21,
        )
    }
}

/**
 * Follows people with a model that needs to know where they are. A person finder says so now and then. In between,
 * the body is looked for where it was heading in the picture before, so that a fast fall does not lose it.
 *
 * Same logic as prototype/sendcam/rtm.py, where it is measured on real videos. Keep both in step.
 */
class Tracker(private val pose: (Picture, Box) -> Body, private val people: (Picture) -> List<Box>) {
    private class Someone(val body: Body, val box: Box, val moveX: Float = 0f, val moveY: Float = 0f, val lost: Int = 0)

    private var known = emptyList<Someone>()
    private var count = 0

    /** The body around here, looked at again when the box was not well placed. Null if nobody is there. */
    private fun look(picture: Picture, box: Box): Body? {
        var body = pose(picture, box)
        if (body.sure < GOOD) body.box?.let { b -> pose(picture, b).let { if (it.sure > body.sure) body = it } }
        return body.takeIf { it.box != null && it.sure > SURE }
    }

    /**
     * Everybody in the picture, the ones followed the longest first. only: somebody found in the picture before. Nobody
     * else is looked for as long as this person is seen, as each person costs as much battery as the first.
     */
    fun find(picture: Picture, only: Body? = null): List<Body> {
        var now = mutableListOf<Someone>()
        if (only != null) known = known.filter { it.body === only }
        for (s in known) {
            val dx = s.moveX * SPEED
            val dy = s.moveY * SPEED
            val seen = look(picture, s.box.moved(dx, dy))
            if (seen != null) {
                if (now.any { it.lost == 0 && seen.box!!.overlap(it.box) >= 0.5f }) continue
                val both = Body.TRUNK_AND_LIMBS.filter { seen.score[it] > Body.SEEN && s.body.score[it] > Body.SEEN }
                now += if (both.isEmpty() || s.lost > 0) Someone(seen, seen.box!!)
                else Someone(seen, seen.box!!, median(both.map { seen.x[it] - s.body.x[it] }), median(both.map { seen.y[it] - s.body.y[it] }))
            } else if (s.lost < PATIENCE) {
                now += Someone(s.body, s.box.moved(dx, dy), s.moveX, s.moveY, s.lost + 1)
            }
        }
        if ((count++ % EVERY == 0 && only == null) || now.all { it.lost > 0 }) for (b in people(picture)) {
            val there = now.filter { it.lost == 0 }
            if (there.size >= MOST || there.any { b.overlap(it.box) >= 0.3f }) continue
            val seen = look(picture, b) ?: continue
            if (there.any { seen.box!!.overlap(it.box) >= 0.5f }) continue
            now = now.filterTo(mutableListOf()) { it.lost == 0 || seen.box!!.overlap(it.box) <= 0.1f }
            now += Someone(seen, seen.box!!)
        }
        known = now
        return now.filter { it.lost == 0 }.map { it.body }
    }

    private fun median(v: List<Float>) = v.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

    private companion object {
        const val EVERY = 10 // pictures between two looks for new people
        const val SURE = 0.4f // less than this is nobody
        const val GOOD = 0.6f // less than this: look again with a better box
        const val MOST = 3
        const val PATIENCE = 5 // pictures to go on looking for somebody lost
        const val SPEED = 0.8f // how much of the last movement goes on
    }
}

/**
 * Which pictures the models look at, as they use most of the battery: all of them during a climb, fewer while the
 * climber waits or nobody is there, and hardly any while nothing moves. Times in seconds.
 *
 * Same logic as prototype/sendcam/rtm.py, where prototype/saving.py measures it.
 */
class Pace {
    /** SAME: nothing moved since the last picture that was looked at. */
    enum class Do { LOOK, SAME, SKIP }

    private var last = Double.NaN
    private var light = FloatArray(0)

    /** light: how bright each part of the picture is, 0 to 255. */
    fun next(t: Double, light: FloatArray, climbing: Boolean, anyone: Boolean): Do {
        val since = t - last + 0.02
        if (!last.isNaN() && since > 0 && light.size == this.light.size) {
            if (since < (if (anyone) 1.0 else 3.0) && !moved(light)) return Do.SAME
            if (since < (if (climbing) 0.0 else if (anyone) 0.2 else 0.5)) return Do.SKIP
        }
        last = t
        this.light = light
        return Do.LOOK
    }

    /** The whole picture getting brighter or darker is only the camera. */
    private fun moved(now: FloatArray): Boolean {
        val change = FloatArray(now.size) { now[it] - light[it] }
        val all = change.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
        return change.any { abs(it - all) >= MOVED }
    }

    companion object {
        private const val MOVED = 4f
        const val PART_SIZE = 18 // pixels

        /** From the brightness of every second pixel. */
        inline fun light(width: Int, height: Int, at: (x: Int, y: Int) -> Int): FloatArray {
            val columns = (width + PART_SIZE - 1) / PART_SIZE
            val sum = FloatArray(columns * ((height + PART_SIZE - 1) / PART_SIZE))
            val count = IntArray(sum.size)
            for (y in 0 until height step 2) for (x in 0 until width step 2) {
                val part = y / PART_SIZE * columns + x / PART_SIZE
                sum[part] += at(x, y).toFloat()
                count[part]++
            }
            return FloatArray(sum.size) { sum[it] / count[it] }
        }
    }
}

/** What RTMPose is given and what it answers: a part of the picture, and for each point how likely each column and row is. */
object PoseImage {
    const val WIDTH = 192
    const val HEIGHT = 256
    private const val AROUND = 1.25f // the part shown is this much larger than the person
    private val MEAN = floatArrayOf(123.675f, 116.28f, 103.53f)
    private val STD = floatArrayOf(58.395f, 57.12f, 57.375f)

    private fun scale(b: Box) = min(WIDTH / max(b.right - b.left, 1f), HEIGHT / max(b.bottom - b.top, 1f)) / AROUND

    /** Fills to with the part around the box: all red, then all green, then all blue. Black outside of the picture. */
    fun fill(p: Picture, b: Box, to: FloatArray) {
        val k = 1 / scale(b)
        val x0 = (b.left + b.right) / 2 - WIDTH / 2 * k
        val y0 = (b.top + b.bottom) / 2 - HEIGHT / 2 * k
        val size = WIDTH * HEIGHT
        for (row in 0 until HEIGHT) for (column in 0 until WIDTH) p.at(x0 + column * k, y0 + row * k, false) { color, v ->
            to[color * size + row * WIDTH + column] = (v - MEAN[color]) / STD[color]
        }
    }

    /** The most likely column and row of each point, two steps per pixel. */
    fun read(columns: Array<FloatArray>, rows: Array<FloatArray>, b: Box): Body {
        val k = scale(b)
        fun best(v: FloatArray): Int { var m = 0; for (i in v.indices) if (v[i] > v[m]) m = i; return m }
        val x = columns.map(::best)
        val y = rows.map(::best)
        return Body(
            FloatArray(x.size) { (x[it] / 2f - WIDTH / 2) / k + (b.left + b.right) / 2 },
            FloatArray(y.size) { (y[it] / 2f - HEIGHT / 2) / k + (b.top + b.bottom) / 2 },
            FloatArray(x.size) { min(columns[it][x[it]], rows[it][y[it]]) },
        )
    }
}
