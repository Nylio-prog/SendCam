package com.nylio.sendcam.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.view.Surface
import com.nylio.sendcam.R
import com.nylio.sendcam.detect.Pace
import com.nylio.sendcam.detect.Shot
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** A finished video file. Times are on the System.nanoTime() clock, in microseconds. */
class Recorded(val file: File, val startUs: Long, val endUs: Long)

/**
 * Camera, encoder and rolling buffer. The camera is encoded all the time, but only the last seconds are kept
 * in memory. A clip therefore can begin before the moment it was asked for.
 */
class Recorder(
    private val context: Context,
    private val onPicture: (Shot) -> Unit, // about 10 per second, on the analysis thread
    private val rewindMinutes: Int = Rewind.DEFAULT_MINUTES,
    private val quality: Quality = Quality.FullHd,
    private val phoneMic: Boolean = false, // else Android chooses the microphone
    private val onError: (Int) -> Unit,
) {
    private val cameraThread = HandlerThread("camera").apply { start() }
    private val codecThread = HandlerThread("codec").apply { start() }
    private val analysisThread = HandlerThread("analysis").apply { start() }
    private val cameraHandler = Handler(cameraThread.looper)
    private val codecHandler = Handler(codecThread.looper)
    val analysisHandler = Handler(analysisThread.looper)

    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var request: CaptureRequest.Builder? = null
    private var screen: Surface? = null
    private var onScreen = true // as it is in the request
    @Volatile private var showing = true
    private var reader: ImageReader? = null
    private var encoder: MediaCodec? = null
    private var encoderSurface: Surface? = null
    private var audio: AudioLoop? = null
    private var sensorRotation = 90
    @Volatile private var running = false
    private var lastPictureUs = 0L

    // Only touched on the codec thread
    private val buffer = ArrayDeque<Sample>()
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var writer: Writer? = null

    /** The last minutes. Null if the phone is too full to keep them. */
    @Volatile var rewind: Rewind? = null
        private set

    var zoomRange: Range<Float> = Range(1f, 1f)
        private set

    @SuppressLint("MissingPermission") // the record screen asks first
    fun start(preview: Surface, zoom: Float) {
        wantedZoom = zoom
        if (running) return
        running = true
        showing = true
        try {
            val manager = context.getSystemService(CameraManager::class.java)
            val id = backCamera(manager)
            val info = manager.getCameraCharacteristics(id)
            sensorRotation = info[CameraCharacteristics.SENSOR_ORIENTATION] ?: 90
            if (Build.VERSION.SDK_INT >= 30) info[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]?.let { zoomRange = it }

            rewind = Rewind.open(context, rewindMinutes, quality)?.also { it.rotation = sensorRotation; it.resume() }
            startEncoder()
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                audio = AudioLoop().also { it.start() }
            }
            reader = ImageReader.newInstance(640, 360, ImageFormat.YUV_420_888, 3).apply {
                setOnImageAvailableListener({ r -> r.acquireLatestImage()?.use(::analyse) }, analysisHandler)
            }
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (!running) return device.close()
                    camera = device
                    openSession(device, preview)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    onError(R.string.error_other_app)
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    Log.e(TAG, "camera error $error")
                    onError(R.string.error_stopped)
                }
            }, cameraHandler)
        } catch (e: Exception) {
            Log.e(TAG, "start", e)
            onError(R.string.error_start)
        }
    }

    private fun openSession(device: CameraDevice, preview: Surface) {
        val targets = listOf(preview, encoderSurface!!, reader!!.surface)
        val callback = object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(s: CameraCaptureSession) {
                if (!running) return
                session = s
                screen = preview
                onScreen = true
                request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                    targets.forEach(::addTarget)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(30, 30))
                    set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
                }
                applyZoom.run()
            }

            override fun onConfigureFailed(s: CameraCaptureSession) = onError(if (quality == Quality.FullHd) R.string.error_refused else R.string.error_4k)
        }
        try {
            device.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR, targets.map { OutputConfiguration(it) },
                    { cameraHandler.post(it) }, callback,
                ),
            )
        } catch (e: Exception) {
            Log.e(TAG, "session", e)
            onError(R.string.error_start)
        }
    }

    @Volatile private var wantedZoom = 1f

    fun setZoom(zoom: Float) {
        wantedZoom = zoom
        cameraHandler.removeCallbacks(applyZoom) // a sliding finger asks faster than the camera answers
        cameraHandler.post(applyZoom)
    }

    /** Without a picture on the screen the camera uses less battery. Filming goes on. */
    fun showPicture(on: Boolean) {
        showing = on
        cameraHandler.post(applyZoom)
    }

    private val applyZoom = Runnable {
        val r = request ?: return@Runnable
        val s = screen
        if (s != null && showing != onScreen) {
            if (showing) r.addTarget(s) else r.removeTarget(s)
            onScreen = showing
        }
        if (Build.VERSION.SDK_INT >= 30) r.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRange.clamp(wantedZoom))
        runCatching { session?.setRepeatingRequest(r.build(), null, cameraHandler) }.onFailure { Log.w(TAG, "zoom", it) }
    }

    private fun startEncoder() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, quality.width, quality.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, quality.bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, 0.5f) // clips can begin at any of these
        }
        encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_HEVC).apply {
            setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit
                override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                    runCatching {
                        if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                            add(Sample(copy(codec.getOutputBuffer(index)!!, info), toNanoClock(info.presentationTimeUs), key, true))
                        }
                        codec.releaseOutputBuffer(index, false)
                    }
                }

                override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                    videoFormat = format
                    rewind?.setVideoFormat(format)
                }
                override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) = onError(R.string.error_encoder)
            }, codecHandler)
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoderSurface = createInputSurface()
            start()
        }
    }

    private fun copy(data: ByteBuffer, info: MediaCodec.BufferInfo) = ByteArray(info.size).also {
        data.position(info.offset)
        data.get(it)
    }

    private fun add(sample: Sample) {
        buffer.addLast(sample)
        while (buffer.first().timeUs < sample.timeUs - BUFFER_US) buffer.removeFirst()
        writer?.write(sample)
        rewind?.add(sample.data, sample.timeUs, sample.key, sample.video)
    }

    /** Starts writing a clip that begins at or just before this time, as far as the buffer goes back. */
    fun startClip(file: File, fromUs: Long) = codecHandler.post {
        val format = videoFormat ?: return@post
        writer?.finish()
        val samples = buffer.toList()
        val first = samples.indexOfLast { it.video && it.key && it.timeUs <= fromUs }
            .takeIf { it >= 0 } ?: samples.indexOfFirst { it.video && it.key }
        writer = Writer(file, format, audioFormat, sensorRotation).also { w ->
            if (first >= 0) samples.drop(first).forEach(w::write)
        }
    }

    /** Closes the clip. The callback runs on the codec thread, with null if nothing was written. */
    fun finishClip(done: (Recorded?) -> Unit) = codecHandler.post {
        val w = writer
        writer = null
        done(w?.finish())
    }

    /** The app plays a sound that the microphone hears for this long: it stays out of the videos. */
    fun hideSound(ms: Int) { audio?.patch?.hide(ms) }

    /** Releases the camera. Clips finished before this call are safe. */
    fun stop() {
        if (!running) return
        running = false
        val closed = CountDownLatch(1)
        cameraHandler.post {
            runCatching { session?.close() }
            runCatching { camera?.close() }
            session = null; camera = null; request = null; screen = null
            closed.countDown()
        }
        closed.await(2, TimeUnit.SECONDS)
        audio?.finish()
        audio = null
        val flushed = CountDownLatch(1)
        codecHandler.post {
            runCatching { writer?.finish() }
            writer = null
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            encoderSurface?.release()
            encoder = null; encoderSurface = null; videoFormat = null; audioFormat = null
            buffer.clear()
            flushed.countDown()
        }
        flushed.await(3, TimeUnit.SECONDS)
        Rewind.rest()
        val old = reader // the next start may come before this runs
        reader = null
        analysisHandler.post { old?.close() }
    }

    fun release() {
        stop()
        cameraThread.quitSafely()
        codecThread.quitSafely()
        analysisThread.quitSafely()
    }

    private fun analyse(image: Image) {
        val timeUs = toNanoClock(image.timestamp / 1000)
        if (!running || timeUs - lastPictureUs < 90_000) return
        lastPictureUs = timeUs
        val bright = image.planes[0]
        val light = Pace.light(image.width, image.height) { x, y -> bright.buffer.get(y * bright.rowStride + x * bright.pixelStride).toInt() and 255 }
        onPicture(Shot(timeUs / 1e6, light) { uprightBitmap(image, sensorRotation) })
    }

    /** Camera times come on one of two clocks, depending on the phone. Brings both to System.nanoTime(). */
    private fun toNanoClock(us: Long): Long {
        val nano = System.nanoTime() / 1000
        val boot = SystemClock.elapsedRealtimeNanos() / 1000
        return if (abs(us - boot) < abs(us - nano)) us - (boot - nano) else us
    }

    /** Microphone to AAC, on its own thread. */
    private inner class AudioLoop : Thread("audio") {
        @Volatile private var active = true
        val patch = Patch()

        fun finish() { active = false; join(1000) }

        @SuppressLint("MissingPermission")
        override fun run() {
            val rate = 48_000
            val size = maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 8192)
            var mic: AudioRecord? = null
            var codec: MediaCodec? = null
            try {
                mic = AudioRecord(MediaRecorder.AudioSource.CAMCORDER, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size * 2)
                // Before it starts, so that the microphone of earbuds is never opened
                if (phoneMic && !mic.setPreferredDevice(phoneMicrophone(context))) Log.w(TAG, "Android chooses the microphone")
                codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(
                        MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 1).apply {
                            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4096)
                        },
                        null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
                    )
                    start()
                }
                mic.startRecording()
                Log.i(TAG, "microphone type ${mic.routedDevice?.type}") // 15 is the phone's own
                val pcm = ByteArray(2048)
                val info = MediaCodec.BufferInfo()
                var nextUs = 0L
                while (active) {
                    val n = mic.read(pcm, 0, pcm.size)
                    if (n <= 0) continue
                    patch.process(pcm, n)
                    val lengthUs = n / 2 * 1_000_000L / rate
                    val now = System.nanoTime() / 1000 - lengthUs
                    if (abs(now - nextUs) > 100_000) nextUs = now // first time, or the clocks drifted apart
                    val i = codec.dequeueInputBuffer(20_000)
                    if (i >= 0) {
                        codec.getInputBuffer(i)!!.apply { clear(); put(pcm, 0, n) }
                        codec.queueInputBuffer(i, 0, n, nextUs, 0)
                    }
                    nextUs += lengthUs
                    while (true) {
                        val o = codec.dequeueOutputBuffer(info, 0)
                        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val f = codec.outputFormat
                            codecHandler.post { audioFormat = f; rewind?.audioFormat = f }
                        } else if (o >= 0) {
                            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                                val s = Sample(copy(codec.getOutputBuffer(o)!!, info), info.presentationTimeUs, false, false)
                                codecHandler.post { if (running) add(s) }
                            }
                            codec.releaseOutputBuffer(o, false)
                        } else break
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "No sound", e) // clips are still recorded, silently
            } finally {
                runCatching { mic?.stop() }
                runCatching { mic?.release() }
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
            }
        }
    }

    private companion object {
        const val TAG = "Recorder"
        const val BUFFER_US = 11_000_000L
    }
}

/** The phone's own microphone, whatever is connected to it. */
fun phoneMicrophone(context: Context): AudioDeviceInfo? = context.getSystemService(AudioManager::class.java)
    .getDevices(AudioManager.GET_DEVICES_INPUTS).find { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

/** Camera picture (YUV, sideways) to an upright bitmap. */
fun uprightBitmap(image: Image, rotation: Int): Bitmap {
    val w = image.width
    val h = image.height
    val (yp, up, vp) = image.planes
    val y = ByteArray(yp.buffer.remaining()).also { yp.buffer.get(it) }
    val u = ByteArray(up.buffer.remaining()).also { up.buffer.get(it) }
    val v = ByteArray(vp.buffer.remaining()).also { vp.buffer.get(it) }
    val turned = rotation % 180 == 90
    val outW = if (turned) h else w
    val outH = if (turned) w else h
    val out = IntArray(w * h)
    for (row in 0 until h) for (col in 0 until w) {
        val lum = (y[row * yp.rowStride + col * yp.pixelStride].toInt() and 255)
        val c = (row / 2) * up.rowStride + (col / 2) * up.pixelStride
        val cu = (u[c].toInt() and 255) - 128
        val cv = (v[c].toInt() and 255) - 128
        val r = (lum + 1.402f * cv).toInt().coerceIn(0, 255)
        val g = (lum - 0.344f * cu - 0.714f * cv).toInt().coerceIn(0, 255)
        val b = (lum + 1.772f * cu).toInt().coerceIn(0, 255)
        val at = when (rotation) {
            90 -> col * outW + (h - 1 - row)
            180 -> (h - 1 - row) * outW + (w - 1 - col)
            270 -> (w - 1 - col) * outW + row
            else -> row * outW + col
        }
        out[at] = (255 shl 24) or (r shl 16) or (g shl 8) or b
    }
    return Bitmap.createBitmap(out, outW, outH, Bitmap.Config.ARGB_8888)
}

private class Sample(val data: ByteArray, val timeUs: Long, val key: Boolean, val video: Boolean)

/** One mp4 file being written. */
private class Writer(private val file: File, video: MediaFormat, audio: MediaFormat?, rotation: Int) {
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply { setOrientationHint(rotation) }
    private val videoTrack = muxer.addTrack(video)
    private val audioTrack = audio?.let { muxer.addTrack(it) } ?: -1
    private var firstUs = -1L
    private var lastVideoUs = -1L
    private var lastAudioUs = -1L

    init { muxer.start() }

    fun write(s: Sample) {
        if (firstUs < 0) {
            if (!s.video || !s.key) return
            firstUs = s.timeUs
        }
        if (!s.video && audioTrack < 0) return
        val last = if (s.video) lastVideoUs else lastAudioUs
        if (s.timeUs < firstUs || s.timeUs <= last) return
        if (s.video) lastVideoUs = s.timeUs else lastAudioUs = s.timeUs
        val info = MediaCodec.BufferInfo().apply {
            set(0, s.data.size, s.timeUs - firstUs, if (s.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        }
        muxer.writeSampleData(if (s.video) videoTrack else audioTrack, ByteBuffer.wrap(s.data), info)
    }

    fun finish(): Recorded? {
        val ok = lastVideoUs > firstUs && runCatching { muxer.stop() }.onFailure { Log.e("Recorder", "muxer", it) }.isSuccess
        runCatching { muxer.release() }
        if (!ok) file.delete()
        return if (ok) Recorded(file, firstUs, lastVideoUs) else null
    }
}

/** Writes the last minutes to a video file. Slow, and safe to run while the camera goes on. Null if there is nothing. */
fun Rewind.saveTo(file: File, parts: List<Rewind.Part> = last()): Recorded? {
    val writer = Writer(file, videoFormat ?: return null, audioFormat, rotation)
    try {
        // The oldest parts may be overwritten just now. The writer then begins at the next picture that it can.
        for (part in parts) read(part)?.let { writer.write(Sample(it, part.timeUs, part.key, part.video)) }
    } catch (e: Exception) {
        Log.e("Recorder", "rewind", e)
        writer.finish()
        file.delete()
        return null
    }
    return writer.finish()
}
