package com.nylio.sendcam

import com.nylio.sendcam.data.Kind
import android.app.Application
import android.app.job.JobScheduler
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.MediaStore
import com.nylio.sendcam.data.Albums
import com.nylio.sendcam.data.COPY
import com.nylio.sendcam.data.Clip
import com.nylio.sendcam.data.CropPath
import com.nylio.sendcam.data.Cut
import com.nylio.sendcam.data.GalleryCopyJob
import com.nylio.sendcam.data.Decision
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.Look
import com.nylio.sendcam.detect.Pt
import com.nylio.sendcam.detect.Result
import com.nylio.sendcam.data.NO_COPY
import com.nylio.sendcam.data.updateCopy
import com.nylio.sendcam.ui.videoFolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.io.File
import java.io.IOException

private const val HOUR = 3_600_000L

/** A gallery that only remembers which videos it holds, and in which album. */
class FakeGallery : ContentProvider() {
    val videos = sortedMapOf<Long, String>()
    val names = mutableMapOf<Long, String>()
    val added = mutableMapOf<Long, Long>() // ms
    var full = false
    private var last = 0L
    override fun onCreate() = true
    override fun insert(uri: Uri, values: ContentValues?): Uri {
        videos[++last] = values!!.getAsString(MediaStore.Video.Media.RELATIVE_PATH)
        values.getAsString(MediaStore.Video.Media.DISPLAY_NAME)?.let { names[last] = it }
        added[last] = System.currentTimeMillis()
        return ContentUris.withAppendedId(uri, last)
    }
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = if (videos.remove(ContentUris.parseId(uri)) != null) 1 else 0
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) =
        if (a != null) MatrixCursor(p).apply { videos.filterValues { "$it/" == a.single() }.keys.forEach { addRow(arrayOf<Any>(it, names[it] ?: "other.mp4", (added[it] ?: 0) / 1000).take(p!!.size)) } }
        else MatrixCursor(arrayOf("_id")).apply { ContentUris.parseId(uri).let { if (it in videos) addRow(arrayOf(it)) } }
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int {
        if (full) throw IllegalStateException("full")
        v?.getAsString(MediaStore.Video.Media.RELATIVE_PATH)?.let { videos[ContentUris.parseId(uri)] = it }
        return 1
    }
    override fun getType(uri: Uri) = "video/mp4"
}

/** Copies in the gallery: which clips, where, and that they follow the clip. The export itself runs only on a phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GalleryCopyTest {
    private val app = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()
    private lateinit var gallery: FakeGallery
    private lateinit var library: Library
    private var session = 0L

    @Before fun start() {
        gallery = Robolectric.setupContentProvider(FakeGallery::class.java, MediaStore.AUTHORITY)
        library = Library(app)
        session = library.newSession()
    }

    /** The library as the next start of the app finds it. Waits for it, or it would still be loading in the next test. */
    private fun restarted() = Library(app).also { while (it.sessions.value == null) Thread.sleep(5) }

    private fun add(name: String, send: Boolean, imported: Boolean = false): Long {
        File(library.folder, "$name.mp4").writeText("video")
        return library.addClip(session, File(library.folder, "$name.mp4"), now, 9000, 0, 9000, if (send) Kind.SEND else Kind.ATTEMPT, imported = imported)
    }
    private fun clip(id: Long) = library.sessions.value!!.flatMap { it.clips }.single { it.id == id }
    private val export: suspend (Context, Clip, String, suspend (Uri) -> Unit) -> Unit = { c, clip, album, done ->
        val name = mapOf(Kind.SEND to "Send", Kind.GOOD to "GoodTry", Kind.ATTEMPT to "Attempt")[clip.kind]
        done(c.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply { put(MediaStore.Video.Media.RELATIVE_PATH, album); put(MediaStore.Video.Media.DISPLAY_NAME, "${name}_${clip.id}.mp4") })!!)
    }
    private fun copyAll(export: suspend (Context, Clip, String, suspend (Uri) -> Unit) -> Unit = this.export) =
        runBlocking { withTimeout(10_000) { GalleryCopyJob.copyAll(library) { updateCopy(app, library, it, export) } } }
    private val albums get() = gallery.videos.values.toList()

    @Test fun everythingIsCopiedByDefault() {
        add("top", true); add("fall", false); add("imported", true, imported = true)
        runBlocking { library.copyLater().join() }
        assertNotNull(app.getSystemService(JobScheduler::class.java).getPendingJob(2))
        assertFalse(copyAll())
        assertEquals("sends can be backed up without the attempts", listOf("Movies/SendCam Sends", "Movies/SendCam Attempts"), albums)
        assertEquals("Movies/SendCam Instagram", library.albums.value.instagram)
    }

    @Test fun notCopyingIsRemembered() {
        library.setAlbums(Albums(null, null))
        assertEquals(Albums(null, null), restarted().albums.value) // after a restart
        add("top", true); add("fall", false)
        runBlocking { library.copyLater().join() }
        assertNull(app.getSystemService(JobScheduler::class.java).getPendingJob(2))
        assertFalse(copyAll())
        assertEquals(emptyList<String>(), albums)
    }

    @Test fun onlyTheChosenKindIsCopiedOnceAndRemembered() {
        library.setAlbums(Albums(null, null))
        val before = add("before", true)
        library.setAlbums(Albums("DCIM/Climbing", null))
        val top = add("top", true)
        val fall = add("fall", false)
        val imported = add("imported", true, imported = true)
        runBlocking { library.copyLater().join() }
        app.getSystemService(JobScheduler::class.java).getPendingJob(2)!!.let {
            assertNotNull(app.packageManager.getServiceInfo(it.service, 0))
        }
        copyAll(); copyAll()
        assertEquals(listOf("DCIM/Climbing"), albums)
        assertNotNull(clip(top).copyUri)
        listOf(before, fall, imported).forEach { assertNull(clip(it).copyUri) }
        assertEquals("DCIM/Climbing", restarted().albums.value.sends)
    }

    @Test fun eachKindHasItsAlbum() {
        library.setAlbums(Albums("Movies/Sends", "Movies/Falls"))
        val top = add("top", true); add("fall", false)
        copyAll()
        assertEquals(listOf("Movies/Sends", "Movies/Falls"), albums)
        runBlocking { library.setKind(listOf(top), Kind.ATTEMPT).join() } // a wrong guess
        copyAll()
        assertEquals(listOf("Movies/Falls", "Movies/Falls"), albums)
    }

    @Test fun copyGoesAwayWhenItsKindIsNotCopied() {
        library.setAlbums(Albums("Movies/Sends", null))
        val id = add("top", true)
        copyAll()
        runBlocking { library.setKind(listOf(id), Kind.ATTEMPT).join() }
        copyAll()
        assertEquals(emptyList<String>(), albums)
        assertNull(clip(id).copyUri)
        assertTrue("the clip itself stays", clip(id).file.exists())
        runBlocking { library.setKind(listOf(id), Kind.SEND).join() }
        copyAll()
        assertEquals(1, albums.size)
    }

    @Test fun trimAndSoundReplaceTheCopyUnlessTheUserRemovedIt() {
        library.setAlbums(Albums("Movies/Sends", null))
        val id = add("top", true)
        copyAll()
        val first = clip(id).copyUri
        runBlocking { library.setCut(id, 0, 9000, .3f).join() } // only the 4:5 crop, which the full copy does not have
        assertEquals(NO_COPY, clip(id).copyPending)
        runBlocking { library.setCut(id, 1000, 8000, .3f).join() }
        copyAll()
        assertEquals(1, albums.size)
        assertFalse(first == clip(id).copyUri)
        runBlocking { library.setMuted(id, true).join() }
        copyAll()
        assertEquals(1, albums.size)
        gallery.videos.clear()
        runBlocking { library.setCut(id, 2000, 8000, .3f).join() }
        assertFalse(copyAll())
        assertEquals(emptyList<String>(), albums)
    }

    @Test fun changeDuringTheCopyIsNotLost() {
        library.setAlbums(Albums("Movies/Sends", null))
        val id = add("top", true)
        var times = 0
        copyAll { c, clip, album, done ->
            if (times++ == 0) library.setCut(id, 1000, 8000, .5f).join()
            export(c, clip, album, done)
        }
        assertEquals(2, times)
        assertEquals(1, albums.size)
        assertEquals(NO_COPY, clip(id).copyPending)
    }

    @Test fun copiesOfOldAttemptsAreDeletedToo() {
        val album = "Movies/SendCam Attempts"
        val fall = add("fall", false); val moved = add("moved", false); add("top", true); val good = add("good", false)
        runBlocking { library.setKind(listOf(good), Kind.GOOD).join() }
        copyAll()
        fun id(clip: Long) = ContentUris.parseId(Uri.parse(clip(clip).copyUri))
        val fallCopy = id(fall); val movedCopy = id(moved)
        gallery.videos[movedCopy] = "DCIM/Keep" // in the gallery, by the user
        // Left by attempts that were deleted before, one of them just now, and a video that is not ours
        listOf("Attempt_1.mp4" to 30L, "Attempt_2.mp4" to -20L, "mine.mp4" to 30L).forEachIndexed { i, (name, hours) ->
            gallery.videos[100L + i] = album; gallery.names[100L + i] = name; gallery.added[100L + i] = now - hours * HOUR
        }
        runBlocking { library.deleteOldAttempts(now + 25 * HOUR).join() }
        assertEquals("nothing goes unless the setting is on", 7, gallery.videos.size)
        library.setDeletesAttempts(true)
        runBlocking { library.deleteOldAttempts(now).join() }
        assertEquals("the attempt is not old yet", true, fallCopy in gallery.videos)
        assertEquals(setOf(101L, 102L), gallery.videos.keys.filter { it >= 100 }.toSet())
        runBlocking { library.deleteOldAttempts(now + 25 * HOUR).join() }
        assertEquals(listOf(Kind.SEND, Kind.GOOD), library.sessions.value!!.single().clips.map { it.kind }.sorted())
        assertEquals(listOf("DCIM/Keep", "Movies/SendCam Good Tries", "Movies/SendCam Sends", album, album), albums.sorted().sortedBy { it == album })
        assertFalse(fallCopy in gallery.videos)
    }

    @Test fun oldAttemptsDoNotWaitForTheirCopy() {
        library.setDeletesAttempts(true)
        val bad = add("bad", false)
        assertTrue(copyAll { _, _, _, _ -> throw IOException("full") })
        assertEquals(COPY, clip(bad).copyPending)
        runBlocking { library.deleteOldAttempts(now + 25 * HOUR).join() }
        assertEquals(1, library.sessions.value!!.single().attemptCount)
        assertEquals(0, library.sessions.value!!.single().attempts.size)
        assertFalse(copyAll())
        assertEquals(emptyList<String>(), albums)
    }

    @Test fun attemptDeletedWhileItIsCopiedLeavesNoCopy() {
        library.setDeletesAttempts(true)
        add("fall", false)
        copyAll { c, clip, album, done -> library.deleteOldAttempts(now + 25 * HOUR).join(); export(c, clip, album, done) }
        assertEquals(emptyList<String>(), albums)
    }

    @Test fun filmingStopsTheCopy() = runBlocking {
        library.setAlbums(Albums("Movies/Sends", null))
        val id = add("top", true)
        val begun = CompletableDeferred<Unit>()
        val work = async(Dispatchers.Default) { GalleryCopyJob.copyAll(library) { begun.complete(Unit); awaitCancellation() } }
        withTimeout(5000) { begun.await() }
        library.filming.value = true
        assertFalse(withTimeout(5000) { work.await() })
        assertEquals(COPY, clip(id).copyPending)
        library.filming.value = false
        copyAll()
        assertEquals(1, albums.size)
    }

    @Test fun cutDeletesTheRestAndKeepsTheClip() {
        val id = add("long", true)
        File(library.folder, "long.jpg").writeText("picture")
        val path = CropPath(1f, 0, List(100) { Pt(.5f, .6f - .002f * it) }).apply { write(File(library.folder, "long.path")) }
        runBlocking { library.setFollows(id, true).join() }
        copyAll()
        val copy = clip(id).copyUri
        runBlocking { library.setCut(id, 2000, 6000, .4f).join() }
        copyAll()
        assertTrue(runBlocking { library.cut(clip(id)) { _, to, start, end -> to.writeText("short"); Cut(300, end - start + 500) } })
        clip(id).let {
            assertEquals(300L to 4300L, it.trimStartMs to it.trimEndMs)
            assertEquals(4500L, it.durationMs)
            assertEquals("short", it.file.readText())
            assertTrue(it.isSend && it.thumb.exists() && it.follows)
            assertEquals("the crop is where it was", path.at(4000).y, CropPath.read(it.path)!!.at(2300).y, .0002f)
            assertEquals("the copy shows the same part already", NO_COPY, it.copyPending)
            assertFalse(copy == it.copyUri)
        }
        assertEquals("only the short file, its picture and its path are left", 3, library.folder.list()!!.size)
        runBlocking { library.deleteClips(listOf(clip(id))).join() }
        assertEquals(0, library.folder.list()!!.size)
    }

    @Test fun cutThatFailsOrComesTooLateChangesNothing() {
        val id = add("long", true)
        assertFalse(runBlocking { library.cut(clip(id)) { _, to, _, _ -> to.writeText("half"); throw IOException("full") } })
        assertEquals(listOf("long.mp4"), library.folder.list()!!.toList())
        val old = clip(id)
        assertFalse(runBlocking { library.cut(old) { _, to, _, _ -> to.writeText("x"); runBlocking { library.setCut(id, 1000, 5000, .5f).join() }; Cut(0, 9000) } })
        assertEquals("video", clip(id).file.readText())
        assertEquals(1000L, clip(id).trimStartMs)
        assertFalse(runBlocking { library.cut(clip(id)) { _, to, _, _ -> to.writeText("x"); runBlocking { library.deleteClips(listOf(clip(id))).join() }; Cut(0, 9000) } })
        assertEquals(0, library.folder.list()!!.size)
    }

    @Test fun folders() {
        assertEquals("DCIM/Climbing", videoFolder("primary:DCIM/Climbing"))
        assertEquals("Movies", videoFolder("primary:Movies"))
        assertNull(videoFolder("primary:Download/x"))
        assertNull(videoFolder("1A2B-3C4D:DCIM/Climbing")) // SD card
    }

    @Test fun goodTriesHaveTheirOwnAlbum() {
        val id = add("nearly", false)
        copyAll()
        assertEquals("Movies/SendCam Good Tries", library.albums.value.good)
        library.setAlbums(Albums("Movies/Sends", null, good = "Movies/Good"))
        assertEquals("Movies/Good", restarted().albums.value.good)
        runBlocking { library.setKind(listOf(id), Kind.GOOD).join() }
        copyAll()
        assertEquals(1, albums.size)
        assertEquals("Movies/Good", albums.single())
    }

    /** Until 0.16.0 everything went to one album. */
    @Test fun oldCopiesAreSortedOnce() {
        runBlocking { library.sorting.join() }
        fun old(vararg settings: Pair<String, String>) = app.getSharedPreferences("settings", 0).edit().clear().apply { settings.forEach { putString(it.first, it.second) } }.commit()
        fun put(vararg names: String) = names.forEachIndexed { i, name -> gallery.videos[i + 1L] = "Movies/SendCam"; gallery.names[i + 1L] = name }
        put("Send_1.mp4", "Attempt_1.mp4", "GoodTry_1.mp4", "SendCam_1.mp4", "mine.mp4")
        val sorted = listOf("Movies/SendCam Sends", "Movies/SendCam Attempts", "Movies/SendCam Good Tries", "Movies/SendCam Instagram", "Movies/SendCam")
        old("album_sends" to "Movies/SendCam", "album_attempts" to "Movies/SendCam", "album_instagram" to "Movies/SendCam") // saved together with another album
        gallery.full = true
        restarted().let { runBlocking { it.sorting.join() }; assertEquals(Albums(), it.albums.value) }
        assertEquals(List(5) { "Movies/SendCam" }, albums)
        gallery.full = false
        runBlocking { restarted().sorting.join() } // tries again
        assertEquals(sorted, albums)
        restarted().setAlbums(Albums("Movies/SendCam", "Movies/SendCam")) // now it is a choice
        put("Send_1.mp4", "Attempt_1.mp4")
        restarted().let { runBlocking { it.sorting.join() }; assertEquals("Movies/SendCam", it.albums.value.sends) }
        assertEquals(List(2) { "Movies/SendCam" }, albums.take(2))
        // Albums chosen before stay, and so do the copies of those kinds
        old("album_sends" to "DCIM/Climbing", "album_attempts" to "")
        restarted().let { runBlocking { it.sorting.join() }; assertEquals(Albums("DCIM/Climbing", null), it.albums.value) }
        assertEquals(List(2) { "Movies/SendCam" }, albums.take(2))
    }
}

/** The library as version 0.5.0 left it. OldAttemptsTest has the one of 0.4.0. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UpgradeTest {
    @Test fun libraryOfVersion5IsKept() {
        val app = RuntimeEnvironment.getApplication()
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath("library.db").apply { parentFile!!.mkdirs() }, null).use {
            it.execSQL("CREATE TABLE session (id INTEGER PRIMARY KEY, started_at INTEGER NOT NULL, deleted_attempts INTEGER NOT NULL DEFAULT 0)")
            it.execSQL(
                "CREATE TABLE clip (id INTEGER PRIMARY KEY, session_id INTEGER NOT NULL, file TEXT NOT NULL, " +
                    "taken_at INTEGER NOT NULL, duration INTEGER NOT NULL, trim_start INTEGER NOT NULL, " +
                    "trim_end INTEGER NOT NULL, is_send INTEGER NOT NULL, unsure INTEGER NOT NULL, " +
                    "imported INTEGER NOT NULL, crop_center REAL NOT NULL, saved_uri TEXT, attempt_since INTEGER NOT NULL DEFAULT 0)",
            )
            it.execSQL("INSERT INTO session VALUES (7, 1000, 4)")
            it.execSQL("INSERT INTO clip VALUES (1, 7, 'a.mp4', 1000, 9000, 100, 8000, 1, 0, 0, 0.4, 'content://x', 55)")
            it.version = 2
        }
        val library = Library(app)
        while (library.sessions.value == null) Thread.sleep(5)
        val session = library.sessions.value!!.single()
        assertEquals(4, session.deletedAttempts)
        session.clips.single().let {
            assertEquals(100L to 8000L, it.trimStartMs to it.trimEndMs)
            assertEquals(55L, it.attemptSince); assertEquals("content://x", it.savedUri)
            assertFalse(it.muted); assertNull(it.copyUri); assertEquals(NO_COPY, it.copyPending)
        }
        // and it can learn now
        val made = Decision(1500, 7000, 6000, 5000, Result.SEND, 100, 8000)
        runBlocking { library.remember(1, made, listOf(Look(0, emptyList()))).join(); library.setCut(1, 200, 7000, .4f).join() }
        assertTrue(File(library.moves, "climbs.csv").readText().contains("1,1500,7000,6000,5000,SEND,100,8000,200,7000,1,1"))
    }

    /** The last version before the crop could follow the climber. */
    @Test fun libraryOfVersion14IsKept() {
        val app = RuntimeEnvironment.getApplication()
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath("library.db").apply { parentFile!!.mkdirs() }, null).use {
            it.execSQL("CREATE TABLE session (id INTEGER PRIMARY KEY, started_at INTEGER NOT NULL, deleted_attempts INTEGER NOT NULL DEFAULT 0)")
            it.execSQL(
                "CREATE TABLE clip (id INTEGER PRIMARY KEY, session_id INTEGER NOT NULL, file TEXT NOT NULL, " +
                    "taken_at INTEGER NOT NULL, duration INTEGER NOT NULL, trim_start INTEGER NOT NULL, " +
                    "trim_end INTEGER NOT NULL, is_send INTEGER NOT NULL, unsure INTEGER NOT NULL, " +
                    "imported INTEGER NOT NULL, crop_center REAL NOT NULL, saved_uri TEXT, attempt_since INTEGER NOT NULL DEFAULT 0, " +
                    "muted INTEGER NOT NULL DEFAULT 0, copy_uri TEXT, copy_pending INTEGER NOT NULL DEFAULT 0)",
            )
            it.execSQL(
                "CREATE TABLE climb (id INTEGER PRIMARY KEY AUTOINCREMENT, clip_id INTEGER, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, " +
                    "let_go_ms INTEGER, top_ms INTEGER, result TEXT NOT NULL, auto_from INTEGER NOT NULL, auto_to INTEGER NOT NULL, " +
                    "from_ms INTEGER NOT NULL, to_ms INTEGER NOT NULL, is_send INTEGER NOT NULL, " +
                    "shift INTEGER NOT NULL DEFAULT 0, chosen INTEGER NOT NULL DEFAULT 0)",
            )
            it.execSQL("INSERT INTO session VALUES (7, 1000, 4)")
            it.execSQL("INSERT INTO clip VALUES (1, 7, 'a.mp4', 1000, 9000, 100, 8000, 1, 0, 0, 0.4, 'content://x', 55, 1, 'content://y', 0)")
            it.version = 4
        }
        val library = Library(app)
        while (library.sessions.value == null) Thread.sleep(5)
        library.sessions.value!!.single().clips.single().let {
            assertEquals(100L to 8000L, it.trimStartMs to it.trimEndMs)
            assertTrue(it.muted && !it.follows)
            assertEquals("content://x" to "content://y", it.savedUri to it.copyUri)
        }
    }

    /** The last version without good tries. */
    @Test fun libraryOfVersion15IsKept() {
        val app = RuntimeEnvironment.getApplication()
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath("library.db").apply { parentFile!!.mkdirs() }, null).use {
            it.execSQL("CREATE TABLE session (id INTEGER PRIMARY KEY, started_at INTEGER NOT NULL, deleted_attempts INTEGER NOT NULL DEFAULT 0)")
            it.execSQL(
                "CREATE TABLE clip (id INTEGER PRIMARY KEY, session_id INTEGER NOT NULL, file TEXT NOT NULL, " +
                    "taken_at INTEGER NOT NULL, duration INTEGER NOT NULL, trim_start INTEGER NOT NULL, " +
                    "trim_end INTEGER NOT NULL, is_send INTEGER NOT NULL, unsure INTEGER NOT NULL, " +
                    "imported INTEGER NOT NULL, crop_center REAL NOT NULL, saved_uri TEXT, attempt_since INTEGER NOT NULL DEFAULT 0, " +
                    "muted INTEGER NOT NULL DEFAULT 0, copy_uri TEXT, copy_pending INTEGER NOT NULL DEFAULT 0, follows INTEGER NOT NULL DEFAULT 0)",
            )
            it.execSQL(
                "CREATE TABLE climb (id INTEGER PRIMARY KEY AUTOINCREMENT, clip_id INTEGER, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, " +
                    "let_go_ms INTEGER, top_ms INTEGER, result TEXT NOT NULL, auto_from INTEGER NOT NULL, auto_to INTEGER NOT NULL, " +
                    "from_ms INTEGER NOT NULL, to_ms INTEGER NOT NULL, is_send INTEGER NOT NULL, " +
                    "shift INTEGER NOT NULL DEFAULT 0, chosen INTEGER NOT NULL DEFAULT 0)",
            )
            it.execSQL("INSERT INTO session VALUES (7, 1000, 4)")
            it.execSQL("INSERT INTO clip VALUES (1, 7, 'a.mp4', 1000, 9000, 100, 8000, 1, 0, 0, 0.4, 'content://x', 55, 1, 'content://y', 0, 1)")
            it.execSQL("INSERT INTO clip VALUES (2, 7, 'b.mp4', 1000, 9000, 0, 9000, 0, 0, 0, 0.4, NULL, 55, 0, NULL, 0, 0)")
            it.version = 5
        }
        val library = Library(app)
        while (library.sessions.value == null) Thread.sleep(5)
        val session = library.sessions.value!!.single()
        session.sends.single().let {
            assertEquals(100L to 8000L, it.trimStartMs to it.trimEndMs)
            assertTrue(it.muted && it.follows)
            assertEquals("content://x" to "content://y", it.savedUri to it.copyUri)
        }
        assertEquals(listOf(2L), session.attempts.map { it.id })
        assertEquals(0, session.good.size)
        runBlocking { library.setKind(listOf(2), Kind.GOOD).join() }
        assertEquals(listOf(2L), library.sessions.value!!.single().good.map { it.id })
    }

    /** The last version that forgot a copy for Instagram when the crop changed. */
    @Test fun libraryOfVersion20IsKept() {
        val app = RuntimeEnvironment.getApplication()
        SQLiteDatabase.openOrCreateDatabase(app.getDatabasePath("library.db").apply { parentFile!!.mkdirs() }, null).use {
            it.execSQL("CREATE TABLE session (id INTEGER PRIMARY KEY, started_at INTEGER NOT NULL, deleted_attempts INTEGER NOT NULL DEFAULT 0)")
            it.execSQL(
                "CREATE TABLE clip (id INTEGER PRIMARY KEY, session_id INTEGER NOT NULL, file TEXT NOT NULL, " +
                    "taken_at INTEGER NOT NULL, duration INTEGER NOT NULL, trim_start INTEGER NOT NULL, " +
                    "trim_end INTEGER NOT NULL, is_send INTEGER NOT NULL, unsure INTEGER NOT NULL, " +
                    "imported INTEGER NOT NULL, crop_center REAL NOT NULL, saved_uri TEXT, attempt_since INTEGER NOT NULL DEFAULT 0, " +
                    "muted INTEGER NOT NULL DEFAULT 0, copy_uri TEXT, copy_pending INTEGER NOT NULL DEFAULT 0, follows INTEGER NOT NULL DEFAULT 0, good INTEGER NOT NULL DEFAULT 0)",
            )
            it.execSQL(
                "CREATE TABLE climb (id INTEGER PRIMARY KEY AUTOINCREMENT, clip_id INTEGER, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, " +
                    "let_go_ms INTEGER, top_ms INTEGER, result TEXT NOT NULL, auto_from INTEGER NOT NULL, auto_to INTEGER NOT NULL, " +
                    "from_ms INTEGER NOT NULL, to_ms INTEGER NOT NULL, is_send INTEGER NOT NULL, " +
                    "shift INTEGER NOT NULL DEFAULT 0, chosen INTEGER NOT NULL DEFAULT 0)",
            )
            it.execSQL("INSERT INTO session VALUES (7, 1000, 4)")
            it.execSQL("INSERT INTO clip VALUES (1, 7, 'a.mp4', 1000, 9000, 100, 8000, 1, 0, 0, 0.4, 'content://x', 55, 1, 'content://y', 0, 1, 0)")
            it.execSQL("INSERT INTO clip VALUES (2, 7, 'b.mp4', 1000, 9000, 0, 9000, 0, 0, 0, 0.4, NULL, 55, 0, NULL, 0, 0, 1)")
            it.version = 6
        }
        val library = Library(app)
        while (library.sessions.value == null) Thread.sleep(5)
        val session = library.sessions.value!!.single()
        session.sends.single().let {
            assertEquals(100L to 8000L, it.trimStartMs to it.trimEndMs)
            assertTrue(it.muted && it.follows)
            assertEquals("content://x" to "content://y", it.savedUri to it.copyUri)
            assertFalse(it.savedOld)
        }
        assertEquals(listOf(2L), session.good.map { it.id })
    }
}
