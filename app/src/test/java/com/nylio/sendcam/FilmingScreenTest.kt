package com.nylio.sendcam

import com.nylio.sendcam.data.Kind
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.nylio.sendcam.camera.RecordState
import com.nylio.sendcam.camera.Saved
import com.nylio.sendcam.ui.Live
import com.nylio.sendcam.ui.MissedSheet
import com.nylio.sendcam.ui.SendCamTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The buttons of the filming screen: zoom and a missed climb, on the real filming screen without a camera. Pictures go to app/build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class FilmingScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var zoom by mutableFloatStateOf(1f)
    private var state by mutableStateOf(RecordState(widest = .6f, closest = 30f, saved = Saved(1, Kind.ATTEMPT)))

    private var missed by mutableStateOf(false)
    private var rewindMs: Long? = 120_000
    private var corrected: Kind? = null
    private var rescued: Kind? = null
    private var trimmed = 0L
    private var follows by mutableStateOf(false)

    @Before fun show() = rule.setContent {
        SendCamTheme { Box(Modifier.fillMaxSize().background(Color.Black)) {
            Box(Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(9f / 16).background(Color(0xFF4A5660)))
            Box(Modifier.align(Alignment.Center).fillMaxWidth().aspectRatio(4f / 5).background(Color(0xFF6B7B86)))
            Live(state, zoom, {}, { zoom = it }, { corrected = it }, {}, { missed = true }, { trimmed = it }, follows, { follows = it })
            if (missed) MissedSheet(rewindMs, 2, { missed = false }) { rescued = it; missed = false }
        } }
    }

    private fun touch(what: TouchInjectionScope.() -> Unit) {
        rule.onNodeWithContentDescription("Zoom").performTouchInput(what)
        rule.waitForIdle()
    }

    private fun picture(name: String) {
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        val view = rule.activity.window.decorView
        val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(shot)) }
        file.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun missedClimbCanBeSaved() {
        rule.onNodeWithText("Attempt").assertIsSelected()
        rule.onNodeWithText("Good try").performClick()
        assertEquals(Kind.GOOD, corrected)
        rule.onNodeWithText("Send").performClick()
        assertEquals(Kind.SEND, corrected)
        rule.onNodeWithText("Missed a climb?").performClick()
        rule.onNodeWithText("Save the last 2 min?").assertExists()
        rule.onNodeWithText("Save as attempt").performClick()
        rule.waitForIdle()
        assertEquals(Kind.ATTEMPT, rescued)
        state = state.copy(saved = Saved(7, Kind.ATTEMPT, rescued = true)); rule.waitForIdle()
        picture("rescued")
        rule.onNodeWithText("Trim").performClick()
        assertEquals(7L, trimmed)
        rewindMs = null
        rule.onNodeWithText("Missed a climb?").performClick()
        rule.onNodeWithText("Nothing to save").assertExists()
        rule.onNodeWithText("Not enough storage", substring = true).assertExists()
    }

    @Test fun tapSwitchesBetweenWideAndOne() {
        fun tap(ms: Long) = touch { down(center); advanceEventTime(ms); up() }
        picture("zoom_button")
        tap(60); assertEquals(.6f, zoom, .001f)
        tap(60); assertEquals(1f, zoom, .001f)
        tap(400); assertEquals("a slow press is a tap too", .6f, zoom, .001f)
        zoom = 1.7f; rule.waitForIdle()
        tap(60); assertEquals(1f, zoom, .001f)
        tap(1500); assertEquals("held without sliding", 1f, zoom, .001f)
    }

    @Test fun cropCanFollow() {
        val switch = rule.onNodeWithContentDescription("Crop follows you")
        switch.assertIsOff().performClick().assertIsOn()
        assertTrue(follows)
        assertEquals("the zoom is another button", 1f, zoom, 0f)
        picture("follow_on")
        switch.performClick().assertIsOff()
        touch { down(center); advanceEventTime(400); moveBy(Offset(30.dp.toPx(), 0f)) }
        switch.assertDoesNotExist() // the zoom needs the room
        touch { up() }
        switch.assertExists()
    }

    @Test fun holdAndSlideChoosesFinely() {
        touch { down(center); advanceEventTime(400); moveBy(Offset(30.dp.toPx(), 0f)) }
        assertEquals(1.24f, zoom, .02f)
        touch { moveBy(Offset(30.dp.toPx(), 0f)) }
        assertEquals(1.55f, zoom, .02f)
        picture("zoom_slide")
        touch { moveBy(Offset(-60.dp.toPx(), 0f)) }
        assertEquals("rests at 1×", 1f, zoom, 0f)
        touch { moveBy(Offset(-35.dp.toPx(), 0f)) }
        assertTrue("between wide and 1×: $zoom", zoom in .7f.. .85f)
        val chosen = zoom
        touch { up() }
        assertEquals("letting go keeps it", chosen, zoom, 0f)
        touch { down(center); advanceEventTime(400); moveBy(Offset(400.dp.toPx(), 0f)); up() }
        assertEquals("never closer than 3×", 3f, zoom, .01f)
        touch { down(center); advanceEventTime(400); moveBy(Offset(-600.dp.toPx(), 0f)); up() }
        assertEquals(.6f, zoom, .001f)
    }

    @Test fun slidingAtOnceWorksToo() {
        touch { down(center); repeat(8) { advanceEventTime(16); moveBy(Offset(10.dp.toPx(), 0f)) }; up() }
        assertTrue("$zoom", zoom > 1.5f)
    }

    @Test fun hiddenWhileAClimbIsFilmed() {
        fun shown() = rule.onAllNodesWithContentDescription("Zoom").fetchSemanticsNodes().size
        fun set(new: RecordState) {
            rule.mainClock.autoAdvance = false // the time counts while filming
            rule.runOnUiThread { state = new; Snapshot.sendApplyNotifications() }
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(200)
        }
        assertEquals(1, shown())
        set(state.copy(filming = true))
        assertEquals(0, shown())
        rule.onNodeWithContentDescription("Crop follows you").assertDoesNotExist()
        rule.onNodeWithText("Missed a climb?").assertExists() // the app may think it films something
        set(state.copy(byHand = true))
        assertEquals(1, shown())
    }
}
