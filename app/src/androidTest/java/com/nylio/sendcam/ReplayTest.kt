package com.nylio.sendcam

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nylio.sendcam.detect.ClimbDetector
import com.nylio.sendcam.detect.Event
import com.nylio.sendcam.detect.Pace
import com.nylio.sendcam.detect.Shot
import com.nylio.sendcam.detect.BodyFinder
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs real recordings through the pose model and the detector on the phone. Push them first:
 * tools/push_replay.sh copies data/replay/NAME.mp4 (360x640, 10 fps). Results are in logcat, tag Replay.
 */
@RunWith(AndroidJUnit4::class)
class ReplayTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val videos = File(context.filesDir, "replay").listFiles { f -> f.extension == "mp4" }.orEmpty().sorted()

    private fun frames(video: File, block: (Int, Bitmap) -> Unit) = MediaMetadataRetriever().run {
        setDataSource(video.path)
        val count = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)!!.toInt()
        for (from in 0 until count step 20) {
            getFramesAtIndex(from, minOf(20, count - from)).forEachIndexed { i, b -> block(from + i, b.copy(Bitmap.Config.ARGB_8888, false)) }
        }
        release()
    }

    @Test fun climbs() {
        check(videos.isNotEmpty()) { "push the recordings first" }
        for (video in videos) BodyFinder(context).use { finder ->
            val detector = ClimbDetector()
            val times = mutableListOf<Long>()
            var busy = 0L
            var pictures = 0
            val found = mutableListOf<String>()
            val poses = StringBuilder()
            fun add() = detector.nextClimb().let { found += "%.1f-%.1f %s, let go %.1f".format(it.start, it.end, it.result, it.letGo) }
            frames(video) { i, picture ->
                pictures++
                val t0 = System.nanoTime()
                // as the app looks at them: only some while nobody climbs
                val pixels = IntArray(picture.width * picture.height).also { picture.getPixels(it, 0, picture.width, 0, 0, picture.width, picture.height) }
                val light = Pace.light(picture.width, picture.height) { x, y -> pixels[y * picture.width + x].let { (77 * (it shr 16 and 255) + 150 * (it shr 8 and 255) + 29 * (it and 255)) shr 8 } }
                val people = finder.find(Shot(i / 10.0, light) { picture }, detector.climb != null, detector.climber)
                busy += System.nanoTime() - t0
                if (people == null) return@frames
                times += (System.nanoTime() - t0) / 1_000_000
                people.ifEmpty { listOf(null) }.forEach { p -> poses.appendLine("${i / 10.0}" + p?.points.orEmpty().joinToString("") { ",%.5f,%.5f".format(java.util.Locale.ROOT, it.x, it.y) }) }
                if (detector.step(i / 10.0, people) == Event.END) add()
            }
            detector.stop()
            if (detector.climb != null) add()
            // what the phone sees, for prototype/evaluate.py (tools/pull_poses.sh)
            File(context.getExternalFilesDir(null), "${video.nameWithoutExtension}.csv").writeText("$poses")
            times.sort()
            Log.i("Replay", "${video.name}: $found, pose ${times[times.size / 2]} ms, slowest 5% ${times[times.size * 95 / 100]} ms, busy ${busy / 1_000_000 / pictures}% of the time")
        }
    }
}
