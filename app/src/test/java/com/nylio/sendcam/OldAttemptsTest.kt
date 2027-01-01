package com.nylio.sendcam

import com.nylio.sendcam.data.Kind
import android.app.Application
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.database.sqlite.SQLiteDatabase
import com.nylio.sendcam.data.CleanUpJob
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.Session
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import java.io.File

private const val HOUR = 3_600_000L

/** Deleting attempts after 24 hours: which ones, when, and what stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OldAttemptsTest {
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

    @Test fun keepsEverythingByDefault() {
        val library = Library(app)
        val s = library.newSession()
        library.add(s, "fall", false)
        assertFalse(library.deletesAttempts.value)
        library.clean(now + 1000 * HOUR)
        assertEquals(1, library.session(s).attempts.size)
        assertEquals(listOf("fall.jpg", "fall.mp4"), library.files())
    }

    @Test fun deletesOnlyOldAttemptsAndKeepsTheirNumber() {
        val library = Library(app)
        library.setDeletesAttempts(true)
        val s = library.newSession()
        library.add(s, "top", true)
        library.add(s, "fall1", false)
        library.add(s, "fall2", false, takenAt = now - 300 * HOUR) // an old video, imported now
        library.clean(now + 23 * HOUR)
        assertEquals(2, library.session(s).attempts.size)

        library.clean(now + 25 * HOUR)
        library.clean(now + 26 * HOUR) // must not count them twice
        library.session(s).let {
            assertEquals(1, it.sends.size)
            assertEquals(0, it.attempts.size)
            assertEquals(2, it.attemptCount)
        }
        assertEquals(listOf("top.jpg", "top.mp4"), library.files())
        assertEquals("still there after a restart", 2, Library(app).also { it.clean(now) }.let { l ->
            while (l.sessions.value == null) Thread.sleep(5)
            l.session(s).attemptCount
        })
    }

    @Test fun movingBetweenTabsIsSafe() {
        val library = Library(app)
        library.setDeletesAttempts(true)
        val s = library.newSession()
        val saved = library.add(s, "guessed_wrong", false)
        val moved = library.add(s, "moved", true)
        // Both were added 30 hours ago
        SQLiteDatabase.openDatabase(app.getDatabasePath("library.db").path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("UPDATE clip SET attempt_since = ${now - 30 * HOUR}")
        }
        runBlocking { library.setKind(listOf(saved), Kind.SEND).join(); library.setKind(listOf(moved), Kind.ATTEMPT).join() }
        library.clean(now)
        assertEquals(listOf(saved), library.session(s).sends.map { it.id })
        assertEquals("has 24 hours from the move", listOf(moved), library.session(s).attempts.map { it.id })
    }

    @Test fun goodTriesAreNeverDeleted() {
        val library = Library(app)
        library.setDeletesAttempts(true)
        val s = library.newSession()
        val good = library.add(s, "nearly", false)
        library.add(s, "fall", false)
        runBlocking { library.setKind(listOf(good), Kind.GOOD).join() }
        library.clean(now + 1000 * HOUR)
        library.session(s).let {
            assertEquals(listOf(good), it.good.map { c -> c.id })
            assertEquals(0, it.attempts.size + it.sends.size)
            assertEquals("the one that was deleted and the good one", 2, it.tries)
        }
        assertEquals(listOf("nearly.jpg", "nearly.mp4"), library.files())
        // Back to the attempts: 24 hours from then on
        runBlocking { library.setKind(listOf(good), Kind.ATTEMPT).join() }
        library.clean(System.currentTimeMillis() + 23 * HOUR)
        assertEquals(listOf(good), library.session(s).attempts.map { it.id })
        library.clean(System.currentTimeMillis() + 25 * HOUR)
        assertEquals(emptyList<String>(), library.files())
    }

    @Test fun zoomIsRemembered() {
        assertEquals(1f, Library(app).zoom)
        Library(app).zoom = .7f
        assertEquals(.7f, Library(app).zoom)
    }

    @Test fun nothingIsDeletedWhileSaving() {
        val library = Library(app)
        library.setDeletesAttempts(true)
        val s = library.newSession()
        library.add(s, "fall", false)
        library.saving = true
        library.clean(now + 25 * HOUR)
        assertEquals(1, library.session(s).attempts.size)
        library.saving = false
        library.clean(now + 25 * HOUR)
        assertEquals(0, library.session(s).attempts.size)
    }

    @Test fun libraryOfTheLastVersionIsKept() {
        val path = app.getDatabasePath("library.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(path, null).use { // as version 0.4.0 made it
            it.execSQL("CREATE TABLE session (id INTEGER PRIMARY KEY, started_at INTEGER NOT NULL)")
            it.execSQL(
                "CREATE TABLE clip (id INTEGER PRIMARY KEY, session_id INTEGER NOT NULL, file TEXT NOT NULL, " +
                    "taken_at INTEGER NOT NULL, duration INTEGER NOT NULL, trim_start INTEGER NOT NULL, " +
                    "trim_end INTEGER NOT NULL, is_send INTEGER NOT NULL, unsure INTEGER NOT NULL, " +
                    "imported INTEGER NOT NULL, crop_center REAL NOT NULL, saved_uri TEXT)",
            )
            it.execSQL("INSERT INTO session VALUES (7, ${now - 90 * HOUR})")
            it.execSQL("INSERT INTO clip VALUES (1, 7, 'a.mp4', ${now - 90 * HOUR}, 9000, 100, 8000, 1, 0, 1, 0.4, 'content://x')")
            it.execSQL("INSERT INTO clip VALUES (2, 7, 'b.mp4', ${now - 90 * HOUR}, 9000, 0, 9000, 0, 0, 1, 0.5, NULL)")
            it.version = 1
        }
        val library = Library(app)
        library.setDeletesAttempts(true)
        library.clean(now)
        while (library.sessions.value == null) Thread.sleep(5)
        val s = library.session(7)
        assertEquals(1, s.attemptCount)
        assertEquals("old attempts get 24 hours after the update", 1, s.attempts.size)
        s.sends.single().let {
            assertEquals(100L, it.trimStartMs); assertEquals(8000L, it.trimEndMs)
            assertEquals(.4f, it.cropCenter); assertEquals("content://x", it.savedUri)
        }
    }

    @Test fun jobRunsOnlyWhileTheSettingIsOn() {
        val jobs = app.getSystemService(JobScheduler::class.java)
        val library = Library.get(app)
        assertNull(jobs.getPendingJob(1))
        library.setDeletesAttempts(true)
        assertTrue(jobs.getPendingJob(1)!!.isPersisted)
        assertNotNull(app.packageManager.getServiceInfo(jobs.getPendingJob(1)!!.service, 0))
        assertEquals(CleanUpJob::class.java.name, jobs.getPendingJob(1)!!.service.className)
        val s = library.newSession()
        library.add(s, "fall", false)
        SQLiteDatabase.openDatabase(app.getDatabasePath("library.db").path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("UPDATE clip SET attempt_since = ${now - 30 * HOUR}")
        }
        val job = Robolectric.buildService(CleanUpJob::class.java).create().get()
        assertTrue(job.onStartJob(Shadow.newInstanceOf(JobParameters::class.java)))
        val end = System.currentTimeMillis() + 5000
        while (library.session(s).attempts.isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(5)
        assertEquals(0, library.session(s).attempts.size)
        assertEquals(1, library.session(s).attemptCount)
        library.setDeletesAttempts(false)
        assertNull(jobs.getPendingJob(1))
    }
}
