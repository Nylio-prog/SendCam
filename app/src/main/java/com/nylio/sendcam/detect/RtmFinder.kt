package com.nylio.sendcam.detect

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.vision.core.RunningMode
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel

/** The RTMPose model. Not thread safe. */
class RtmPose(model: ByteBuffer) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(4)
        it.addConfigEntry("session.intra_op.allow_spinning", "0") // saves battery between two pictures
        env.createSession(model, it)
    }
    private val input = FloatArray(3 * PoseImage.WIDTH * PoseImage.HEIGHT)
    private val buffer: FloatBuffer = ByteBuffer.allocateDirect(input.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    fun find(picture: Picture, box: Box): Body {
        PoseImage.fill(picture, box, input)
        buffer.rewind()
        buffer.put(input)
        buffer.rewind()
        return OnnxTensor.createTensor(env, buffer, longArrayOf(1, 3, PoseImage.HEIGHT.toLong(), PoseImage.WIDTH.toLong())).use { t ->
            session.run(mapOf(session.inputNames.first() to t)).use { out ->
                @Suppress("UNCHECKED_CAST")
                PoseImage.read((out[0].value as Array<Array<FloatArray>>)[0], (out[1].value as Array<Array<FloatArray>>)[0], box)
            }
        }
    }

    override fun close() = session.close()
}

/** RTMPose for the bodies, MediaPipe to find where people are. Not thread safe: create and use it on one thread. */
class RtmFinder(context: Context) : PeopleFinder {
    private val pose = RtmPose(
        context.assets.openFd("rtmpose_m_feet.onnx").use { f ->
            FileInputStream(f.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, f.startOffset, f.declaredLength) }
        },
    )
    private val people = runCatching { landmarker(context, true, RunningMode.IMAGE, 3) }.getOrElse { pose.close(); throw it }
    private var bitmap: Bitmap? = null
    private val tracker = Tracker(pose::find) { p ->
        people.detect(BitmapImageBuilder(bitmap!!).build()).landmarks().map { m ->
            Box(m.minOf { it.x() } * p.width, m.minOf { it.y() } * p.height, m.maxOf { it.x() } * p.width, m.maxOf { it.y() } * p.height)
        }
    }
    private var pixels = IntArray(0)

    override fun find(picture: Bitmap, timeMs: Long): List<Person> {
        val (w, h) = picture.width to picture.height
        if (pixels.size != w * h) pixels = IntArray(w * h)
        picture.getPixels(pixels, 0, w, 0, 0, w, h)
        bitmap = picture
        return tracker.find(Picture(w, h, pixels)).map { it.toPerson(w, h) }
    }

    override fun close() {
        pose.close()
        people.close()
    }
}

/** RTMPose, or MediaPipe alone on a phone where RTMPose does not run or is too slow to follow a climb. */
class BestFinder(private val better: () -> PeopleFinder, private val lighter: () -> PeopleFinder, private val clock: () -> Long = System::nanoTime) : PeopleFinder {
    constructor(context: Context) : this({ RtmFinder(context) }, { PoseFinder(context) })

    var isBetter = true // uses RTMPose
        private set
    private var finder = runCatching(better).getOrElse { e -> Log.e("BestFinder", "RTMPose", e); isBetter = false; lighter() }
    private val times = ArrayDeque<Long>()

    override fun find(picture: Bitmap, timeMs: Long): List<Person> {
        if (!isBetter) return finder.find(picture, timeMs)
        val from = clock()
        val found = try {
            finder.find(picture, timeMs)
        } catch (e: Exception) {
            Log.e("BestFinder", "RTMPose", e)
            return change().find(picture, timeMs)
        }
        times += (clock() - from) / 1_000_000
        if (times.size > PICTURES) times.removeFirst()
        if (times.size == PICTURES && times.sorted()[PICTURES / 2] > SLOW_MS) change()
        return found
    }

    private fun change(): PeopleFinder {
        Log.w("BestFinder", "uses MediaPipe alone, times $times")
        isBetter = false
        runCatching { finder.close() }
        finder = lighter()
        return finder
    }

    override fun findIn(picture: Bitmap, part: Part) = finder.findIn(picture, part)
    override fun close() = finder.close()

    private companion object {
        const val PICTURES = 40 // 4 seconds
        const val SLOW_MS = 120 // half of the pictures take longer: fewer than 8 per second are left
    }
}
