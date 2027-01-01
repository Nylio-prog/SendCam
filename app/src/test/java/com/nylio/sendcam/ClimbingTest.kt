package com.nylio.sendcam

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.nylio.sendcam.ui.ARM
import com.nylio.sendcam.ui.Climbing
import com.nylio.sendcam.ui.LEG
import com.nylio.sendcam.ui.Route
import com.nylio.sendcam.ui.SendCamTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The climber who shows the progress. Pictures of a climb go to app/build/screens/climbing. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h240dp-xhdpi")
class ClimbingTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun theClimberStaysInOnePieceOnEveryBoulder() {
        for (seed in 0 until 50) {
            val route = Route(seed)
            var before = route.at(0f)
            for (i in 0..1000) {
                val pose = route.at(i / 1000f)
                pose.limbs.forEachIndexed { limb, s ->
                    val (from, most) = if (limb < 2) pose.shoulders to 2 * ARM else pose.hips to 2 * LEG
                    assertTrue("boulder $seed at $i: limb $limb is ${(s - from).length} away", (s - from).length < most + .1f)
                    assertTrue("boulder $seed at $i: limb $limb jumps", (s - before.limbs[limb]).length < 1.5f)
                }
                assertTrue("boulder $seed at $i: body jumps", (pose.hips - before.hips).length < 1f)
                before = pose
            }
            assertEquals(route.holds.size, route.reached(1f))
            assertTrue(route.holds.all { it.y < 96 })
        }
    }

    @Test fun itClimbsWithTheWork() {
        var piece by mutableIntStateOf(0)
        var part by mutableFloatStateOf(0f)
        rule.mainClock.autoAdvance = false
        rule.setContent { SendCamTheme { Climbing(piece) { if (it < piece) 1f else part } } }
        fun progress() = rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        fun picture(name: String) {
            val view = rule.activity.window.decorView
            val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            rule.runOnUiThread { view.draw(Canvas(shot)) }
            File("build/screens/climbing/$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        for (i in 0..10) {
            part = i / 10f
            rule.mainClock.advanceTimeBy(if (i == 10) 1500 else 3000)
            assertEquals(part, progress(), .001f)
            picture("%02d".format(i))
        }
        piece = 1; part = 0f
        rule.mainClock.advanceTimeBy(250)
        picture("next")
        rule.mainClock.advanceTimeBy(1000)
        assertEquals(0f, progress(), .001f)
    }
}
