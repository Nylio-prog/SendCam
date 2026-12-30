package com.nylio.sendcam

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nylio.sendcam.detect.ClimbDetector
import com.nylio.sendcam.detect.Event
import com.nylio.sendcam.detect.PoseFinder
import com.nylio.sendcam.detect.Pt
import com.nylio.sendcam.detect.Route
import com.nylio.sendcam.detect.WallMatcher
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs real recordings through the pose model and the detector on the phone. Push them first:
 * tools/push_replay.sh copies data/replay/NAME.mp4 (360x640, 10 fps)
 * and NAME.txt (startX,startY,finishX,finishY,matY). Results are in logcat, tag Replay.
 */
@RunWith(AndroidJUnit4::class)
class ReplayTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val videos = File(context.filesDir, "replay").listFiles { f -> f.extension == "mp4" }.orEmpty().sorted()

    private fun route(video: File): Route {
        val n = File(video.path.replace(".mp4", ".txt")).readText().trim().split(",").map { it.toFloat() }
        return Route(listOf(Pt(n[0], n[1])), listOf(Pt(n[2], n[3])), n[4])
    }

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
        for (video in videos) PoseFinder(context).use { finder ->
            val detector = ClimbDetector(route(video))
            val times = mutableListOf<Long>()
            val found = mutableListOf<String>()
            fun add() = detector.nextClimb().let { found += "%.1f-%.1f %s".format(it.start, it.end, it.result) }
            frames(video) { i, picture ->
                val t0 = System.nanoTime()
                val people = finder.find(picture, i * 100L)
                times += (System.nanoTime() - t0) / 1_000_000
                if (detector.step(i / 10.0, people) == Event.END) add()
            }
            detector.stop()
            if (detector.climb != null) add()
            times.sort()
            Log.i("Replay", "${video.name}: $found, pose ${times[times.size / 2]} ms, slowest 5% ${times[times.size * 95 / 100]} ms")
        }
    }

    @Test fun markersFollowTheWall() {
        check(videos.size > 1) { "push the recordings first" }
        val walls = videos.map { v ->
            MediaMetadataRetriever().run { setDataSource(v.path); getFrameAtIndex(10)!!.copy(Bitmap.Config.ARGB_8888, false).also { release() } }
        }
        val matcher = WallMatcher()
        for (a in videos.indices) {
            matcher.remember(walls[a], route(videos[a]))
            for (b in videos.indices) if (a != b) {
                val t0 = System.nanoTime()
                val got = matcher.locate(walls[b])
                Log.i("Replay", "wall ${videos[a].name} -> ${videos[b].name}: $got, tapped ${route(videos[b])}, ${(System.nanoTime() - t0) / 1_000_000} ms")
            }
        }
    }
}
