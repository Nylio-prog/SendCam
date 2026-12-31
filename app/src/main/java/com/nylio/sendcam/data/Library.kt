package com.nylio.sendcam.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.max
import kotlin.math.min

data class Clip(
    val id: Long,
    val sessionId: Long,
    val file: File,
    val takenAt: Long,
    val durationMs: Long,
    val trimStartMs: Long,
    val trimEndMs: Long,
    val isSend: Boolean,
    val unsure: Boolean, // the climber left the picture, so the end is a guess
    val imported: Boolean,
    val cropCenter: Float, // middle of the 4:5 crop, as a fraction of the height
    val savedUri: String?, // the copy in the gallery, when there is one for this trim
    val attemptSince: Long, // when it was added or moved to the attempts, whatever day it was filmed
) {
    val thumb get() = File(file.parentFile, file.nameWithoutExtension + ".jpg")
    val lengthMs get() = trimEndMs - trimStartMs

    /** Time until this attempt is deleted, if old attempts are. */
    fun timeLeft(now: Long = System.currentTimeMillis()) = attemptSince + KEEP_ATTEMPTS_MS - now
}

/** deletedAttempts: how many attempts were deleted for being old. They still count. */
data class Session(val id: Long, val startedAt: Long, val clips: List<Clip>, val deletedAttempts: Int = 0) {
    val sends = clips.filter { it.isSend }
    val attempts = clips.filter { !it.isSend }
    val attemptCount get() = attempts.size + deletedAttempts
    val isEmpty get() = clips.isEmpty() && deletedAttempts == 0
    val date: LocalDate get() = dateOf(startedAt)
    val lastActivity get() = max(startedAt, clips.maxOfOrNull { it.takenAt } ?: 0L)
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

    /** Clips are being saved to the gallery, so none may be deleted by itself. */
    @Volatile var saving = false

    init {
        scope.launch { reload() }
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
            long("trim_start"), long("trim_end"), long("is_send") == 1L, long("unsure") == 1L, long("imported") == 1L,
            c.getFloat(c.getColumnIndexOrThrow("crop_center")), text("saved_uri"),
            long("attempt_since"),
        )
    }

    fun newSession(startedAt: Long = System.currentTimeMillis()): Long {
        val id = db.writableDatabase.insert("session", null, ContentValues().apply { put("started_at", startedAt) })
        reload()
        return id
    }

    fun addClip(
        sessionId: Long, file: File, takenAt: Long, durationMs: Long, trimStartMs: Long, trimEndMs: Long,
        isSend: Boolean, unsure: Boolean = false, imported: Boolean = false, cropCenter: Float = 0.5f,
    ): Long {
        val id = db.writableDatabase.insert(
            "clip", null,
            ContentValues().apply {
                put("session_id", sessionId); put("file", file.name); put("taken_at", takenAt)
                put("duration", durationMs); put("trim_start", trimStartMs); put("trim_end", trimEndMs)
                put("is_send", isSend); put("unsure", unsure); put("imported", imported); put("crop_center", cropCenter)
                put("attempt_since", System.currentTimeMillis())
            },
        )
        reload()
        return id
    }

    private fun edit(ids: Collection<Long>, change: ContentValues.() -> Unit) = scope.launch {
        ids.forEach { db.writableDatabase.update("clip", ContentValues().apply(change), "id=?", arrayOf("$it")) }
        reload()
    }

    fun setSend(ids: Collection<Long>, isSend: Boolean) = edit(ids) {
        put("is_send", isSend); put("unsure", false)
        if (!isSend) put("attempt_since", System.currentTimeMillis()) // a send moved by mistake is not deleted at once
    }

    fun move(ids: Collection<Long>, sessionId: Long) = edit(ids) { put("session_id", sessionId) }
    fun setSaved(id: Long, uri: String) = edit(listOf(id)) { put("saved_uri", uri) }
    fun setCut(id: Long, startMs: Long, endMs: Long, cropCenter: Float) = edit(listOf(id)) {
        put("trim_start", startMs); put("trim_end", endMs); put("crop_center", cropCenter); put("unsure", false)
        putNull("saved_uri")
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

    /** Deletes the videos of attempts older than 24 hours, if the user asked for it. The session keeps their number. */
    fun deleteOldAttempts(now: Long = System.currentTimeMillis()) = scope.launch {
        if (!_deletesAttempts.value || saving) return@launch
        val old = db.readableDatabase.query("clip", null, "is_send=0", null, null, null, null).use { c ->
            buildList { while (c.moveToNext()) add(clip(c)) }
        }.filter { it.timeLeft(now) <= 0 }
        old.forEach {
            if (!it.file.delete() && it.file.exists()) return@forEach // try again next time
            it.thumb.delete()
            db.writableDatabase.beginTransaction()
            try {
                db.writableDatabase.execSQL("UPDATE session SET deleted_attempts = deleted_attempts + 1 WHERE id=?", arrayOf(it.sessionId))
                db.writableDatabase.delete("clip", "id=?", arrayOf("${it.id}"))
                db.writableDatabase.setTransactionSuccessful()
            } finally {
                db.writableDatabase.endTransaction()
            }
        }
        if (old.isNotEmpty()) reload()
    }

    private fun remove(clip: Clip) {
        db.writableDatabase.delete("clip", "id=?", arrayOf("${clip.id}"))
        clip.file.delete()
        clip.thumb.delete()
    }

    private class Db(context: Context) : SQLiteOpenHelper(context, "library.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE session (id INTEGER PRIMARY KEY, started_at INTEGER NOT NULL, deleted_attempts INTEGER NOT NULL DEFAULT 0)")
            db.execSQL(
                "CREATE TABLE clip (id INTEGER PRIMARY KEY, session_id INTEGER NOT NULL, file TEXT NOT NULL, " +
                    "taken_at INTEGER NOT NULL, duration INTEGER NOT NULL, trim_start INTEGER NOT NULL, " +
                    "trim_end INTEGER NOT NULL, is_send INTEGER NOT NULL, unsure INTEGER NOT NULL, " +
                    "imported INTEGER NOT NULL, crop_center REAL NOT NULL, saved_uri TEXT, " +
                    "attempt_since INTEGER NOT NULL DEFAULT 0)",
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE session ADD COLUMN deleted_attempts INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE clip ADD COLUMN attempt_since INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE clip SET attempt_since = ${System.currentTimeMillis()}") // 24 hours from now
            }
        }
    }

    companion object {
        private const val DELETE_ATTEMPTS = "delete_attempts"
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
