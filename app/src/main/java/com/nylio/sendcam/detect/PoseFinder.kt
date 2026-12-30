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
}

/** Finds people in upright pictures. Not thread safe: create and use it on one thread. */
class PoseFinder(context: Context, gpu: Boolean = true) : PeopleFinder {
    private val landmarker = runCatching { create(context, if (gpu) Delegate.GPU else Delegate.CPU) }
        .getOrElse { create(context, Delegate.CPU) }
    private var lastMs = -1L

    private fun create(context: Context, delegate: Delegate) = PoseLandmarker.createFromOptions(
        context,
        PoseLandmarker.PoseLandmarkerOptions.builder()
            .setBaseOptions(
                BaseOptions.builder().setModelAssetPath("pose_landmarker_full.task").setDelegate(delegate).build(),
            )
            .setRunningMode(RunningMode.VIDEO)
            .setNumPoses(3)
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

    override fun close() = landmarker.close()
}
