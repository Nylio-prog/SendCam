package com.nylio.sendcam.detect

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.calib3d.Calib3d
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfDMatch
import org.opencv.core.MatOfKeyPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.features2d.BFMatcher
import org.opencv.features2d.ORB
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot

/**
 * Keeps the hold markers on the holds when the phone was moved, by matching the picture of the wall
 * taken when the holds were tapped with the current one. Measured in prototype/realign.py.
 */
class WallMatcher {
    private class Look(val points: Array<Point>, val descriptors: Mat)

    private val orb = ORB.create(1500)
    private val matcher = BFMatcher(Core.NORM_HAMMING)
    private var reference: Look? = null
    private var tapped: Route? = null

    fun remember(wall: Bitmap, route: Route) {
        reference = look(wall)
        tapped = route
    }

    private fun look(picture: Bitmap): Look {
        val rgba = Mat()
        val gray = Mat()
        Utils.bitmapToMat(picture, rgba)
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
        val keys = MatOfKeyPoint()
        val descriptors = Mat()
        orb.detectAndCompute(gray, Mat(), keys, descriptors)
        rgba.release()
        gray.release()
        return Look(keys.toArray().map { it.pt }.toTypedArray(), descriptors)
    }

    /** The route as it is in this picture, or null when the wall is not recognised. */
    fun locate(picture: Bitmap): Route? {
        val ref = reference ?: return null
        val route = tapped ?: return null
        val now = look(picture)
        if (now.points.size < 30 || ref.points.size < 30) return null

        val pairs = ArrayList<MatOfDMatch>()
        matcher.knnMatch(ref.descriptors, now.descriptors, pairs, 2)
        val good = pairs.mapNotNull { m ->
            m.toArray().takeIf { it.size == 2 && it[0].distance < 0.75f * it[1].distance }?.get(0)
        }
        now.descriptors.release()
        if (good.size < MIN_MATCHES) return null
        val a = good.map { ref.points[it.queryIdx] }
        val b = good.map { now.points[it.trainIdx] }
        val mask = Mat()
        val h = Calib3d.findHomography(
            MatOfPoint2f(*a.toTypedArray()), MatOfPoint2f(*b.toTypedArray()), Calib3d.RANSAC, 8.0, mask,
        )
        if (h.empty()) return null
        val kept = a.indices.filter { mask.get(it, 0)[0] > 0 }
        if (kept.size < MIN_MATCHES) return null

        val w = picture.width.toDouble()
        val height = picture.height.toDouble()
        fun move(p: Pt): Pt {
            val x = p.x * w
            val y = p.y * height
            // The wall is not flat: correct with what the closest matches did.
            val near = kept.sortedBy { hypot(a[it].x - x, a[it].y - y) }.take(12)
            val predicted = near.map { apply(h, a[it]) }
            val dx = median(near.mapIndexed { i, k -> b[k].x - predicted[i].x })
            val dy = median(near.mapIndexed { i, k -> b[k].y - predicted[i].y })
            val g = apply(h, Point(x, y))
            return Pt(((g.x + dx) / w).toFloat(), ((g.y + dy) / height).toFloat())
        }
        val foot = route.start.first()
        return Route(route.start.map(::move), route.finish.map(::move), move(Pt(foot.x, route.matY)).y)
    }

    private fun apply(h: Mat, p: Point): Point {
        fun row(i: Int) = h.get(i, 0)[0] * p.x + h.get(i, 1)[0] * p.y + h.get(i, 2)[0]
        val z = row(2)
        return Point(row(0) / z, row(1) / z)
    }

    private fun median(v: List<Double>) = v.sorted()[v.size / 2]

    companion object {
        private const val MIN_MATCHES = 25

        init {
            OpenCVLoader.initLocal()
        }
    }
}
