package com.nylio.sendcam.detect

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker

interface PeopleFinder : AutoCloseable {
    fun find(picture: Bitmap, timeMs: Long): List<Person>

    /** Looks for one person in a part of the picture. The model finds a small climber far more often that way. */
    fun findIn(picture: Bitmap, part: Part): List<Person> = emptyList()
}

/** Everyone in the picture. When nobody is found, looks closely where the climber was a moment ago. t: the detector's time. */
fun PeopleFinder.look(picture: Bitmap, t: Double, detector: ClimbDetector): List<Person> {
    val found = find(picture, (t * 1000).toLong())
    val part = detector.focus(t, found.isNotEmpty(), picture.width, picture.height) ?: return found
    return findIn(picture, part)
}

/** Finds people in upright pictures. Not thread safe: create and use it on one thread. */
class PoseFinder(context: Context, gpu: Boolean = true) : PeopleFinder {
    private val landmarker = create(context, gpu, RunningMode.VIDEO, 3)
    private val close = create(context, gpu, RunningMode.IMAGE, 1) // now, because it takes a moment
    private var lastMs = -1L

    private fun create(context: Context, gpu: Boolean, mode: RunningMode, people: Int) =
        runCatching { create(context, if (gpu) Delegate.GPU else Delegate.CPU, mode, people) }
            .getOrElse { create(context, Delegate.CPU, mode, people) }

    private fun create(context: Context, delegate: Delegate, mode: RunningMode, people: Int) = PoseLandmarker.createFromOptions(
        context,
        PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(
                BaseOptions.builder().setModelAssetPath("pose_landmarker_full.task").setDelegate(delegate).build(),
            )
            .setRunningMode(mode)
            .setNumPoses(people)
            .setMinPoseDetectionConfidence(0.4f)
            .setMinPosePresenceConfidence(0.4f)
            .setMinTrackingConfidence(0.4f)
            .build(),
    )

    override fun find(picture: Bitmap, timeMs: Long): List<Person> {
        lastMs = maxOf(timeMs, lastMs + 1) // must always increase
        val result = landmarker.detectForVideo(BitmapImageBuilder(picture).build(), lastMs)
        return result.landmarks().map { marks -> Person(marks.map { Pt(it.x(), it.y()) }) }
    }

    override fun findIn(picture: Bitmap, part: Part): List<Person> {
        val cut = Bitmap.createBitmap(picture, part.x, part.y, part.side, part.side)
        val result = close.detect(BitmapImageBuilder(cut).build())
        if (cut !== picture) cut.recycle()
        return result.landmarks().map { marks ->
            Person(marks.map { Pt((it.x() * part.side + part.x) / picture.width, (it.y() * part.side + part.y) / picture.height) })
        }
    }

    override fun close() {
        landmarker.close()
        close.close()
    }
}
