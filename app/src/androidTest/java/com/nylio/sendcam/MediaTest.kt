package com.nylio.sendcam

import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nylio.sendcam.data.Albums
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.dateOf
import com.nylio.sendcam.data.importVideo
import com.nylio.sendcam.data.readVideo
import com.nylio.sendcam.data.saveForInstagram
import com.nylio.sendcam.data.updateCopy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Needs files/media/original.mp4 in the app's folder: a video straight from the phone's camera, 6 s or longer. */
@RunWith(AndroidJUnit4::class)
class MediaTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun importThenExport() = runBlocking<Unit> {
        val library = Library.get(context)
        val info = readVideo(context, Uri.fromFile(File(context.filesDir, "media/original.mp4")))!!
        assertTrue("the camera's date was not read", info.dateKnown)
        android.util.Log.i("MediaTest", "taken ${dateOf(info.takenAt)}, ${info.durationMs} ms")
        val session = library.newSession(info.takenAt)
        importVideo(context, info, session, true)
        val clip = library.sessions.filterNotNull().mapNotNull { all -> all.find { it.id == session }?.sends?.singleOrNull() }.first()
        val trimmed = clip.copy(trimStartMs = 1500, trimEndMs = 5500)
        val t = System.currentTimeMillis()
        val saved = saveForInstagram(context, trimmed)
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
                assertEquals(4000f, extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toFloat(), 150f)
                release()
            }
        } finally {
            context.contentResolver.delete(saved, null, null)
        }
    }

    @Test fun fullCopyWithoutSound() = runBlocking<Unit> {
        val library = Library.get(context)
        val file = File(context.filesDir, "media/original.mp4").copyTo(File(library.folder, "copy_test.mp4"), true)
        val before = library.albums.value
        library.setAlbums(Albums(sends = "Movies/SendCamTest"))
        val id = library.addClip(library.newSession(), file, System.currentTimeMillis(), 6000, 1500, 5500, true)
        library.setMuted(id, true).join()
        fun clip() = library.sessions.value!!.flatMap { it.clips }.single { it.id == id }
        try {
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
            library.setSend(listOf(id), false).join() // attempts are not copied, so the copy goes away
            updateCopy(context, library, clip())
            assertTrue(runCatching { context.contentResolver.openFileDescriptor(copy, "r")!!.close() }.isFailure)
        } finally {
            library.setAlbums(before)
            library.deleteClips(listOf(clip())).join()
        }
    }
}
