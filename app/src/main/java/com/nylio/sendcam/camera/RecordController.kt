package com.nylio.sendcam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.view.Surface
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.cropCenterFor
import com.nylio.sendcam.data.makeThumb
import com.nylio.sendcam.detect.Climb
import com.nylio.sendcam.detect.ClimbDetector
import com.nylio.sendcam.detect.Event
import com.nylio.sendcam.detect.Person
import com.nylio.sendcam.detect.PoseFinder
import com.nylio.sendcam.detect.Pt
import com.nylio.sendcam.detect.Result
import com.nylio.sendcam.detect.Route
import com.nylio.sendcam.detect.WallMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

data class RecordState(
    val route: Route? = null,
    val people: List<Person> = emptyList(),
    val filming: Boolean = false, // a climb was detected and is being written
    val byHand: Boolean = false,
    val filmingSinceMs: Long = 0,
    val wallFound: Boolean = true,
    val lastSaved: Result? = null,
    val savedCount: Int = 0,
    val widest: Float = 1f, // smallest zoom of this phone
    val error: String? = null,
)

/** Connects camera, pose model, detector and library. Lives as long as the record screen. */
class RecordController(private val context: Context, private val sessionId: Long) {
    private val library = Library.get(context)
    private val recorder = Recorder(context, ::onPicture) { message -> _state.update { it.copy(error = message) } }
    private val _state = MutableStateFlow(RecordState())
    val state: StateFlow<RecordState> = _state
    private var released = false

    // Only touched on the analysis thread
    private var finder: PoseFinder? = null
    private val matcher by lazy { WallMatcher() }
    private var detector: ClimbDetector? = null
    private var ending: Climb? = null // over, still filming the seconds after it
    private var lastWallCheck = 0.0
    private var wallMisses = 0

    init {
        recorder.analysisHandler.post(::restoreRoute)
    }

    fun start(surface: Surface, zoom: Float) {
        _state.update { it.copy(error = null) }
        recorder.start(surface, zoom)
        _state.update { it.copy(widest = recorder.zoomRange.lower) }
    }

    fun setZoom(zoom: Float) = recorder.setZoom(zoom)

    /** The app is left or the screen closes: save what was filmed and free the camera. */
    fun pause() {
        if (released) return
        val done = java.util.concurrent.CountDownLatch(1)
        recorder.analysisHandler.post {
            val d = detector
            when {
                _state.value.byHand -> save(null)
                ending != null -> save(ending)
                d?.climb != null -> { d.stop(); save(d.nextClimb()) }
            }
            ending = null
            _state.value.route?.let { detector = ClimbDetector(it) }
            _state.update { it.copy(filming = false, byHand = false, people = emptyList()) }
            done.countDown()
        }
        done.await(2, java.util.concurrent.TimeUnit.SECONDS)
        recorder.stop()
    }

    fun release() {
        pause()
        released = true
        recorder.analysisHandler.post { finder?.close(); finder = null }
        recorder.release()
    }

    /** wall: the upright picture on which the holds were tapped. */
    fun setRoute(route: Route, wall: Bitmap) = recorder.analysisHandler.post {
        val small = Bitmap.createScaledBitmap(wall, 360, 640, true)
        matcher.remember(small, route)
        useRoute(route)
        wallMisses = 0
        _state.update { it.copy(wallFound = true, lastSaved = null) }
        saveRoute(route, small)
    }

    fun clearRoute() = recorder.analysisHandler.post {
        detector = null
        _state.update { it.copy(route = null) }
    }

    private fun useRoute(route: Route) {
        detector = ClimbDetector(route)
        _state.update { it.copy(route = route) }
    }

    fun startByHand() = recorder.analysisHandler.post {
        if (_state.value.filming) return@post
        beginFile(System.nanoTime() / 1000 - 1_000_000)
        _state.update { it.copy(byHand = true, filming = true, filmingSinceMs = System.currentTimeMillis()) }
    }

    fun stopByHand() = recorder.analysisHandler.post {
        if (!_state.value.byHand) return@post
        save(null)
        _state.value.route?.let { detector = ClimbDetector(it) }
    }

    private fun onPicture(picture: Bitmap, timeUs: Long) {
        val d = detector ?: return
        val t = timeUs / 1e6
        val people = try {
            (finder ?: PoseFinder(context).also { finder = it }).find(picture, timeUs / 1000)
        } catch (e: Exception) {
            Log.e("RecordController", "pose", e)
            _state.update { it.copy(error = "Climb detection stopped: ${e.message}") }
            detector = null
            return
        }
        _state.update { it.copy(people = people) }
        if (_state.value.byHand) return

        when (d.step(t, people)) {
            Event.START -> {
                ending?.let(::save)
                ending = null
                beginFile(((d.climb!!.start - SPARE_BEFORE) * 1e6).toLong())
                _state.update { it.copy(filming = true, filmingSinceMs = System.currentTimeMillis(), lastSaved = null) }
            }
            Event.END -> ending = d.nextClimb()
            null -> Unit
        }
        ending?.let {
            if (t >= it.end + after(it) + 0.3) {
                save(it)
                ending = null
            }
        }
        if (d.climb == null && ending == null && t - lastWallCheck > 2.0) {
            lastWallCheck = t
            checkWall(picture)
        }
    }

    /** Moves the markers with the wall when the phone was moved. */
    private fun checkWall(picture: Bitmap) {
        val now = _state.value.route ?: return
        val found = runCatching { matcher.locate(picture) }.getOrNull()
        wallMisses = if (found == null) wallMisses + 1 else 0
        _state.update { it.copy(wallFound = wallMisses < 2) }
        if (found == null) return
        val moved = (found.start + found.finish).zip(now.start + now.finish).maxOf { (a, b) -> maxOf(abs(a.x - b.x), abs(a.y - b.y)) }
        if (moved > 0.012f || abs(found.matY - now.matY) > 0.012f) useRoute(found)
    }

    private fun beginFile(fromUs: Long) {
        recorder.startClip(File(library.folder, "climb_${System.currentTimeMillis()}.mp4"), fromUs)
    }

    /** climb is null when it was filmed by hand. */
    private fun save(climb: Climb?) {
        val route = _state.value.route
        val result = climb?.result
        _state.update { it.copy(filming = false, byHand = false) }
        recorder.finishClip { rec ->
            if (rec == null) return@finishClip
            val length = (rec.endUs - rec.startUs) / 1000
            fun inFile(t: Double) = ((t * 1e6 - rec.startUs) / 1000).toLong().coerceIn(0, length)
            val from = climb?.let { inFile(it.start - BEFORE) } ?: 0
            val to = climb?.let { inFile(it.end + after(it)) } ?: length
            val takenAt = System.currentTimeMillis() - (System.nanoTime() / 1000 - rec.startUs) / 1000
            background.launch {
                runCatching { makeThumb(rec.file, climb?.let { inFile(it.end) - 500 } ?: (length / 2)) }
                library.addClip(
                    sessionId, rec.file, takenAt, length, from, maxOf(to, from + 500).coerceAtMost(length),
                    isSend = result == Result.SEND, unsure = result == Result.LOST,
                    cropCenter = route?.let { r -> cropCenterFor(r.finish.minOf { it.y }, r.matY) } ?: 0.5f,
                )
                _state.update { it.copy(lastSaved = result ?: Result.ATTEMPT, savedCount = it.savedCount + 1) }
            }
        }
    }

    private fun after(c: Climb) = if (c.result == Result.SEND) 3.0 else 1.5

    // The last route is kept, so that the app can be closed or killed during a session.
    private val routeFile = File(context.filesDir, "route.json")
    private val wallFile = File(context.filesDir, "route.png")

    private fun saveRoute(route: Route, wall: Bitmap) {
        fun list(p: List<Pt>) = JSONArray().apply { p.forEach { put(JSONArray().put(it.x.toDouble()).put(it.y.toDouble())) } }
        wallFile.outputStream().use { wall.compress(Bitmap.CompressFormat.PNG, 100, it) }
        routeFile.writeText(
            JSONObject().put("session", sessionId).put("start", list(route.start)).put("finish", list(route.finish))
                .put("matY", route.matY.toDouble()).toString(),
        )
    }

    private fun restoreRoute() {
        runCatching {
            val o = JSONObject(routeFile.readText())
            if (o.getLong("session") != sessionId) return
            fun list(name: String) = o.getJSONArray(name).let { a ->
                List(a.length()) { a.getJSONArray(it).let { p -> Pt(p.getDouble(0).toFloat(), p.getDouble(1).toFloat()) } }
            }
            val route = Route(list("start"), list("finish"), o.getDouble("matY").toFloat())
            matcher.remember(BitmapFactory.decodeFile(wallFile.path), route)
            useRoute(route)
        }
    }

    private companion object {
        const val BEFORE = 1.5 // seconds shown before the climb
        const val SPARE_BEFORE = 6.0 // seconds kept in the file before it, in case the start was found late
        /** Outlives the screen, so that the last clip is saved when the app is left. */
        val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
