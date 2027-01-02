package com.nylio.sendcam.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import com.nylio.sendcam.camera.Quality
import com.nylio.sendcam.camera.Rewind
import com.nylio.sendcam.detect.Result
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min

/** GOOD: not a send, but worth keeping. It is never deleted by itself. */
enum class Kind { SEND, GOOD, ATTEMPT }

data class Clip(
    val id: Long,
    val sessionId: Long,
    val file: File,
    val takenAt: Long,
    val durationMs: Long,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val kind: Kind,
    val unsure: Boolean, // the climber left the picture, so the end is a guess
    val imported: Boolean,
    val cropCenter: Float, // middle of the 4:5 crop, as a fraction of the height
    val savedUri: String?, // the copy for Instagram in the gallery, when there is one for this trim
    val attemptSince: Long, // when it was added or moved to the attempts, whatever day it was filmed
    val muted: Boolean, // plays and is saved without sound
    val copyUri: String?, // the full copy in the gallery, made by itself
    val copyPending: Int, // NO_COPY, COPY or REFRESH_COPY
    val follows: Boolean, // the 4:5 crop moves with the climber, along the path
    val savedOld: Boolean = false, // the crop or the sound changed since it was saved: still saved, but the next time a new copy is made
) {
    val thumb get() = File(file.parentFile, file.nameWithoutExtension + ".jpg")

    /** How the crop moves if it follows the climber. Only for climbs whose movements the app saw. */
    val path get() = File(file.parentFile, file.nameWithoutExtension + ".path")
    val isSend get() = kind == Kind.SEND
    val lengthMs get() = trimEndMs - trimStartMs

    /** Time until this attempt is deleted, if old attempts are. */
    fun timeLeft(now: Long = System.currentTimeMillis()) = attemptSince + KEEP_ATTEMPTS_MS - now
}

/** deletedAttempts: how many attempts were deleted for being old. They still count. */
data class Session(val id: Long, val startedAt: Long, val clips: List<Clip>, val deletedAttempts: Int = 0) {
    val sends = of(Kind.SEND)
    val good = of(Kind.GOOD)
    val attempts = of(Kind.ATTEMPT)
    val attemptCount get() = attempts.size + deletedAttempts

    /** Everything that was not a send. */
    val tries get() = good.size + attemptCount
    val isEmpty get() = clips.isEmpty() && deletedAttempts == 0
    val date: LocalDate get() = dateOf(startedAt)
    val lastActivity get() = max(startedAt, clips.maxOfOrNull { it.takenAt } ?: 0L)

    fun of(kind: Kind) = clips.filter { it.kind == kind }
    fun count(kind: Kind) = if (kind == Kind.ATTEMPT) attemptCount else of(kind).size
}

const val NO_COPY = 0
const val COPY = 1
const val REFRESH_COPY = 2 // the cut changed: only if the copy is still in the gallery

/** Where everything went until 0.16.0. */
const val OLD_ALBUM = "Movies/SendCam"

/** One folder for each kind, side by side: Google Photos shows only the last part of the name, and backs up whole folders. */
const val SENDS_ALBUM = "Movies/SendCam Sends"
const val GOOD_ALBUM = "Movies/SendCam Good Tries"
const val ATTEMPTS_ALBUM = "Movies/SendCam Attempts"
const val INSTAGRAM_ALBUM = "Movies/SendCam Instagram"

/** Folders in the gallery. Everything is copied by default. Null: clips of this kind are not copied by themselves. */
data class Albums(val sends: String? = SENDS_ALBUM, val attempts: String? = ATTEMPTS_ALBUM, val instagram: String = INSTAGRAM_ALBUM, val good: String? = GOOD_ALBUM) {
    fun of(kind: Kind) = when (kind) { Kind.SEND -> sends; Kind.GOOD -> good; Kind.ATTEMPT -> attempts }
}

const val KEEP_ATTEMPTS_MS = 24 * 3_600_000L

fun dateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

/** The same time of day, as many days later or earlier as from one day to the other. */
fun moveDays(ms: Long, from: LocalDate, to: LocalDate): Long =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).plusDays(ChronoUnit.DAYS.between(from, to)).toInstant().toEpochMilli()

/** All sessions and clips. Clips are files in the app's own storage, described in a small database. */
class Library internal constructor(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val db = Db(app)
    val folder = File(app.getExternalFilesDir(null) ?: app.filesDir, "clips").apply { mkdirs() }

    private val _sessions = MutableStateFlow<List<Session>?>(null)

    /** Newest first. Null until loaded. */
    val sessions: StateFlow<List<Session>?> = _sessions

    private val settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _deletesAttempts = MutableStateFlow(settings.getBoolean(DELETE_ATTEMPTS, false))

    /** The setting to delete attempts after 24 hours. Off unless the user turns it on. */
    val deletesAttempts: StateFlow<Boolean> = _deletesAttempts

    init {
        // Until 0.16.0 everything shared one album, and it was saved as if chosen when any other album was
        if (!settings.contains(SORTED)) settings.edit().apply {
            listOf(SENDS, GOOD, ATTEMPTS, INSTAGRAM).forEach { if (settings.getString(it, null) == OLD_ALBUM) remove(it) }
            putBoolean(SORTED, false)
        }.apply()
    }

    /** Empty when the user chose not to copy, which is not the same as never having chosen. */
    private fun album(key: String, otherwise: String) = settings.getString(key, null) ?: otherwise

    private val _albums = MutableStateFlow(
        Albums(
            album(SENDS, SENDS_ALBUM).ifEmpty { null }, album(ATTEMPTS, ATTEMPTS_ALBUM).ifEmpty { null }, album(INSTAGRAM, INSTAGRAM_ALBUM),
            album(GOOD, if (album(SENDS, SENDS_ALBUM).isEmpty()) "" else GOOD_ALBUM).ifEmpty { null },
        ),
    )

    /** Where clips are copied to in the gallery. */
    val albums: StateFlow<Albums> = _albums

    private val _rewindMinutes = MutableStateFlow(settings.getInt(REWIND, Rewind.DEFAULT_MINUTES))

    /** How much is kept for climbs that the app missed. */
    val rewindMinutes: StateFlow<Int> = _rewindMinutes

    fun setRewindMinutes(minutes: Int) {
        settings.edit().putInt(REWIND, minutes).apply()
        _rewindMinutes.value = minutes
    }

    private val _quality = MutableStateFlow(Quality.of(settings.getString(QUALITY, null)))
    val quality: StateFlow<Quality> = _quality

    /** For the next time the camera opens. Clips that exist already stay as they are. */
    fun setQuality(quality: Quality) {
        settings.edit().putString(QUALITY, quality.name).apply()
        _quality.value = quality
    }

    private val _follows = MutableStateFlow(settings.getBoolean(FOLLOW, false))

    /** The crop of new clips follows the climber. */
    val follows: StateFlow<Boolean> = _follows

    fun setFollows(on: Boolean) {
        settings.edit().putBoolean(FOLLOW, on).apply()
        _follows.value = on
    }

    /** The zoom of the camera, as the user left it. */
    var zoom: Float
        get() = settings.getFloat(ZOOM, 1f)
        set(value) = settings.edit().putFloat(ZOOM, value).apply()

    private val _dims = MutableStateFlow(settings.getBoolean(DIMS, true))

    /** The screen goes dark while the camera waits and films, as it uses a lot of the battery. */
    val dims: StateFlow<Boolean> = _dims

    fun setDims(on: Boolean) {
        settings.edit().putBoolean(DIMS, on).apply()
        _dims.value = on
    }

    private val _sounds = MutableStateFlow(settings.getBoolean(SOUNDS, true))

    /** Short sounds when filming starts and when a climb is saved. */
    val sounds: StateFlow<Boolean> = _sounds

    fun setSounds(on: Boolean) {
        settings.edit().putBoolean(SOUNDS, on).apply()
        _sounds.value = on
    }

    private val _phoneMic = MutableStateFlow(settings.getBoolean(PHONE_MIC, false))

    /** Always film with the phone's own microphone. Otherwise Android chooses it, which can change the mode of earbuds. */
    val phoneMic: StateFlow<Boolean> = _phoneMic

    fun setPhoneMic(on: Boolean) {
        settings.edit().putBoolean(PHONE_MIC, on).apply()
        _phoneMic.value = on
    }

    /** How the user likes clips trimmed, learned from the ones they changed. */
    @Volatile var habits = Habits()
        private set

    /** The movements and the list of climbs, as numbers only. Where a computer can read them, to improve the detector. */
    val moves = File(app.getExternalFilesDir(null) ?: app.filesDir, "moves")

    /** The camera is in use. Copies wait, so that they never slow down filming. */
    val filming = MutableStateFlow(false)

    /** Clips are being saved to the gallery, so none may be deleted by itself. */
    @Volatile var saving = false

    init {
        scope.launch { reload(); learn() }
    }

    /** Once: the copies of the time when everything shared one album go to their own albums. */
    internal val sorting = CoroutineScope(Dispatchers.IO).launch {
        if (!settings.getBoolean(SORTED, false) && sortCopies(app, _albums.value)) settings.edit().putBoolean(SORTED, true).apply()
    }

    @Synchronized
    private fun reload() {
        val clips = db.readableDatabase.query("clip", null, null, null, null, null, "taken_at").use { c ->
            buildList { while (c.moveToNext()) add(clip(c)) }
        }.groupBy { it.sessionId }
        _sessions.value = db.readableDatabase.query("session", null, null, null, null, null, "started_at DESC").use { c ->
            buildList {
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    add(Session(id, c.getLong(1), clips[id].orEmpty(), c.getInt(c.getColumnIndexOrThrow("deleted_attempts"))))
                }
            }
        }
    }

    private fun clip(c: Cursor): Clip {
        fun long(n: String) = c.getLong(c.getColumnIndexOrThrow(n))
        fun text(n: String) = c.getString(c.getColumnIndexOrThrow(n))
        return Clip(
            long("id"), long("session_id"), File(folder, text("file")), long("taken_at"), long("duration"),
            long("trim_start"), long("trim_end"),
            if (long("is_send") == 1L) Kind.SEND else if (long("good") == 1L) Kind.GOOD else Kind.ATTEMPT, long("unsure") == 1L, long("imported") == 1L,
            c.getFloat(c.getColumnIndexOrThrow("crop_center")), text("saved_uri"),
            long("attempt_since"), long("muted") == 1L, text("copy_uri"), long("copy_pending").toInt(), long("follows") == 1L, long("saved_old") == 1L,
        )
    }

    fun newSession(startedAt: Long = System.currentTimeMillis()): Long {
        val id = db.writableDatabase.insert("session", null, ContentValues().apply { put("started_at", startedAt) })
        reload()
        return id
    }

    fun addClip(
        sessionId: Long, file: File, takenAt: Long, durationMs: Long, trimStartMs: Long, trimEndMs: Long,
        kind: Kind, unsure: Boolean = false, imported: Boolean = false, cropCenter: Float = 0.5f, follows: Boolean = false,
    ): Long {
        val id = db.writableDatabase.insert(
            "clip", null,
            ContentValues().apply {
                put("session_id", sessionId); put("file", file.name); put("taken_at", takenAt)
                put("duration", durationMs); put("trim_start", trimStartMs); put("trim_end", trimEndMs)
                put("is_send", kind == Kind.SEND); put("good", kind == Kind.GOOD); put("unsure", unsure); put("imported", imported); put("crop_center", cropCenter)
                put("attempt_since", System.currentTimeMillis()); put("follows", follows)
                put("copy_pending", if (!imported && _albums.value.of(kind) != null) COPY else NO_COPY) // imported ones are in the gallery already
            },
        )
        reload()
        copyLater()
        return id
    }

    /** Keeps what the app decided about this clip, to compare it with what the user makes of it. */
    fun remember(clipId: Long, made: Decision, looks: List<Look>) = scope.launch {
        val id = db.writableDatabase.insert(
            "climb", null,
            ContentValues().apply {
                put("clip_id", clipId); put("start_ms", made.startMs); put("end_ms", made.endMs)
                put("let_go_ms", made.letGoMs); put("top_ms", made.topMs); put("result", made.result.name)
                put("auto_from", made.fromMs); put("auto_to", made.toMs); put("from_ms", made.fromMs); put("to_ms", made.toMs)
                put("is_send", made.result == Result.SEND)
            },
        )
        runCatching { writeMoves(movesOf(id), looks) }.onFailure { Log.e("Library", "moves", it) }
        val tooOld = id - MOST_CLIMBS
        moves.listFiles { f -> (f.name.substringBefore('.').toLongOrNull() ?: Long.MAX_VALUE) <= tooOld }?.forEach { it.delete() }
        db.writableDatabase.delete("climb", "id<=?", arrayOf("$tooOld"))
        learn()
    }

    private fun movesOf(climb: Long) = File(moves, "$climb.csv.gz")

    /** The user changed, cut or saved clips: learns from it. */
    private fun learn() {
        val choices = mutableListOf<Choice>()
        val list = StringBuilder("climb,start,end,let_go,top,result,auto_from,auto_to,from,to,is_send,chosen\n")
        db.readableDatabase.rawQuery(
            "SELECT id, start_ms, end_ms, let_go_ms, top_ms, result, auto_from, auto_to, from_ms, to_ms, is_send, chosen FROM climb ORDER BY chosen DESC, id DESC", null,
        ).use { c ->
            fun long(i: Int) = if (c.isNull(i)) null else c.getLong(i)
            while (c.moveToNext()) {
                list.append((0 until c.columnCount).joinToString(",") { c.getString(it).orEmpty() }).append('\n')
                val made = Decision(c.getLong(1), c.getLong(2), long(3), long(4), Result.valueOf(c.getString(5)), c.getLong(6), c.getLong(7))
                if (c.getLong(11) > 0) choices += Choice(made, c.getLong(8), c.getLong(9), c.getInt(10) == 1)
            }
        }
        habits = Habits.learn(choices)
        runCatching { moves.mkdirs(); File(moves, "climbs.csv").writeText("$list") }
    }

    /** The trim of this clip is as the user wants it. */
    private fun chosen(id: Long, also: String = "", vararg values: Any) {
        db.writableDatabase.execSQL("UPDATE climb SET chosen=(SELECT MAX(chosen) + 1 FROM climb)$also WHERE clip_id=?", arrayOf(*values, id))
        learn()
    }

    private fun edit(ids: Collection<Long>, change: ContentValues.() -> Unit) = scope.launch {
        ids.forEach { db.writableDatabase.update("clip", ContentValues().apply(change), "id=?", arrayOf("$it")) }
        reload()
    }

    fun setKind(ids: Collection<Long>, kind: Kind) = scope.launch {
        val send = if (kind == Kind.SEND) 1 else 0
        val good = if (kind == Kind.GOOD) 1 else 0
        val copy = if (_albums.value.of(kind) != null) COPY else NO_COPY
        ids.forEach {
            // The copy follows to the other album, or goes away if that kind is not copied. It is only a copy.
            db.writableDatabase.execSQL(
                "UPDATE clip SET copy_pending = CASE WHEN (is_send=? AND good=?) OR imported=1 THEN copy_pending WHEN copy_uri IS NOT NULL THEN $COPY ELSE $copy END, " +
                    "is_send=?, good=?, unsure=0 WHERE id=?",
                arrayOf(send, good, send, good, it),
            )
            db.writableDatabase.execSQL("UPDATE climb SET is_send=? WHERE clip_id=?", arrayOf(send, it))
            // A clip moved by mistake is not deleted at once
            if (kind == Kind.ATTEMPT) db.writableDatabase.execSQL("UPDATE clip SET attempt_since=? WHERE id=?", arrayOf(System.currentTimeMillis(), it))
        }
        reload()
        learn()
        copyLater()
    }

    fun move(ids: Collection<Long>, sessionId: Long) = edit(ids) { put("session_id", sessionId) }
    fun setSaved(id: Long, uri: String) = scope.launch {
        edit(listOf(id)) { put("saved_uri", uri); put("saved_old", false) }.join()
        chosen(id) // good enough to post
    }

    fun setCut(id: Long, startMs: Long, endMs: Long, cropCenter: Float) = scope.launch {
        val moved = db.readableDatabase.rawQuery("SELECT 1 FROM clip WHERE id=? AND (trim_start<>? OR trim_end<>?)", arrayOf("$id", "$startMs", "$endMs")).use { it.moveToFirst() }
        db.writableDatabase.execSQL(
            "UPDATE clip SET copy_pending = CASE WHEN trim_start=? AND trim_end=? THEN copy_pending ELSE $REFRESH END, " +
                "saved_uri = CASE WHEN trim_start=? AND trim_end=? THEN saved_uri END, saved_old = CASE WHEN crop_center=? THEN saved_old ELSE 1 END, " +
                "trim_start=?, trim_end=?, crop_center=?, unsure=0 WHERE id=?",
            arrayOf(startMs, endMs, startMs, endMs, cropCenter, startMs, endMs, cropCenter, id),
        )
        if (moved) chosen(id, ", from_ms=?-shift, to_ms=?-shift", startMs, endMs)
        reload()
        copyLater()
    }

    /**
     * Deletes what the trim leaves out, for good. Runs on when the screen is left. False if it did not work,
     * and then the clip is as it was: the old file goes only after the new one was checked and is in use.
     */
    suspend fun cut(clip: Clip, cutter: (File, File, Long, Long) -> Cut = ::cutVideo): Boolean = scope.async(Dispatchers.IO) {
        val new = File(folder, "cut_${System.nanoTime()}.mp4")
        val thumb = File(folder, new.nameWithoutExtension + ".jpg")
        val path = File(folder, new.nameWithoutExtension + ".path")
        val used = runCatching {
            val cut = cutter(clip.file, new, clip.trimStartMs, clip.trimEndMs)
            if (clip.thumb.exists()) clip.thumb.copyTo(thumb, true)
            CropPath.read(clip.path)?.shifted(cut.startMs - clip.trimStartMs)?.write(path)
            db.writableDatabase.update(
                "clip",
                ContentValues().apply {
                    put("file", new.name); put("duration", cut.durationMs); put("unsure", false)
                    put("trim_start", cut.startMs); put("trim_end", minOf(cut.startMs + clip.lengthMs, cut.durationMs))
                },
                "id=? AND file=? AND trim_start=? AND trim_end=?", // not if it was changed or deleted meanwhile
                arrayOf("${clip.id}", clip.file.name, "${clip.trimStartMs}", "${clip.trimEndMs}"),
            ) > 0 && true.also { chosen(clip.id, ", shift=shift+?", cut.startMs - clip.trimStartMs) }
        }.onFailure { Log.e("Library", "cut ${clip.id}", it) }.getOrDefault(false)
        if (used) { clip.file.delete(); clip.thumb.delete(); clip.path.delete() } else { new.delete(); thumb.delete(); path.delete() }
        reload()
        used
    }.await()

    fun setMuted(id: Long, muted: Boolean) = scope.launch {
        db.writableDatabase.execSQL("UPDATE clip SET copy_pending = $REFRESH, muted=?, saved_old=1 WHERE id=?", arrayOf(if (muted) 1 else 0, id))
        reload()
        copyLater()
    }

    /** The crop follows the climber, or stays where the user put it. Only for Instagram: the copy in the gallery shows the whole picture. */
    fun setFollows(id: Long, on: Boolean) = edit(listOf(id)) { put("follows", on); put("saved_old", true) }

    /** From now on. Clips that exist already stay where they are. */
    fun setAlbums(albums: Albums) {
        settings.edit().putString(SENDS, albums.sends.orEmpty()).putString(GOOD, albums.good.orEmpty()).putString(ATTEMPTS, albums.attempts.orEmpty()).putString(INSTAGRAM, albums.instagram).apply()
        _albums.value = albums
    }

    /** Starts the copies to the gallery, if any are waiting. */
    fun copyLater() = scope.launch {
        if (nextToCopy(emptySet()) != null) GalleryCopyJob.schedule(app)
    }

    internal fun nextToCopy(except: Set<Long>): Clip? =
        db.readableDatabase.query("clip", null, "copy_pending<>$NO_COPY", null, null, null, "taken_at").use { c ->
            while (c.moveToNext()) clip(c).let { if (it.id !in except) return it }
            null
        }

    /** Remembers the copy of this clip. False if the clip was changed or deleted while it was copied. */
    internal suspend fun setCopied(clip: Clip, uri: String?): Boolean = withContext(scope.coroutineContext.minusKey(Job)) {
        val done = db.writableDatabase.update(
            "clip", ContentValues().apply { put("copy_uri", uri); put("copy_pending", NO_COPY) },
            "id=? AND trim_start=? AND trim_end=? AND is_send=? AND good=? AND muted=?",
            arrayOf("${clip.id}", "${clip.trimStartMs}", "${clip.trimEndMs}", if (clip.isSend) "1" else "0", if (clip.kind == Kind.GOOD) "1" else "0", if (clip.muted) "1" else "0"),
        ) > 0
        reload()
        done
    }

    /** Moves the session and its clips to another day. */
    fun setDay(session: Session, day: LocalDate) = scope.launch {
        fun set(table: String, column: String, id: Long, ms: Long) = db.writableDatabase.update(
            table, ContentValues().apply { put(column, moveDays(ms, session.date, day)) }, "id=?", arrayOf("$id"),
        )
        db.writableDatabase.beginTransaction()
        try {
            set("session", "started_at", session.id, session.startedAt)
            session.clips.forEach { set("clip", "taken_at", it.id, it.takenAt) }
            db.writableDatabase.setTransactionSuccessful()
        } finally {
            db.writableDatabase.endTransaction()
        }
        reload()
    }

    fun deleteClips(clips: Collection<Clip>) = scope.launch {
        clips.forEach { remove(it) }
        reload()
    }

    fun deleteSession(session: Session) = scope.launch {
        session.clips.forEach { remove(it) }
        db.writableDatabase.delete("session", "id=?", arrayOf("${session.id}"))
        reload()
    }

    fun setDeletesAttempts(on: Boolean) {
        settings.edit().putBoolean(DELETE_ATTEMPTS, on).apply()
        _deletesAttempts.value = on
        CleanUpJob.schedule(app, on)
        deleteOldAttempts()
    }

    /** Deletes the videos of attempts older than 24 hours and their copies in the gallery, if the user asked for it. The session keeps their number. */
    fun deleteOldAttempts(now: Long = System.currentTimeMillis()) = scope.launch {
        if (!_deletesAttempts.value || saving) return@launch
        val old = db.readableDatabase.query("clip", null, "is_send=0 AND good=0", null, null, null, null).use { c ->
            buildList { while (c.moveToNext()) add(clip(c)) }
        }.filter { it.timeLeft(now) <= 0 }
        val gone = mutableSetOf<String>()
        old.forEach {
            if (!it.file.delete() && it.file.exists()) return@forEach // try again next time
            it.thumb.delete()
            it.path.delete()
            db.writableDatabase.beginTransaction()
            try {
                db.writableDatabase.execSQL("UPDATE session SET deleted_attempts = deleted_attempts + 1 WHERE id=?", arrayOf(it.sessionId))
                db.writableDatabase.delete("clip", "id=?", arrayOf("${it.id}"))
                db.writableDatabase.execSQL("UPDATE climb SET clip_id=NULL WHERE clip_id=?", arrayOf(it.id)) // its movements stay, as numbers
                db.writableDatabase.setTransactionSuccessful()
            } finally {
                db.writableDatabase.endTransaction()
            }
            it.copyUri?.let(gone::add)
        }
        if (old.isNotEmpty()) reload()
        val used = db.readableDatabase.rawQuery("SELECT copy_uri FROM clip WHERE copy_uri IS NOT NULL", null).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
        deleteAttemptCopies(app, _albums.value, gone, used, now - KEEP_ATTEMPTS_MS)
    }

    /** The user deletes the clip: its movements go too. Only the times of the trim stay, for the habits. */
    private fun remove(clip: Clip) {
        db.readableDatabase.rawQuery("SELECT id FROM climb WHERE clip_id=?", arrayOf("${clip.id}")).use { c -> while (c.moveToNext()) movesOf(c.getLong(0)).delete() }
        db.writableDatabase.execSQL("UPDATE climb SET clip_id=NULL WHERE clip_id=?", arrayOf(clip.id))
        db.writableDatabase.delete("clip", "id=?", arrayOf("${clip.id}"))
        clip.file.delete()
        clip.thumb.delete()
        clip.path.delete()
    }

    private class Db(context: Context) : SQLiteOpenHelper(context, "library.db", null, 7) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE session (id INTEGER PRIMARY KEY, started_at INTEGER NOT NULL, deleted_attempts INTEGER NOT NULL DEFAULT 0)")
            db.execSQL(
                "CREATE TABLE clip (id INTEGER PRIMARY KEY, session_id INTEGER NOT NULL, file TEXT NOT NULL, " +
                    "taken_at INTEGER NOT NULL, duration INTEGER NOT NULL, trim_start INTEGER NOT NULL, " +
                    "trim_end INTEGER NOT NULL, is_send INTEGER NOT NULL, unsure INTEGER NOT NULL, " +
                    "imported INTEGER NOT NULL, crop_center REAL NOT NULL, saved_uri TEXT, " +
                    "attempt_since INTEGER NOT NULL DEFAULT 0, muted INTEGER NOT NULL DEFAULT 0, copy_uri TEXT, " +
                    "copy_pending INTEGER NOT NULL DEFAULT 0, follows INTEGER NOT NULL DEFAULT 0, good INTEGER NOT NULL DEFAULT 0, " +
                    "saved_old INTEGER NOT NULL DEFAULT 0)",
            )
            createClimbs(db)
        }

        /**
         * What the app decided about the climbs it filmed, and what the user made of it. Times are ms in the file as it was filmed.
         * shift: added to them, they are times in the file as it is now. chosen: 0, or higher the later the user chose the trim.
         */
        private fun createClimbs(db: SQLiteDatabase) = db.execSQL(
            "CREATE TABLE climb (id INTEGER PRIMARY KEY AUTOINCREMENT, clip_id INTEGER, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, " +
                "let_go_ms INTEGER, top_ms INTEGER, result TEXT NOT NULL, auto_from INTEGER NOT NULL, auto_to INTEGER NOT NULL, " +
                "from_ms INTEGER NOT NULL, to_ms INTEGER NOT NULL, is_send INTEGER NOT NULL, " +
                "shift INTEGER NOT NULL DEFAULT 0, chosen INTEGER NOT NULL DEFAULT 0)",
        )

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE session ADD COLUMN deleted_attempts INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE clip ADD COLUMN attempt_since INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE clip SET attempt_since = ${System.currentTimeMillis()}") // 24 hours from now
            }
            if (oldVersion < 3) {
                db.execSQL("ALTER TABLE clip ADD COLUMN muted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE clip ADD COLUMN copy_uri TEXT")
                db.execSQL("ALTER TABLE clip ADD COLUMN copy_pending INTEGER NOT NULL DEFAULT 0")
            }
            if (oldVersion < 4) createClimbs(db)
            if (oldVersion < 5) db.execSQL("ALTER TABLE clip ADD COLUMN follows INTEGER NOT NULL DEFAULT 0")
            if (oldVersion < 6) db.execSQL("ALTER TABLE clip ADD COLUMN good INTEGER NOT NULL DEFAULT 0") // only if is_send is 0
            if (oldVersion < 7) db.execSQL("ALTER TABLE clip ADD COLUMN saved_old INTEGER NOT NULL DEFAULT 0")
        }
    }

    companion object {
        private const val MOST_CLIMBS = 500L // about 12 MB of movements
        private const val DELETE_ATTEMPTS = "delete_attempts"
        private const val QUALITY = "quality"
        private const val REWIND = "rewind_minutes"
        private const val FOLLOW = "follow"
        private const val SOUNDS = "sounds"
        private const val PHONE_MIC = "phone_mic"
        private const val ZOOM = "zoom"
        private const val DIMS = "dim_screen"
        private const val SENDS = "album_sends"
        private const val GOOD = "album_good"
        private const val ATTEMPTS = "album_attempts"
        private const val INSTAGRAM = "album_instagram"
        private const val SORTED = "albums_sorted"
        private const val REFRESH = "CASE WHEN copy_pending=$COPY THEN $COPY WHEN copy_uri IS NOT NULL THEN $REFRESH_COPY ELSE $NO_COPY END"
        @Volatile private var instance: Library? = null
        fun get(context: Context) = instance ?: synchronized(this) { instance ?: Library(context).also { instance = it } }
    }
}

private const val HOUR = 3_600_000L

/** The session a video filmed at this time belongs to: one that was going on, or else one of the same day. */
fun sessionFor(takenAt: Long, sessions: List<Session>): Session? =
    sessions.filter { takenAt in it.startedAt - 3 * HOUR..it.lastActivity + 3 * HOUR }
        .minByOrNull { max(0L, max(it.startedAt - takenAt, takenAt - it.lastActivity)) }
        ?: sessions.firstOrNull { it.date == dateOf(takenAt) }

/** Height of a 4:5 crop in a 9:16 picture. */
const val CROP_HEIGHT = (9f / 16f) / (4f / 5f)

/** Where to put the 4:5 crop: in the middle, unless the highest point of the hands or the ground would be cut. */
fun cropCenterFor(handsY: Float, groundY: Float): Float {
    val top = handsY - 0.07f
    val bottom = groundY + 0.04f
    val center = when {
        bottom - top > CROP_HEIGHT -> (top + bottom) / 2
        top < 0.5f - CROP_HEIGHT / 2 -> top + CROP_HEIGHT / 2
        else -> max(0.5f, bottom - CROP_HEIGHT / 2)
    }
    return min(1 - CROP_HEIGHT / 2, max(CROP_HEIGHT / 2, center))
}
