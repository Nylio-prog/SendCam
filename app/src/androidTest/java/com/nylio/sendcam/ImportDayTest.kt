package com.nylio.sendcam

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.dateOf
import com.nylio.sendcam.ui.ImportScreen
import com.nylio.sendcam.ui.SendCamTheme
import com.nylio.sendcam.ui.SessionScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** Imports two videos on another day than the one they were filmed, then moves the session again. Needs files/media/original.mp4. */
class ImportDayTest {
    @get:Rule val rule = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun picture(name: String) {
        rule.waitForIdle()
        Thread.sleep(500)
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitFor(what: SemanticsMatcher) = rule.waitUntil(20_000) { rule.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }

    @Test fun dayCanBeChanged() {
        val library = Library.get(context)
        rule.waitUntil(5_000) { library.sessions.value != null }
        library.sessions.value!!.forEach { library.deleteSession(it) }
        rule.waitUntil(5_000) { library.sessions.value!!.isEmpty() }
        val source = File(context.filesDir, "media/original.mp4")
        val uris = listOf(Uri.fromFile(source), Uri.fromFile(source.copyTo(File(context.filesDir, "media/copy.mp4"), true)))

        rule.setContent {
            val sessions by library.sessions.collectAsState()
            val session = sessions!!.find { it.clips.size == uris.size }
            SendCamTheme {
                Surface {
                    if (session == null) ImportScreen(uris, sessions!!, library) { }
                    else SessionScreen(session, library, {}, {}, {}, {})
                }
            }
        }
        waitFor(hasText("Wednesday 30 December"))
        picture("import_1")
        rule.onNodeWithText("Change date").performClick()
        picture("import_2")
        rule.onNode(hasText("December 23, 2026", substring = true)).performClick()
        rule.onNodeWithText("Set date").performClick()
        waitFor(hasText("Wednesday 23 December"))
        assertEquals("both videos move together", 1, rule.onAllNodesWithText("Change date").fetchSemanticsNodes().size)
        picture("import_3")
        rule.onNodeWithText("Import").performClick()

        rule.waitUntil(20_000) { library.sessions.value!!.any { it.clips.size == uris.size } }
        var session = library.sessions.value!!.single()
        assertEquals(LocalDate.of(2026, 12, 23), session.date)
        assertTrue(session.clips.all { dateOf(it.takenAt) == session.date })

        rule.onNodeWithContentDescription("Change date").performClick()
        rule.onNode(hasText("December 21, 2026", substring = true)).performClick()
        rule.onNodeWithText("Set date").performClick()
        waitFor(hasText("Monday 21 December"))
        picture("import_4")
        session = library.sessions.value!!.single()
        assertEquals(LocalDate.of(2026, 12, 21), session.date)
        assertTrue(session.clips.all { dateOf(it.takenAt) == session.date })
    }
}
