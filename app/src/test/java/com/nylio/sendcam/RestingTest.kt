package com.nylio.sendcam

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import com.nylio.sendcam.camera.RecordState
import com.nylio.sendcam.camera.Saved
import com.nylio.sendcam.data.Kind
import com.nylio.sendcam.ui.Resting
import com.nylio.sendcam.ui.SendCamTheme
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** When the filming screen goes dark, and what brings it back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RestingTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private var state by mutableStateOf(RecordState(ready = true))
    private var allowed by mutableStateOf(true)
    private var dark = false

    @Before fun show() {
        rule.mainClock.autoAdvance = false
        rule.setContent { SendCamTheme { Resting(state, allowed, { dark = it }) { Text("camera") } } }
        pass(1)
    }

    private fun pass(seconds: Int) { Snapshot.sendApplyNotifications(); rule.mainClock.advanceTimeBy(seconds * 1000L) }
    private fun set(new: RecordState) { rule.runOnUiThread { state = new }; pass(1) }

    @Test fun goesDarkAndComesBackWithATouch() {
        pass(25); assertEquals(false, dark)
        rule.onNodeWithText("camera").performTouchInput { click() }
        pass(25); assertEquals("touched meanwhile", false, dark)
        pass(6); assertEquals(true, dark)
        rule.onNodeWithText("Ready").assertExists()
        rule.onNodeWithText("Tap to see the camera").performTouchInput { click() }
        pass(1); assertEquals(false, dark)
        pass(31); assertEquals(true, dark)
    }

    @Test fun savedClipIsShownForAWhile() {
        pass(31)
        set(state.copy(filming = true, filmingSinceMs = System.currentTimeMillis())); assertEquals("stays dark", true, dark)
        rule.onNodeWithText("Filming", substring = true).assertExists()
        set(state.copy(filming = false, saved = Saved(1, Kind.SEND))); assertEquals(false, dark)
        pass(16); assertEquals(true, dark)
        rule.onNodeWithText("Send saved").assertExists()
        set(state.copy(saved = Saved(2, Kind.ATTEMPT))); assertEquals(false, dark)
        pass(10)
        rule.onNodeWithText("camera").performTouchInput { click() }
        pass(20); assertEquals("touched: the usual time", false, dark)
    }

    @Test fun staysOnWhenNotAllowed() {
        pass(31); assertEquals(true, dark)
        rule.runOnUiThread { allowed = false }
        pass(1); assertEquals("a problem is shown", false, dark)
        pass(100); assertEquals(false, dark)
    }
}
