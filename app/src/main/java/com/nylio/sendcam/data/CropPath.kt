package com.nylio.sendcam.data

import com.nylio.sendcam.detect.Person
import com.nylio.sendcam.detect.Pt
import java.io.File
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Where the middle of the 4:5 crop is while it follows the climber, as fractions of a 9:16 picture.
 * It has a point every [STEP] ms, counted from the beginning of the file. zoom: above 1, less than the whole width is shown.
 */
class CropPath(val zoom: Float, private val startMs: Long, private val points: List<Pt>) {
    val width get() = 1 / zoom
    val height get() = CROP_HEIGHT / zoom

    fun at(ms: Long): Pt {
        val i = ((ms - startMs).toFloat() / STEP).coerceIn(0f, points.size - 1f)
        val a = points[i.toInt()]
        val b = points[minOf(i.toInt() + 1, points.size - 1)]
        val part = i - i.toInt()
        return Pt(a.x + (b.x - a.x) * part, a.y + (b.y - a.y) * part)
    }

    /** For a file that begins at another moment. */
    fun shifted(byMs: Long) = CropPath(zoom, startMs + byMs, points)

    fun write(file: File) = file.writeText("$zoom,$startMs\n" + points.joinToString("\n") { "${(it.x * 10_000).roundToInt()},${(it.y * 10_000).roundToInt()}" })

    companion object {
        const val STEP = 100

        /** Null if there is none, or if it can't be read: then the crop stays still. */
        fun read(file: File): CropPath? = runCatching {
            if (!file.exists()) return null
            val lines = file.readLines().map { it.split(",") }
            CropPath(lines[0][0].toFloat(), lines[0][1].toLong(), lines.drop(1).map { (x, y) -> Pt(x.toInt() / 10_000f, y.toInt() / 10_000f) }).takeIf { it.points.isNotEmpty() }
        }.getOrNull()
    }
}

private const val SLACK = .035f // the climber can move this far before the crop does
private const val SOFT = 8f // steps: how gently it begins and stops
private const val MARGIN = .02f // around the climber
private const val FITS = .97f // of the time, everything of the climber must be visible

/** The part of the picture the climber takes up, and the middle of the body. */
private class Shape(val left: Float, val right: Float, val top: Float, val bottom: Float)

private val HANDS_AND_FEET = listOf(11, 12, 15, 16, 23, 24, 27, 28, 29, 30, 31, 32)

private fun shape(p: Person): Shape {
    val all = HANDS_AND_FEET.map { p.points[it] }
    val shoulders = minOf(p.points[11].y, p.points[12].y)
    val hips = (p.points[23].y + p.points[24].y) / 2
    return Shape(all.minOf { it.x }, all.maxOf { it.x }, minOf(all.minOf { it.y }, shoulders - .5f * (hips - shoulders)), all.maxOf { it.y })
}

/** The middle of the 4:5 crop for this moment alone, for the preview while filming. */
fun cropMiddle(p: Person) = shape(p).let { ((it.top + it.bottom) / 2).coerceIn(CROP_HEIGHT / 2, 1 - CROP_HEIGHT / 2) }

/**
 * Films like somebody who holds the camera calmly: it ignores small movements, and as the whole climb is known, it starts to move
 * a little before the climber does. mostZoom is what the video is sharp enough for. It zooms in only as far as the climber still fits.
 * looks: ms from the beginning of the file, and the climber, or null when not seen. shown: the ms the zoom must
 * fit, as the climber often walks up to the phone afterwards. Null if there is too little to follow.
 */
fun follow(looks: List<Pair<Long, Person?>>, mostZoom: Float, shown: LongRange = 0..Long.MAX_VALUE): CropPath? {
    val seen = looks.mapNotNull { (ms, p) -> p?.let { ms to shape(it) } }
    if (seen.size < 10) return null
    val start = seen.first().first
    val count = ((seen.last().first - start) / CropPath.STEP).toInt() + 1

    /** One value at every step, without single wrong poses, and straight across the moments when the climber was hidden. */
    fun steps(value: (Shape) -> Float): FloatArray {
        val raw = seen.map { value(it.second) }
        val calm = raw.indices.map { i -> raw.subList(maxOf(0, i - 2), minOf(raw.size, i + 3)).sorted().let { it[it.size / 2] } }
        var k = 0
        return FloatArray(count) { i ->
            val ms = start + i * CropPath.STEP
            while (k < seen.size - 2 && seen[k + 1].first < ms) k++
            val a = seen[k].first
            val b = seen[k + 1].first
            val part = ((ms - a).toFloat() / (b - a).coerceAtLeast(1)).coerceIn(0f, 1f)
            calm[k] + (calm[k + 1] - calm[k]) * part
        }
    }

    val left = steps { it.left }
    val right = steps { it.right }
    val top = steps { it.top }
    val bottom = steps { it.bottom }

    /** size: of the crop, in this direction. */
    fun middle(low: FloatArray, high: FloatArray, size: Float): FloatArray {
        var at = (low[0] + high[0]) / 2
        val lazy = FloatArray(count) { i ->
            val body = (low[i] + high[i]) / 2
            at = at.coerceIn(body - SLACK, body + SLACK).coerceIn(size / 2, 1 - size / 2)
            at
        }
        val reach = (3 * SOFT).toInt()
        val weights = FloatArray(2 * reach + 1) { exp(-(it - reach) * (it - reach) / (2 * SOFT * SOFT)) }
        val sum = weights.sum()
        return FloatArray(count) { i -> weights.indices.sumOf { (weights[it] * lazy[(i + it - reach).coerceIn(0, count - 1)]).toDouble() }.toFloat() / sum }
    }

    val steps = (0 until count).filter { start + it * CropPath.STEP in shown }
    fun fits(at: FloatArray, low: FloatArray, high: FloatArray, size: Float) = steps.count { i ->
        maxOf(low[i] - MARGIN, 0f) >= at[i] - size / 2 - .001f && minOf(high[i] + MARGIN, 1f) <= at[i] + size / 2 + .001f
    } >= FITS * steps.size

    var zoom = maxOf(mostZoom, 1f)
    while (true) {
        val x = middle(left, right, 1 / zoom)
        val y = middle(top, bottom, CROP_HEIGHT / zoom)
        if (zoom <= 1f || (fits(x, left, right, 1 / zoom) && fits(y, top, bottom, CROP_HEIGHT / zoom))) {
            return CropPath(zoom, start, List(count) { Pt(x[it], y[it]) })
        }
        zoom = if (zoom < 1.06f) 1f else zoom - .05f
    }
}
