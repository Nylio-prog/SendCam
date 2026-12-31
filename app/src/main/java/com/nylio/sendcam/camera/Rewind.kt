package com.nylio.sendcam.camera

import android.content.Context
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.io.RandomAccessFile

/**
 * The last minutes of encoded video and sound, for climbs that were not filmed. They go round in one file of a
 * fixed size, because they would be too much for the memory. Kept when the camera stops, so that a locked phone
 * or a visit to another app loses nothing; the time in between is left out.
 */
class Rewind(private val file: File, private val capacity: Long, private val lengthUs: Long = 2 * MINUTE_US) : AutoCloseable {
    /** timeUs runs on without gaps. wallMs is the real time it was filmed. */
    class Part internal constructor(internal val at: Long, val size: Int, val timeUs: Long, val wallMs: Long, val key: Boolean, val video: Boolean) {
        internal var gone = false
    }

    private val store = RandomAccessFile(file, "rw")
    private val parts = ArrayDeque<Part>()
    private var head = 0L
    private var shift: Long? = null // from the camera's clock to timeUs
    private var broken = false
    private var held = false
    private var waitForKey = true

    var videoFormat: MediaFormat? = null
        private set
    var audioFormat: MediaFormat? = null
    var rotation = 90

    /** The camera starts again. */
    @Synchronized fun resume(now: Long = System.currentTimeMillis()) {
        restart()
        if (parts.isNotEmpty() && now - parts.last().wallMs > TOO_OLD_MS) clear()
    }

    /** While held nothing is added, so that the last minutes stay those before this moment. Clips are filmed all the same. */
    @Synchronized fun hold(on: Boolean) {
        held = on
        if (!on) restart()
    }

    private fun restart() {
        shift = null
        waitForKey = true // the pictures up to the next key picture build on ones that are missing
    }

    /** Pictures of another encoder setup can't go into the same video. */
    @Synchronized fun setVideoFormat(format: MediaFormat) {
        if (videoFormat?.getByteBuffer("csd-0") != format.getByteBuffer("csd-0")) clear()
        videoFormat = format
    }

    /** Never throws: this must not disturb the filming. */
    @Synchronized fun add(data: ByteArray, timeUs: Long, key: Boolean, video: Boolean, wallMs: Long = System.currentTimeMillis()) {
        if (broken || held || data.size > capacity) return
        if (waitForKey && !(video && key)) return
        waitForKey = false
        try {
            if (head + data.size > capacity) {
                while (parts.isNotEmpty() && parts.first().at >= head) parts.removeFirst().gone = true
                head = 0
            }
            while (parts.isNotEmpty() && parts.first().let { it.at < head + data.size && it.at + it.size > head }) parts.removeFirst().gone = true
            store.seek(head)
            store.write(data)
            val by = shift ?: ((parts.lastOrNull()?.let { it.timeUs + FRAME_US } ?: 0L) - timeUs).also { shift = it }
            parts.addLast(Part(head, data.size, timeUs + by, wallMs, key, video))
            head += data.size
        } catch (e: Exception) {
            Log.e("Rewind", "add", e) // most likely the phone is full
            broken = true
            clear()
        }
    }

    /** The last minutes, from the picture that a video can begin with. */
    @Synchronized fun last(): List<Part> {
        val end = parts.lastOrNull()?.timeUs ?: return emptyList()
        val all = parts.toList()
        val first = all.indexOfFirst { it.video && it.key && it.timeUs >= end - lengthUs }
        return if (first < 0) emptyList() else all.subList(first, all.size)
    }

    fun lengthMs(): Long = last().let { if (it.isEmpty()) 0 else (it.last().timeUs - it.first().timeUs) / 1000 }

    /** Null if newer pictures have taken its place. */
    @Synchronized fun read(part: Part): ByteArray? {
        if (part.gone || broken) return null
        return ByteArray(part.size).also { store.seek(part.at); store.readFully(it) }
    }

    @Synchronized fun clear() {
        parts.forEach { it.gone = true }
        parts.clear()
        head = 0
        restart()
    }

    @Synchronized override fun close() {
        clear()
        broken = true
        store.close()
        file.delete()
    }

    companion object {
        /** What the user can choose from. */
        val MINUTES = listOf(1, 2, 3, 5)
        const val DEFAULT_MINUTES = 2
        private const val MINUTE_US = 60_000_000L
        private const val FRAME_US = 33_333L
        private const val TOO_OLD_MS = 10 * 60_000L
        private const val SPARE = 500L * 1024 * 1024 // left free for the clips themselves

        private val main by lazy { Handler(Looper.getMainLooper()) }
        private var instance: Rewind? = null
        private var asked: Pair<Int, Quality>? = null
        private val forget = Runnable { synchronized(this) { instance?.close(); instance = null } }

        private fun file(context: Context) = File(context.cacheDir, "rewind.bin")

        /** The most minutes that fit, up to the wanted ones. Null if the phone is too full for any. */
        internal fun fitting(wanted: Int, freeBytes: Long, quality: Quality = Quality.FullHd) =
            MINUTES.lastOrNull { it <= wanted && bytes(it, quality) + SPARE < freeBytes }

        private fun bytes(minutes: Int, quality: Quality) = minutes * quality.mbPerMinute * 1024L * 1024

        /** For the camera. Null if the phone is too full. */
        fun open(context: Context, minutes: Int, quality: Quality = Quality.FullHd): Rewind? = synchronized(this) {
            main.removeCallbacks(forget)
            instance?.takeIf { !it.broken && asked == minutes to quality } ?: runCatching {
                instance?.close()
                file(context).delete()
                fitting(minutes, context.cacheDir.usableSpace, quality)?.let { Rewind(file(context), bytes(it, quality), it * MINUTE_US) }
            }.getOrNull().also { instance = it; asked = minutes to quality }
        }

        /** The camera stopped. What was filmed is kept for a while, then its space is given back. */
        fun rest() { main.removeCallbacks(forget); main.postDelayed(forget, TOO_OLD_MS) }

        /** Removes what an earlier run of the app left behind. */
        fun tidy(context: Context) = synchronized(this) { if (instance == null) file(context).delete() }
    }
}
