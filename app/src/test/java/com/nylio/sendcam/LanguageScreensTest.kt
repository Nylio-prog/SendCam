package com.nylio.sendcam

import com.nylio.sendcam.data.Kind
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.children
import com.nylio.sendcam.camera.RecordState
import com.nylio.sendcam.camera.Saved
import com.nylio.sendcam.data.CropPath
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.detect.Pt
import com.nylio.sendcam.ui.ClipScreen
import com.nylio.sendcam.ui.HomeScreen
import com.nylio.sendcam.ui.LANGUAGES
import com.nylio.sendcam.ui.Live
import com.nylio.sendcam.ui.MissedSheet
import com.nylio.sendcam.ui.Preparing
import com.nylio.sendcam.ui.Saving
import com.nylio.sendcam.ui.SendCamTheme
import com.nylio.sendcam.ui.Resting
import com.nylio.sendcam.ui.SessionScreen
import com.nylio.sendcam.ui.SettingsScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The main screens in every language on a phone of normal width: no text is cut, and no word is split. Pictures go to app/build/screens/<language>. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w360dp-h780dp-xxhdpi")
class LanguageScreensTest(private val tag: String) {
    companion object {
        @JvmStatic @ParameterizedRobolectricTestRunner.Parameters(name = "{0}") fun languages() = LANGUAGES.map { arrayOf(it.first) }
    }

    @get:Rule(order = 0) val language = object : ExternalResource() {
        override fun before() = RuntimeEnvironment.setQualifiers("+b+" + tag.replace("-", "+"))
    }
    @get:Rule(order = 1) val rule = createAndroidComposeRule<ComponentActivity>()
    private val app = RuntimeEnvironment.getApplication()
    private val problems = mutableListOf<String>()

    private fun hideVideo(view: View) {
        if (view is TextureView) view.visibility = View.INVISIBLE
        if (view is ViewGroup) view.children.forEach(::hideVideo)
    }

    private fun check(name: String) {
        val nodes = rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
        for (node in nodes) {
            val layout = mutableListOf<TextLayoutResult>().also { list -> rule.runOnUiThread { node.config[SemanticsActions.GetTextLayoutResult].action!!(list) } }.firstOrNull() ?: continue
            val text = layout.layoutInput.text.text
            val hidden = layout.multiParagraph.height - layout.size.height > layout.multiParagraph.getLineHeight(0) / 2 // less is only the space around a line
            val wide = (0 until layout.lineCount).any { layout.getLineRight(it) - layout.getLineLeft(it) > layout.size.width + 1 }
            if (wide || layout.multiParagraph.didExceedMaxLines || hidden) problems += "$tag $name cut: $text"
            for (line in 0 until layout.lineCount - 1) {
                val end = layout.getLineEnd(line)
                val split = text[end - 1].isLetter() && text[end].isLetter()
                if (split && (tag !in listOf("ko", "ja", "zh-CN", "zh-TW") || text.length < 10)) problems += "$tag $name split: $text"
            }
            if (layout.lineCount > 1 && button(node)) problems += "$tag $name button on ${layout.lineCount} lines: $text"
        }
        val file = File("build/screens/$tag/$name.png").apply { parentFile!!.mkdirs() }
        val view = WindowInspector.getGlobalWindowViews().last()
        val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { hideVideo(view); view.draw(Canvas(shot)) }
        file.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Short texts to tap, not the rows of the settings. */
    private fun button(node: SemanticsNode): Boolean {
        val parent = node.parent ?: return false
        return parent.config.getOrNull(SemanticsActions.OnClick) != null && parent.children.size == 1
    }

    private fun text(id: Int, vararg args: Any) = app.getString(id, *args)

    @Test fun screens() {
        val library = Library(app)
        val s = library.newSession()
        fun add(name: String, kind: Kind) = File(library.folder, "$name.mp4").let {
            it.writeText("video"); library.addClip(s, it, System.currentTimeMillis(), 24_000, 5000, 17_000, kind)
        }
        repeat(2) {
            add("send$it", Kind.SEND)
            CropPath(1f, 0, List(240) { i -> Pt(.5f, .65f - .0015f * i) }).write(File(library.folder, "send$it.path"))
        }
        repeat(7) { add("try$it", Kind.ATTEMPT) }
        add("good", Kind.GOOD)
        library.setDeletesAttempts(true)
        runBlocking { library.setSaved(library.sessions.value!!.single().sends.first().id, "content://saved").join() }
        val session = library.sessions.value!!.single()
        var page by mutableStateOf<@Composable () -> Unit>({ HomeScreen(listOf(session), {}, {}, {}, {}, {}) })
        rule.setContent { SendCamTheme { Surface { key(page) { page() } } } }
        fun show(content: @Composable () -> Unit) { page = content; rule.waitForIdle() }
        rule.waitForIdle()
        check("home")
        show { HomeScreen(emptyList(), {}, {}, {}, {}, {}) }
        check("home_empty")
        show { SessionScreen(session, library, {}, {}, {}, {}) }
        rule.onNodeWithContentDescription(text(R.string.saved_to_gallery), useUnmergedTree = true).assertExists()
        check("session")
        rule.onNodeWithText(text(R.string.attempts) + "  7").performClick()
        rule.waitForIdle()
        check("attempts")
        rule.onAllNodesWithContentDescription(text(R.string.clip_description, text(R.string.attempt), 12)).onFirst().performTouchInput { longClick() }
        rule.waitForIdle()
        check("selected")
        rule.onNodeWithText(text(R.string.move)).performClick()
        rule.waitForIdle()
        check("move")
        show { Saving(3, listOf(null), { .5f }, "SendCam Instagram") {} }
        check("saving")
        show { Saving(3, listOf(Uri.EMPTY, null, Uri.EMPTY), { 0f }, "SendCam Instagram") {} }
        check("saved")
        show { Preparing(3, listOf(Uri.EMPTY), { .5f }) {} }
        check("preparing")
        show { Preparing(2, listOf(Uri.EMPTY, null), { 0f }) {} }
        check("not_prepared")
        show { SettingsScreen(library, { true }) {} }
        check("settings")
        rule.onNodeWithText(text(R.string.language)).performScrollTo()
        rule.waitForIdle()
        check("settings_end")
        rule.onNodeWithText(text(R.string.language)).performClick()
        rule.waitForIdle()
        check("languages")
        fun live(name: String, state: RecordState) {
            show { Box(Modifier.fillMaxSize().background(Color(0xFF4A5660))) { Live(state, 1f, {}, {}, {}, {}, {}, {}) } }
            check(name)
        }
        val ready = RecordState(widest = .6f, closest = 30f)
        live("film", ready)
        live("film_send", ready.copy(saved = Saved(1, Kind.SEND)))
        live("film_attempt", ready.copy(saved = Saved(1, Kind.ATTEMPT)))
        live("film_good", ready.copy(saved = Saved(1, Kind.GOOD)))
        live("film_rescued", ready.copy(saved = Saved(1, Kind.ATTEMPT, rescued = true)))
        rule.mainClock.autoAdvance = false
        page = { Resting(ready, true, {}) { } }
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(31_000)
        rule.onNodeWithText(text(R.string.tap_to_see)).assertExists()
        check("film_dark")
        rule.mainClock.autoAdvance = true
        show { MissedSheet(120_000, 2, {}) {} }
        check("missed")
        show {}
        rule.mainClock.autoAdvance = false // the player never rests
        page = { library.sessions.value!!.let { all -> ClipScreen(all.single().clips.first(), all, library) { } } }
        Snapshot.sendApplyNotifications()
        rule.mainClock.advanceTimeBy(1000)
        rule.onNodeWithContentDescription(text(R.string.timeline)).assertExists()
        check("player")
        File("build/screens/problems").apply { mkdirs() }.resolve("$tag.txt").writeText(problems.joinToString("\n"))
        assertEquals("", problems.joinToString("\n"))
    }
}
