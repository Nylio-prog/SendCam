package com.nylio.sendcam

import com.nylio.sendcam.data.Kind
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import android.content.ContentValues
import android.provider.MediaStore
import com.nylio.sendcam.data.sortCopies
import com.nylio.sendcam.data.Albums
import com.nylio.sendcam.data.CropPath
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.cutVideo
import com.nylio.sendcam.data.dateOf
import com.nylio.sendcam.data.importVideo
import com.nylio.sendcam.data.readVideo
import com.nylio.sendcam.data.saveForInstagram
import com.nylio.sendcam.data.updateCopy
import com.nylio.sendcam.data.videoToShare
import com.nylio.sendcam.detect.Pt
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Needs files/media/original.mp4 in the app's folder: a video straight from the phone's camera, 16 s or longer. */
@RunWith(AndroidJUnit4::class)
class MediaTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun importThenExport() = runBlocking<Unit> {
        val library = Library.get(context)
        val info = readVideo(context, Uri.fromFile(File(context.filesDir, "media/original.mp4")))!!
        assertTrue("the camera's date was not read", info.dateKnown)
        android.util.Log.i("MediaTest", "taken ${dateOf(info.takenAt)}, ${info.durationMs} ms")
        val session = library.newSession(info.takenAt)
        importVideo(context, info, session, Kind.SEND)
        val clip = library.sessions.filterNotNull().mapNotNull { all -> all.find { it.id == session }?.sends?.singleOrNull() }.first()
        val trimmed = clip.copy(trimStartMs = 1500, trimEndMs = 15500)
        val t = System.currentTimeMillis()
        val parts = mutableListOf<Float>()
        val saved = saveForInstagram(context, trimmed) { parts += it }
        android.util.Log.i("MediaTest", "progress $parts")
        assertTrue("progress $parts", parts.size > 2 && parts == parts.sorted() && parts.last() > .5f)
        android.util.Log.i("MediaTest", "exported in ${System.currentTimeMillis() - t} ms")
        try {
            context.contentResolver.openInputStream(saved)!!.use { i -> File(context.getExternalFilesDir(null), "exported.mp4").outputStream().use { i.copyTo(it) } }
            MediaMetadataRetriever().run {
                setDataSource(context, saved)
                fun int(key: Int) = extractMetadata(key)!!.toInt()
                val stored = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) to int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                // Phones store portrait video on its side with a rotation of 90.
                val shown = if (int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 == 0) stored else stored.second to stored.first
                assertEquals(1080 to 1350, shown)
                assertEquals(14_000f, extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toFloat(), 150f)
                release()
            }
        } finally {
            context.contentResolver.delete(saved, null, null)
        }
    }

    @Test fun cutKeepsExactlyTheChosenPart() {
        val source = File(context.filesDir, "media/original.mp4")
        val out = File(context.cacheDir, "cut_test.mp4")
        fun <T> look(file: File, what: MediaMetadataRetriever.() -> T) = MediaMetadataRetriever().run { setDataSource(file.path); what().also { release() } }
        fun MediaMetadataRetriever.small(ms: Long) = getScaledFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 64, 64)!!
        try {
            val t = System.currentTimeMillis()
            val cut = cutVideo(source, out, 2300, 5100)
            android.util.Log.i("MediaTest", "cut in ${System.currentTimeMillis() - t} ms, starts at ${cut.startMs}, ${cut.durationMs} ms, ${source.length()} -> ${out.length()} bytes")
            assertTrue(cut.startMs in 0..1100 && cut.durationMs in 2700..4300)
            for (key in listOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)) {
                assertEquals(look(source) { extractMetadata(key) }, look(out) { extractMetadata(key) })
            }
            for (ms in listOf(0L, 1400L, 2700L)) { // the same pictures at the same times
                val a = look(source) { small(2300 + ms) }
                val b = look(out) { small(cut.startMs + ms) }
                var off = 0L
                for (x in 0 until a.width) for (y in 0 until a.height) off += kotlin.math.abs(android.graphics.Color.green(a.getPixel(x, y)) - android.graphics.Color.green(b.getPixel(x, y)))
                assertTrue("picture at $ms ms differs by ${off / (a.width * a.height)}", off / (a.width * a.height) < 4)
            }
        } finally { out.delete() }
    }

    @Test fun fullCopyWithoutSound() = runBlocking<Unit> {
        val library = Library.get(context)
        val file = File(context.filesDir, "media/original.mp4").copyTo(File(library.folder, "copy_test.mp4"), true)
        val before = library.albums.value
        library.setAlbums(Albums("Movies/SendCamTest", null))
        val id = library.addClip(library.newSession(), file, System.currentTimeMillis(), 6000, 1500, 5500, Kind.SEND)
        library.setMuted(id, true).join()
        fun clip() = library.sessions.value!!.flatMap { it.clips }.single { it.id == id }
        try {
            val shared = videoToShare(context, clip())
            MediaMetadataRetriever().run {
                setDataSource(context, shared)
                assertEquals(4000f, extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toFloat(), 150f)
                assertEquals(null, extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                release()
            }
            updateCopy(context, library, clip())
            val copy = Uri.parse(clip().copyUri)
            MediaMetadataRetriever().run {
                setDataSource(context, copy)
                val w = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt()
                val h = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt()
                assertEquals("the whole picture", 16f / 9, maxOf(w, h).toFloat() / minOf(w, h), .02f)
                assertEquals(4000f, extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toFloat(), 150f)
                assertEquals(null, extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                release()
            }
            library.setKind(listOf(id), Kind.ATTEMPT).join() // attempts are not copied, so the copy goes away
            updateCopy(context, library, clip())
            assertTrue(runCatching { context.contentResolver.openFileDescriptor(copy, "r")!!.close() }.isFailure)
        } finally {
            library.setAlbums(before)
            library.deleteClips(listOf(clip())).join()
        }
    }

    /** The real gallery must let the app move its own copies, and keep their addresses. */
    @Test fun oldCopiesMoveToTheirAlbum() {
        val resolver = context.contentResolver
        val copy = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Attempt_test.mp4"); put(MediaStore.Video.Media.MIME_TYPE, "video/mp4"); put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/SendCam")
        })!!
        try {
            resolver.openOutputStream(copy)!!.use { o -> File(context.filesDir, "media/original.mp4").inputStream().use { it.copyTo(o) } }
            assertTrue(sortCopies(context, Albums()))
            resolver.query(copy, arrayOf(MediaStore.Video.Media.RELATIVE_PATH), null, null, null)!!.use { it.moveToFirst(); assertEquals("Movies/SendCam Attempts/", it.getString(0)) }
            resolver.openFileDescriptor(copy, "r")!!.use { assertEquals(File(context.filesDir, "media/original.mp4").length(), it.statSize) }
        } finally { resolver.delete(copy, null, null) }
    }

    /** Every picture of the export must show the part of the video where the path was at that moment. */
    @Test fun cropFollowsThePath() = runBlocking<Unit> {
        val library = Library.get(context)
        val file = File(context.filesDir, "media/original.mp4").copyTo(File(library.folder, "follow_test.mp4"), true)
        val path = CropPath(1.25f, 0, List(60) { Pt(.42f + .002f * it, .7f - .006f * it) })
        path.write(File(library.folder, "follow_test.path"))
        val id = library.addClip(library.newSession(), file, System.currentTimeMillis(), 6000, 1500, 5500, Kind.SEND, follows = true)
        fun clip() = library.sessions.value!!.flatMap { it.clips }.single { it.id == id }
        fun picture(ms: Long, set: MediaMetadataRetriever.() -> Unit) = MediaMetadataRetriever().run { set(); getFrameAtTime(ms * 1000, MediaMetadataRetriever.OPTION_CLOSEST)!!.also { release() } }
        var saved: Uri? = null
        try {
            saved = saveForInstagram(context, clip())
            for (ms in listOf(0L, 1500L, 3500L)) {
                val got = Bitmap.createScaledBitmap(picture(ms) { setDataSource(context, saved) }, 64, 80, true)
                val whole = picture(1500 + ms) { setDataSource(file.path) }
                fun off(at: Pt): Long {
                    val w = (whole.width * path.width).toInt(); val h = (whole.height * path.height).toInt()
                    val part = Bitmap.createBitmap(whole, ((at.x * whole.width - w / 2).toInt()).coerceIn(0, whole.width - w), ((at.y * whole.height - h / 2).toInt()).coerceIn(0, whole.height - h), w, h)
                    val want = Bitmap.createScaledBitmap(part, 64, 80, true)
                    var sum = 0L
                    for (x in 0 until 64) for (y in 0 until 80) sum += kotlin.math.abs(android.graphics.Color.green(got.getPixel(x, y)) - android.graphics.Color.green(want.getPixel(x, y)))
                    return sum / (64 * 80)
                }
                val right = off(path.at(1500 + ms))
                android.util.Log.i("MediaTest", "followed crop at $ms ms: off by $right, a still one by ${off(Pt(.5f, .5f))}")
                assertTrue("picture at $ms ms differs by $right", right < 10)
            }
        } finally {
            saved?.let { context.contentResolver.delete(it, null, null) }
            library.deleteClips(listOf(clip())).join()
        }
    }
}
