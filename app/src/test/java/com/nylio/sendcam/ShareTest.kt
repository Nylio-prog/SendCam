package com.nylio.sendcam

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.nylio.sendcam.data.Clip
import com.nylio.sendcam.data.Kind
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.fileToShare
import com.nylio.sendcam.ui.SendCamTheme
import com.nylio.sendcam.ui.SessionScreen
import com.nylio.sendcam.ui.ShareSheet
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException

/** What other apps get when clips are shared. The video itself is only made on a phone (MediaTest). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class ShareTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val app = RuntimeEnvironment.getApplication()
    private lateinit var gallery: FakeGallery
    private lateinit var library: Library
    private var closed = false

    @Before fun start() {
        gallery = Robolectric.buildContentProvider(FakeGallery::class.java).create(MediaStore.AUTHORITY).get()
        library = Library(app).also { while (it.sessions.value == null) Thread.sleep(5) }
        val session = library.newSession()
        repeat(2) { i -> library.addClip(session, File(library.folder, "$i.mp4").apply { writeText("video") }, 1_798_800_000_000 + i * 60_000, 24_000, 5000, 17_000, Kind.SEND) }
    }

    private fun clips() = library.sessions.value!!.single().clips
    private fun copied(clip: Clip): Uri = MediaStore.Video.Media.EXTERNAL_CONTENT_URI.let { Uri.withAppendedPath(it, "${clip.id}") }.also {
        gallery.videos[clip.id] = "Movies/SendCam Sends"
        runBlocking { assertTrue(library.setCopied(clip, "$it")) }
    }
    private fun share(clips: List<Clip>, prepare: (Clip) -> Uri) {
        rule.setContent { SendCamTheme { Surface { ShareSheet(clips, library, { _, clip, _ -> prepare(clip) }) { closed = true } } } }
        rule.waitUntil(5000) { closed || runCatching { rule.onNodeWithText("Share").assertExists() }.isSuccess }
    }

    /** What the chosen app receives. */
    private fun sent(): Intent? = shadowOf(rule.activity).nextStartedActivity?.let {
        assertEquals(Intent.ACTION_CHOOSER, it.action)
        @Suppress("DEPRECATION") it.getParcelableExtra(Intent.EXTRA_INTENT)
    }
    @Suppress("DEPRECATION") private fun Intent.video() = getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
    @Suppress("DEPRECATION") private fun Intent.videos() = getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)

    @Test fun theCopyInTheGalleryIsSharedRightAway() {
        val copy = copied(clips()[0])
        share(listOf(clips()[0])) { error("nothing to prepare") }
        val intent = sent()!!
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("video/mp4", intent.type)
        assertEquals(copy, intent.video())
        assertTrue("the app may read it", intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0 && intent.clipData!!.getItemAt(0).uri == copy)
    }

    @Test fun oldOrRemovedCopiesAreNotShared() {
        clips().forEach(::copied)
        runBlocking { library.setCut(clips()[0].id, 6000, 17_000, .5f).join() } // trimmed after it was copied
        gallery.videos.remove(clips()[1].id) // deleted in the gallery
        val new = clips().associate { it.id to Uri.parse("content://new/${it.id}") }
        share(clips()) { new[it.id]!! }
        val intent = sent()!!
        assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
        assertEquals(clips().map { new[it.id] }, intent.videos())
        assertEquals(2, intent.clipData!!.itemCount)
    }

    @Test fun whatWorkedCanStillBeShared() {
        val (good, bad) = clips()
        share(clips()) { if (it.id == bad.id) throw IOException("full") else Uri.parse("content://new/${good.id}") }
        assertNull("the user decides", sent())
        rule.onNodeWithText("1 climb couldn't be saved. Check your free space and try again.").assertExists()
        rule.onNodeWithText("Share").performClick()
        rule.waitUntil(5000) { closed }
        assertEquals(Uri.parse("content://new/${good.id}"), sent()!!.video())
    }

    @Test fun selectedClipsCanBeShared() {
        clips().forEach(::copied)
        rule.setContent { SendCamTheme { Surface { SessionScreen(library.sessions.value!!.single(), library, {}, {}, {}, {}) } } }
        rule.onNodeWithText("Share").assertDoesNotExist()
        rule.onAllNodesWithContentDescription("Send, 12 s")[0].performTouchInput { longClick() }
        rule.onAllNodesWithContentDescription("Send, 12 s")[1].performClick()
        rule.onNodeWithText("Share").performClick()
        var intent: Intent? = null
        rule.waitUntil(5000) { sent()?.let { intent = it } != null }
        assertEquals(2, intent!!.videos()!!.size)
        rule.onNodeWithText("Film").assertExists() // nothing is selected any more
    }

    @Test fun aFileIsMadeOnceAndOnlyForThisCut() = runBlocking<Unit> {
        var made = 0
        suspend fun file(clip: Clip) = fileToShare(app, clip) { made++; it.writeText("${clip.trimStartMs}") }
        val clip = clips()[0]
        val first = file(clip)
        assertTrue(first.name, first.name.matches(Regex("Send_\\d{8}_\\d{6}\\.mp4")))
        assertEquals(first, file(clip))
        assertEquals(1, made)
        val other = file(clip.copy(trimStartMs = 7000))
        assertNotEquals(first, other)
        assertEquals("5000" to "7000", first.readText() to other.readText())
        assertNotEquals(first, file(clip.copy(muted = true)))
        val failed = clip.copy(trimEndMs = 9000)
        assertTrue(runCatching { fileToShare(app, failed) { it.writeText("half"); throw IOException("full") } }.isFailure)
        assertEquals("no half video is left", "5000", file(failed).readText())
        val folders = File(app.cacheDir, "share").listFiles()!!
        folders.forEach { it.setLastModified(System.currentTimeMillis() - 25 * 3_600_000L) }
        file(clip.copy(trimStartMs = 8000))
        assertEquals("old ones are deleted", 1, File(app.cacheDir, "share").list()!!.size)
    }
}
