package com.nylio.sendcam.detect

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel

/** One picture of the camera. t in seconds. Only turned into a bitmap if it is looked at, as that takes battery too. */
class Shot(val t: Double, val light: FloatArray, val picture: () -> Bitmap)

interface PeopleFinder : AutoCloseable {
    /** Null if this picture was not looked at. climber: who of the people found before is the climber. */
    fun find(shot: Shot, climbing: Boolean, climber: Person?): List<Person>?
}

/** Finds the bodies of people in upright pictures that follow each other. Not thread safe: create and use it on one thread. */
class BodyFinder(context: Context) : PeopleFinder {
    private val people = Yolox(context.model("yolox_nano.onnx"))
    private val pose = RtmPose(context.model("rtmpose_m_feet.onnx"))
    private val tracker = Tracker(pose::find, people::find)
    private val pace = Pace()
    private var pixels = IntArray(0)
    private var last = emptyList<Pair<Person, Body>>()

    override fun find(shot: Shot, climbing: Boolean, climber: Person?): List<Person>? =
        when (pace.next(shot.t, shot.light, climbing, last.isNotEmpty())) {
            Pace.Do.LOOK -> look(shot.picture(), climber)
            Pace.Do.SAME -> last.map { it.first }
            Pace.Do.SKIP -> null
        }

    /** Looks at the picture in any case. */
    fun look(picture: Bitmap, climber: Person? = null): List<Person> {
        val w = picture.width
        val h = picture.height
        if (pixels.size != w * h) pixels = IntArray(w * h)
        picture.getPixels(pixels, 0, w, 0, 0, w, h)
        last = tracker.find(Picture(w, h, pixels), last.find { it.first === climber }?.second).map { it.toPerson(w, h) to it }
        return last.map { it.first }
    }

    override fun close() {
        pose.close()
        people.close()
    }

    /** Read straight from the app's file, without a copy in memory. */
    private fun Context.model(name: String): ByteBuffer = assets.openFd(name).use { f ->
        FileInputStream(f.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, f.startOffset, f.declaredLength) }
    }
}

/** A model that looks at a picture of this size. */
abstract class Model(file: ByteBuffer, private val width: Int, private val height: Int) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(4)
        it.addConfigEntry("session.intra_op.allow_spinning", "0") // saves battery between two pictures
        env.createSession(file, it)
    }

    /** What the model looks at: one colour after the other. */
    protected val input = FloatArray(3 * width * height)
    private val buffer: FloatBuffer = ByteBuffer.allocateDirect(input.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    protected fun <T> run(read: (OrtSession.Result) -> T): T {
        buffer.rewind()
        buffer.put(input)
        buffer.rewind()
        return OnnxTensor.createTensor(env, buffer, longArrayOf(1, 3, height.toLong(), width.toLong())).use { t ->
            session.run(mapOf(session.inputNames.first() to t)).use(read)
        }
    }

    override fun close() = session.close()
}

/** RTMPose: the body of the person in a box, also when parts of it are hidden. */
class RtmPose(file: ByteBuffer) : Model(file, PoseImage.WIDTH, PoseImage.HEIGHT) {
    fun find(picture: Picture, box: Box): Body {
        PoseImage.fill(picture, box, input)
        @Suppress("UNCHECKED_CAST")
        return run { out -> PoseImage.read((out[0].value as Array<Array<FloatArray>>)[0], (out[1].value as Array<Array<FloatArray>>)[0], box) }
    }
}

/** YOLOX: where people are in the whole picture. */
class Yolox(file: ByteBuffer) : Model(file, SIZE, SIZE) {
    fun find(picture: Picture): List<Box> {
        val k = minOf(SIZE / picture.height.toFloat(), SIZE / picture.width.toFloat())
        val w = (picture.width * k).toInt()
        val h = (picture.height * k).toInt()
        input.fill(114f)
        val size = SIZE * SIZE
        val stepX = picture.width / w.toFloat()
        val stepY = picture.height / h.toFloat()
        for (y in 0 until h) for (x in 0 until w) picture.at((x + .5f) * stepX - .5f, (y + .5f) * stepY - .5f, true) { color, v ->
            input[(2 - color) * size + y * SIZE + x] = v // blue first
        }
        return run { out ->
            val found = (out[0] as OnnxTensor).floatBuffer
            List(found.remaining() / 5) { i -> List(5) { found[5 * i + it] } }.filter { it[4] > LEAST }.map { Box(it[0] / k, it[1] / k, it[2] / k, it[3] / k) }
        }
    }

    private companion object {
        const val SIZE = 416
        const val LEAST = 0.3f
    }
}
