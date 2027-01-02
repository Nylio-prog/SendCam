package com.nylio.sendcam

import com.nylio.sendcam.data.Kind
import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.children
import com.nylio.sendcam.camera.Quality
import com.nylio.sendcam.data.CropPath
import com.nylio.sendcam.data.Cut
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.detect.Pt
import com.nylio.sendcam.ui.ClipScreen
import com.nylio.sendcam.ui.PlayerButtons
import com.nylio.sendcam.ui.SPEEDS
import com.nylio.sendcam.ui.SendCamTheme
import com.nylio.sendcam.ui.SettingsScreen
import com.nylio.sendcam.ui.Timeline
import com.nylio.sendcam.ui.precise
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The timeline of the player and the album settings. Pictures of them go to app/build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class PlayerScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val app = RuntimeEnvironment.getApplication()

    /** The library as the next start of the app finds it. Waits for it: two that load at once lock the database, and it would still be loading in the next test. */
    private fun restarted() = Library(app).also { while (it.sessions.value == null) Thread.sleep(5) }

    private fun show(content: @Composable () -> Unit) = rule.setContent { SendCamTheme { Surface { content() } } }

    private fun picture(name: String) {
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        val view = rule.activity.window.decorView
        val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread {
            hideVideo(view) // can't be drawn without a graphics card
            view.draw(Canvas(shot))
        }
        file.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun hideVideo(view: View) {
        if (view is TextureView) view.visibility = View.INVISIBLE
        if (view is ViewGroup) view.children.forEach(::hideVideo)
    }

    /** 20 s, of which 5 to 15 s are chosen. */
    private inner class Strip {
        var from by mutableFloatStateOf(5000f)
        var to by mutableFloatStateOf(15000f)
        var at by mutableFloatStateOf(8000f)
        var shown = -1f // the picture the player shows while trimming
        val ends = mutableListOf<String>()
        init {
            // Pictures of a real climb, if there are any on this PC (not in git)
            val pictures = File("../data/out/frames").listFiles().orEmpty().sorted().map { BitmapFactory.decodeFile(it.path) }
            show {
                Column(Modifier.padding(20.dp)) {
                    Timeline(20_000f, from, to, { at }, pictures, { at = it }, { ends += "time" }, { a, b, start -> from = a; to = b; shown = if (start) a else b }, { ends += if (it) "start" else "end" })
                }
            }
        }
        fun drag(fromMs: Float, toMs: Float, nudge: Float = 0f) = rule.onNodeWithContentDescription("Timeline").performTouchInput {
            val handle = 16.dp.toPx()
            fun x(ms: Float) = handle + ms / 20_000 * (width - 2 * handle)
            swipe(Offset(x(fromMs) + nudge * handle, centerY), Offset(x(toMs) + nudge * handle, centerY), 200)
        }
    }

    @Test fun dragMovesTimeOrOneEnd() {
        val strip = Strip()
        picture("timeline")
        strip.drag(10_000f, 12_500f)
        assertEquals(12_500f, strip.at, 60f)
        strip.drag(5000f, 7000f, nudge = -.5f) // holds the start handle, which sits left of the start
        assertEquals(7000f, strip.from, 60f)
        strip.drag(15_000f, 13_000f, nudge = .5f)
        assertEquals(13_000f, strip.to, 60f)
        assertEquals(listOf("time", "start", "end"), strip.ends)
        assertEquals("trimming leaves the time to the player", 12_500f, strip.at, 60f)
        strip.drag(18_000f, 2000f) // time outside the chosen part, across both handles
        assertEquals(2000f, strip.at, 60f)
        assertEquals(7000f, strip.from, 60f)
    }

    @Test fun endsCannotCross() {
        val strip = Strip()
        strip.drag(5000f, 19_000f, nudge = -.5f)
        assertEquals(14_500f, strip.from, 1f)
        strip.drag(15_000f, 0f, nudge = .8f)
        assertEquals(15_000f, strip.to, 1f)
        strip.drag(14_500f, -5000f, nudge = -.8f)
        assertEquals(0f, strip.from, 1f)
        strip.drag(0f, -5000f, nudge = -.5f) // already at the limit
        assertEquals("shows the start, not the other end", 0f, strip.shown, 1f)
        strip.drag(15_000f, 30_000f, nudge = .5f)
        assertEquals(20_000f, strip.to, 1f)
    }

    @Test fun tapMovesTimeAndScreenReadersCanTrim() {
        val strip = Strip()
        val line = rule.onNodeWithContentDescription("Timeline")
        strip.drag(9000f, 9000f)
        assertEquals(9000f, strip.at, 60f)
        val actions = line.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        rule.runOnUiThread { actions.single { it.label == "Start the clip here" }.action() }
        assertEquals(strip.at, strip.from, 1f)
        line.performSemanticsAction(SemanticsActions.SetProgress) { it(3000f) }
        assertEquals(3000f, strip.at, 1f)
        assertEquals("1:05.2", precise(65_240))
    }

    /** On the narrowest phone, with every button: the time must not move or resize anything while it runs. */
    @Test fun timeKeepsItsSize() {
        var at by mutableFloatStateOf(0f)
        var speed by mutableFloatStateOf(1f)
        var length by mutableStateOf(48_800L)
        var scale by mutableFloatStateOf(1f)
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Column(Modifier.width(320.dp)) {
                    Box(Modifier.testTag("row")) { PlayerButtons(true, {}, { at }, length, speed, {}, false, {}, true) }
                }
            }
        }
        for (s in listOf(1f, 1.3f, 2f)) for (l in listOf(48_800L, 754_300L)) for (v in SPEEDS) {
            scale = s; length = l; speed = v
            val seen = listOf(0f, 1_110f, 11_110f, 28_880f, 40_000f).map { ms ->
                at = ms
                rule.waitForIdle()
                val node = rule.onNodeWithText(precise(ms.toLong()) + " / " + precise(l), useUnmergedTree = true).fetchSemanticsNode()
                val layout = mutableListOf<TextLayoutResult>().also { list -> rule.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!(list) } }.single()
                assertEquals(1, layout.lineCount)
                assertTrue("cut at $s, $l, $v", layout.getLineRight(0) <= layout.layoutInput.constraints.maxWidth)
                Triple(rule.onNodeWithTag("row").fetchSemanticsNode().size, layout.getLineRight(0), layout.layoutInput.style.fontSize)
            }
            assertEquals("text size $s, length $l, speed $v: $seen", 1, seen.toSet().size)
            if (s == 1f && v == 1f && l == 48_800L) picture("player_time")
        }
    }

    @Test fun playerScreen() {
        val library = restarted()
        val file = File(library.folder, "a.mp4").apply { writeText("video") }
        val id = library.addClip(library.newSession(), file, System.currentTimeMillis(), 24_000, 5000, 17_000, Kind.SEND)
        rule.mainClock.autoAdvance = false // the player never rests
        show { library.sessions.value!!.let { all -> ClipScreen(all.flatMap { it.clips }.single { it.id == id }, all, library) { } } }
        rule.mainClock.advanceTimeBy(500)
        rule.onNodeWithContentDescription("Pause").assertExists()
        rule.onNodeWithText("Clip 0:12.0").assertExists()
        rule.onNodeWithText("Delete the rest").assertExists()
        rule.onNodeWithContentDescription("Crop follows you").assertDoesNotExist() // the movements of this clip are not known
        picture("player")
        rule.onNodeWithText("1×").performClick()
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithText("0.5×").assertExists()
        rule.onNodeWithContentDescription("Pause").performClick()
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithContentDescription("Play").assertExists()
        rule.onNodeWithContentDescription("Mute").performClick()
        val end = System.currentTimeMillis() + 5000
        while (!library.sessions.value!!.single().clips.single().muted && System.currentTimeMillis() < end) Thread.sleep(5)
        assertTrue(library.sessions.value!!.single().clips.single().muted)
    }

    @Test fun cropFollowsUntilItIsMovedByHand() {
        val library = restarted()
        val file = File(library.folder, "b.mp4").apply { writeText("video") }
        CropPath(1.25f, 0, List(240) { Pt(.5f, .65f - .0015f * it) }).write(File(library.folder, "b.path"))
        val id = library.addClip(library.newSession(), file, System.currentTimeMillis(), 24_000, 5000, 17_000, Kind.SEND)
        fun clip() = library.sessions.value!!.single().clips.single()
        fun wait(what: () -> Boolean) {
            val end = System.currentTimeMillis() + 5000
            while (!what() && System.currentTimeMillis() < end) { Thread.sleep(5); rule.mainClock.advanceTimeBy(50) }
            assertTrue(what())
        }
        runBlocking { library.setSaved(id, "content://x").join() }
        rule.mainClock.autoAdvance = false
        show { library.sessions.collectAsState().value!!.let { all -> ClipScreen(all.single().clips.single(), all, library) { } } }
        val switch = rule.onNodeWithContentDescription("Crop follows you")
        wait { rule.onAllNodesWithContentDescription("Crop follows you").fetchSemanticsNodes().isNotEmpty() }
        switch.assertIsOff().performClick()
        wait { clip().follows }
        assertEquals("still saved, but not with this crop", "content://x" to true, clip().savedUri to clip().savedOld)
        rule.mainClock.advanceTimeBy(200)
        switch.assertIsOn()
        picture("player_follows")
        rule.onNodeWithContentDescription("Video. Drag up or down to move the 4:5 crop.").performTouchInput { swipe(center, center + Offset(0f, 60f), 200) }
        wait { !clip().follows }
        wait { clip().cropCenter > .55f } // from where it was at 5 s, .575, a little down
        assertEquals("content://x", clip().savedUri)
        rule.mainClock.advanceTimeBy(200)
        switch.assertIsOff()
    }

    /** The mark of saved clips goes away with another trim only. Any other change asks for a new copy the next time. */
    @Test fun savedClipsStaySaved() = runBlocking {
        val library = restarted()
        val file = File(library.folder, "s.mp4").apply { writeText("video") }
        val id = library.addClip(library.newSession(), file, System.currentTimeMillis(), 24_000, 5000, 17_000, Kind.SEND)
        fun saved() = library.sessions.value!!.single().clips.single().let { it.savedUri to it.savedOld }
        suspend fun save() { library.setSaved(id, "content://x").join(); assertEquals("content://x" to false, saved()) }
        library.setFollows(id, true).join()
        assertEquals("never saved", null, saved().first)
        save()
        library.setCut(id, 5000, 17_000, .5f).join()
        assertEquals("nothing changed", "content://x" to false, saved())
        library.setCut(id, 5000, 17_000, .4f).join()
        assertEquals("content://x" to true, saved())
        library.setCut(id, 5000, 17_000, .4f).join()
        assertEquals("the copy still has the old crop", "content://x" to true, saved())
        save()
        library.setMuted(id, true).join()
        assertEquals("content://x" to true, saved())
        save()
        library.setFollows(id, false).join()
        assertEquals("content://x" to true, saved())
        save()
        library.setKind(listOf(id), Kind.GOOD).join()
        assertEquals("content://x" to false, saved())
        library.setCut(id, 5000, 16_000, .4f).join()
        assertEquals(null, saved().first)
    }

    @Test fun swipingShowsTheOtherClips() {
        val library = restarted()
        val session = library.newSession()
        fun add(n: Int, kind: Kind) = library.addClip(session, File(library.folder, "p$n.mp4").apply { writeText("video") }, 1_700_000_000_000 + n * 60_000, 30_000, 5000, 5000L + n * 1000, kind)
        add(7, Kind.ATTEMPT)
        val sends = listOf(10, 11, 12).map { add(it, Kind.SEND) }
        fun clip(id: Long) = library.sessions.value!!.single().clips.single { it.id == id }
        rule.mainClock.autoAdvance = false
        show { library.sessions.collectAsState().value!!.let { all -> ClipScreen(all.single().clips.single { it.id == sends[1] }, all, library) { } } }
        fun rest() = repeat(20) { Thread.sleep(5); rule.mainClock.advanceTimeBy(100) }
        fun swipe(by: Float) {
            rule.onNodeWithContentDescription("Video. Drag up or down to move the 4:5 crop.").performTouchInput { swipe(center, center + Offset(by * width, 0f), 150) }
            rest()
        }
        fun shows(seconds: Int) = rule.onNodeWithText("Clip 0:$seconds.0").assertExists()
        rest()
        shows(11)
        swipe(-.45f); shows(12)
        swipe(-.45f); shows(12) // the last one
        swipe(.45f); shows(11)
        swipe(.45f); shows(10)
        swipe(.45f); shows(10) // the first one, and not an attempt
        // A clip that is given another kind keeps its place, and changes reach the clip that is shown
        rule.onNodeWithText("Attempt").performClick()
        rest()
        assertEquals(Kind.ATTEMPT, clip(sends[0]).kind)
        shows(10)
        swipe(-.45f); shows(11)
        rule.onNodeWithContentDescription("Video. Drag up or down to move the 4:5 crop.").performTouchInput { swipe(center, center + Offset(0f, 200f), 200) }
        rest()
        assertTrue(clip(sends[1]).cropCenter > .51f)
        assertEquals(.5f, clip(sends[0]).cropCenter)
        picture("player_swiped")
        // The timeline is not part of the swipe
        rule.onNodeWithContentDescription("Timeline").performTouchInput { swipe(center, center - Offset(.4f * width, 0f), 150) }
        rest()
        shows(11)
        // After the rest was deleted, the crop must not bring the old trim back
        runBlocking { assertTrue(library.cut(clip(sends[1])) { _, to, _, _ -> to.writeText("video"); Cut(200, 11_400) }) }
        rest()
        rule.onNodeWithContentDescription("Video. Drag up or down to move the 4:5 crop.").performTouchInput { swipe(center, center + Offset(0f, 200f), 200) }
        rest()
        assertEquals(200L to 11_200L, clip(sends[1]).let { it.trimStartMs to it.trimEndMs })
    }

    @Test fun soundsCanBeTurnedOff() {
        val library = restarted()
        assertTrue(library.sounds.value && !library.follows.value)
        show { SettingsScreen(library) {} }
        rule.onNodeWithText("Sounds").performScrollTo().performClick()
        library.setFollows(true)
        restarted().let { assertFalse(it.sounds.value); assertTrue(it.follows.value) }
    }

    @Test fun phoneMicrophoneCanBeChosen() {
        val library = restarted()
        assertFalse("Android chooses by default", library.phoneMic.value)
        show { SettingsScreen(library) {} }
        rule.onNodeWithText("Phone microphone").performScrollTo().performClick()
        picture("settings_microphone")
        assertTrue(restarted().phoneMic.value)
    }

    @Test fun qualityCanBeChosen() {
        val library = restarted()
        assertEquals(Quality.FullHd, library.quality.value)
        var uhd by mutableStateOf(true)
        show { key(uhd) { SettingsScreen(library, { uhd }) {} } }
        rule.onNodeWithText("Video quality").performClick()
        rule.onNodeWithText("Full HD, about 110 MB/min").assertIsSelected()
        rule.onNodeWithText("4K, about 330 MB/min").performClick()
        assertEquals("after a restart", Quality.Uhd, restarted().quality.value)
        rule.onNodeWithText("(768 MB)", substring = true).assertExists() // the buffer grows with it
        library.setQuality(Quality.FullHd)
        rule.waitForIdle()
        picture("settings_quality")
        uhd = false
        rule.waitForIdle()
        rule.onNodeWithText("Video quality").performClick()
        rule.onNodeWithText("4K isn't available on this phone.").assertExists()
        assertEquals(0, rule.onAllNodesWithText("4K, about", substring = true).fetchSemanticsNodes().size)
    }

    @Test fun minutesCanBeChosen() {
        val library = restarted()
        show { SettingsScreen(library) {} }
        rule.onNodeWithText("Keeps the last 2 min", substring = true).assertExists()
        rule.onNodeWithText("Missed climbs").performClick()
        rule.onNodeWithText("2 min, 256 MB").assertIsSelected()
        rule.onNodeWithText("5 min, 640 MB").performClick()
        rule.onNodeWithText("Keeps the last 5 min", substring = true).assertExists()
        assertEquals("after a restart", 5, restarted().rewindMinutes.value)
    }

    @Test fun albumsCanBeChosen() {
        val library = restarted()
        show { SettingsScreen(library) {} }
        listOf("SendCam Sends", "SendCam Good Tries", "SendCam Attempts", "SendCam Instagram").forEach { rule.onNodeWithText(it).assertExists() }
        picture("albums")
        rule.onNodeWithText("Attempts").performScrollTo().performClick()
        rule.onNode(hasText("SendCam Attempts") and isSelectable()).assertIsSelected()
        rule.onNodeWithText("Another album").assertExists()
        rule.onNodeWithText("Don't copy").performClick()
        assertEquals(null, library.albums.value.attempts)
        assertEquals("Movies/SendCam Sends", library.albums.value.sends)
        rule.onNodeWithText("Not copied").assertExists()
        rule.onNodeWithText("For Instagram").performScrollTo().performClick()
        assertEquals(0, rule.onAllNodesWithText("Don't copy").fetchSemanticsNodes().size)
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Attempts").performScrollTo().performClick()
        rule.onNode(hasText("SendCam Attempts") and isSelectable()).performClick()
        assertEquals("Movies/SendCam Attempts", library.albums.value.attempts)
    }
}
