package com.nylio.sendcam

import com.nylio.sendcam.data.Kind
import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.Session
import com.nylio.sendcam.ui.HomeScreen
import com.nylio.sendcam.ui.SendCamTheme
import com.nylio.sendcam.ui.SessionScreen
import com.nylio.sendcam.ui.SettingsScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

private const val HOUR = 3_600_000L

/** What the screens show about deleted attempts. Pictures of them go to app/build/screens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class OldAttemptsScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val app = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()

    /** Attempts wait for their copy in the gallery before they are deleted. GalleryCopyTest covers that. */
    @Before fun withoutCopies() {
        app.getSharedPreferences("settings", 0).edit().putString("album_sends", "").putString("album_attempts", "").commit()
    }

    private fun Library.add(session: Long, name: String, send: Boolean, takenAt: Long = now): Long {
        File(folder, "$name.mp4").writeText("video"); File(folder, "$name.jpg").writeText("picture")
        return addClip(session, File(folder, "$name.mp4"), takenAt, 9000, 0, 9000, if (send) Kind.SEND else Kind.ATTEMPT)
    }
    private fun Library.clean(at: Long) = runBlocking { deleteOldAttempts(at).join() }
    private fun Library.session(id: Long): Session = sessions.value!!.single { it.id == id }
    private fun Library.files() = folder.list()!!.sorted()

    private fun show(content: @Composable () -> Unit) = rule.setContent { SendCamTheme { Surface { content() } } }

    private fun picture(name: String) {
        rule.waitForIdle()
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        val view = rule.activity.window.decorView
        val shot = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(shot)) }
        file.outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun settingAsksBeforeDeletingOldOnes() {
        val library = Library(app)
        val s = library.newSession()
        library.add(s, "fall", false)
        show { SettingsScreen(library) {} }
        rule.onNode(isToggleable() and hasText("Delete attempts after 24 hours")).assertIsOff()
        picture("settings_off")
        rule.onNode(isToggleable() and hasText("Delete attempts after 24 hours")).performClick()
        rule.onNode(isToggleable() and hasText("Delete attempts after 24 hours")).assertIsOn() // nothing is old, so there is no question
        picture("settings_on")
        rule.onNode(isToggleable() and hasText("Delete attempts after 24 hours")).performClick()

        SQLiteDatabase.openDatabase(app.getDatabasePath("library.db").path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("UPDATE clip SET attempt_since = ${now - 30 * HOUR}")
        }
        library.newSession() // loads the change
        rule.waitForIdle()
        rule.onNode(isToggleable() and hasText("Delete attempts after 24 hours")).performClick()
        rule.onNodeWithText("Delete 1 attempt now?").assertExists()
        rule.onNodeWithText("Keep").performClick()
        rule.onNode(isToggleable() and hasText("Delete attempts after 24 hours")).assertIsOff()
        assertEquals(listOf("fall.jpg", "fall.mp4"), library.files())
        rule.onNode(isToggleable() and hasText("Delete attempts after 24 hours")).performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.waitUntil(5000) { library.session(s).attempts.isEmpty() }
        assertEquals(1, library.session(s).attemptCount)
        rule.onNode(isToggleable() and hasText("Delete attempts after 24 hours")).assertIsOn()
    }

    @Test fun sessionShowsWhatWasDeleted() {
        val library = Library(app)
        library.setDeletesAttempts(true)
        val s = library.newSession()
        repeat(7) { library.add(s, "old$it", false) }
        library.clean(now + 25 * HOUR)
        val empty = library.session(s)
        repeat(2) { library.add(s, "new$it", false) }
        val mixed = library.session(s)
        assertEquals(9, mixed.attemptCount)
        var shown by mutableStateOf(0)
        show {
            val all by library.sessions.collectAsState()
            when (shown) {
                0 -> SessionScreen(mixed, library, {}, {}, {}, {})
                1 -> key(1) { SessionScreen(empty, library, {}, {}, {}, {}) }
                else -> HomeScreen(all!!.map { empty }, {}, {}, {}, {}, {})
            }
        }
        rule.onNodeWithText("Attempts  9").assertExists()
        rule.onNode(hasText("7 older videos deleted.", substring = true)).assertExists()
        picture("session_mixed")
        shown = 1
        rule.onNodeWithText("7 attempts. Videos deleted after 24 hours.").assertExists()
        picture("session_empty")
        shown = 2
        rule.onNodeWithText("Videos deleted").assertExists()
        rule.onNodeWithText("7").assertExists()
        picture("home")
    }
}
