package com.nylio.sendcam.camera

import android.content.Context
import android.util.Log
import android.view.Surface
import androidx.annotation.StringRes
import com.nylio.sendcam.R
import com.nylio.sendcam.data.Kind
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.Look
import com.nylio.sendcam.data.cropCenterFor
import com.nylio.sendcam.data.decision
import com.nylio.sendcam.data.follow
import com.nylio.sendcam.data.makeThumb
import com.nylio.sendcam.detect.BodyFinder
import com.nylio.sendcam.detect.Climb
import com.nylio.sendcam.detect.ClimbDetector
import com.nylio.sendcam.detect.Event
import com.nylio.sendcam.detect.PeopleFinder
import com.nylio.sendcam.detect.Person
import com.nylio.sendcam.detect.Result
import com.nylio.sendcam.detect.Shot
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** The clip that was just saved. */
data class Saved(val clipId: Long, val kind: Kind, val rescued: Boolean = false)

data class RecordState(
    val people: List<Person> = emptyList(),
    val climber: Person? = null, // which of them
    val ready: Boolean = false, // the climber stands in front of the wall
    val filming: Boolean = false, // a climb was detected and is being written
    val byHand: Boolean = false,
    val filmingSinceMs: Long = 0,
    val saved: Saved? = null,
    val rescuing: Boolean = false, // the last minutes are being saved
    val widest: Float = 1f, // smallest and largest zoom of this phone
    val closest: Float = 1f,
    @StringRes val error: Int? = null,
)

/** Connects camera, pose model, detector and library. Lives as long as the record screen. */
class RecordController(
    private val context: Context,
    private val sessionId: Long,
    private val createFinder: () -> PeopleFinder = { BodyFinder(context) },
) {
    private val library = Library.get(context)
    private val quality = library.quality.value
    private val recorder = Recorder(context, ::onPicture, library.rewindMinutes.value, quality, library.phoneMic.value) { message -> _state.update { it.copy(error = message) } }
    private val _state = MutableStateFlow(RecordState())
    val state: StateFlow<RecordState> = _state
    private val cues = Cues(context)
    private var released = false

    // Only touched on the analysis thread
    private var finder: PeopleFinder? = null
    private var detector: ClimbDetector? = ClimbDetector()
    private var ending: Climb? = null // over, still filming the seconds after it
    private var byHandSince = 0.0

    private class Seen(val t: Double, val people: List<Person>, val climber: Person?)
    private val looks = ArrayDeque<Seen>() // what was found, for as long as the climb and the seconds before it

    fun start(surface: Surface, zoom: Float) {
        library.filming.value = true
        _state.update { it.copy(error = null) }
        recorder.start(surface, zoom)
        _state.update { it.copy(widest = recorder.zoomRange.lower, closest = recorder.zoomRange.upper) }
    }

    /** Whether the screen shows what the camera sees. */
    fun showPicture(on: Boolean) = recorder.showPicture(on)

    fun setZoom(zoom: Float) {
        recorder.setZoom(zoom)
        recorder.analysisHandler.post {
            // The ground is somewhere else in the picture now, so it is learned again
            if (!_state.value.filming && detector != null) {
                detector = ClimbDetector()
                _state.update { it.copy(ready = false) }
            }
        }
    }

    /** The app is left or the screen closes: save what was filmed and free the camera. */
    fun pause() {
        if (released) return
        val done = java.util.concurrent.CountDownLatch(1)
        recorder.analysisHandler.post {
            val d = detector
            when {
                _state.value.byHand -> save(null)
                ending != null -> save(ending)
                d?.climb != null -> { d.stop(); if (d.climb != null) save(d.nextClimb()) else discard() }
            }
            ending = null
            detector = ClimbDetector()
            _state.update { it.copy(filming = false, byHand = false, ready = false, people = emptyList(), climber = null) }
            done.countDown()
        }
        done.await(2, java.util.concurrent.TimeUnit.SECONDS)
        recorder.stop()
        library.filming.value = false
        library.copyLater()
    }

    fun release() {
        pause()
        released = true
        recorder.analysisHandler.post { finder?.close(); finder = null }
        recorder.release()
        cues.release()
    }

    private fun play(cue: Cue) {
        if (library.sounds.value) recorder.hideSound(cues.play(cue))
    }

    /** How much of the last minutes can be saved. Null if the phone is too full to keep them. */
    fun rewindMs(): Long? = recorder.rewind?.lengthMs()

    /** Freezes the last minutes while the user decides. */
    fun holdRewind(on: Boolean) { recorder.rewind?.hold(on) }

    /** Saves the last minutes, for a climb that was not filmed. Filming goes on meanwhile. */
    fun rescue(kind: Kind) {
        val rewind = recorder.rewind ?: return
        if (_state.value.rescuing) return
        _state.update { it.copy(rescuing = true) }
        val parts = rewind.last() // now, before more is filmed
        background.launch {
            val takenAt = parts.firstOrNull()?.wallMs ?: System.currentTimeMillis()
            val rec = runCatching { rewind.saveTo(File(library.folder, "rescued_${System.currentTimeMillis()}.mp4"), parts) }.getOrNull()
            if (rec == null) {
                _state.update { it.copy(rescuing = false, error = R.string.error_rescue) }
                return@launch
            }
            val length = (rec.endUs - rec.startUs) / 1000
            runCatching { makeThumb(rec.file, length / 2) }
            val id = library.addClip(sessionId, rec.file, takenAt, length, 0, length, kind, unsure = true)
            _state.update { it.copy(rescuing = false, saved = Saved(id, kind, rescued = true)) }
        }
    }

    /** The guess was wrong. */
    fun correct(kind: Kind) {
        val saved = _state.value.saved ?: return
        library.setKind(listOf(saved.clipId), kind)
        _state.update { it.copy(saved = saved.copy(kind = kind)) }
    }

    fun startByHand() = recorder.analysisHandler.post {
        if (_state.value.filming) return@post
        byHandSince = System.nanoTime() / 1e9
        beginFile(System.nanoTime() / 1000 - 1_000_000)
        _state.update { it.copy(byHand = true, filming = true, filmingSinceMs = System.currentTimeMillis(), saved = null) }
    }

    fun stopByHand() = recorder.analysisHandler.post {
        if (!_state.value.byHand) return@post
        save(null)
        detector = ClimbDetector()
    }

    private fun onPicture(shot: Shot) {
        val d = detector ?: return
        val t = shot.t
        val people = try {
            (finder ?: createFinder().also { finder = it }).find(shot, d.climb != null, d.climber) ?: return
        } catch (e: Throwable) { // also a phone on which the models do not run
            Log.e("RecordController", "pose", e)
            _state.update { it.copy(error = R.string.error_detection) }
            detector = null
            return
        }
        val event = d.step(t, people)
        _state.update { it.copy(people = people, climber = d.climber) }
        looks += Seen(t, people, d.climber)
        val byHand = _state.value.byHand
        val since = if (byHand) byHandSince else (ending ?: d.climb)?.start ?: t
        while (looks.first().t < since - KEPT_BEFORE || looks.size > MOST_LOOKS) looks.removeFirst()
        if (byHand) { // only to know who the climber is
            if (event == Event.END) d.nextClimb()
            return
        }

        when (event) {
            Event.START -> {
                ending?.let(::save)
                ending = null
                beginFile(((d.climb!!.start - SPARE_BEFORE) * 1e6).toLong())
                _state.update { it.copy(filming = true, filmingSinceMs = System.currentTimeMillis()) }
                play(Cue.START)
            }
            Event.END -> ending = d.nextClimb()
            Event.CANCEL -> if (ending == null) {
                discard()
                _state.update { it.copy(filming = false) }
            }
            null -> Unit
        }
        _state.update { it.copy(ready = d.ready) }
        ending?.let {
            if (t >= maxOf(it.end + library.habits.after, library.habits.trim(it).second) + SPARE_AFTER) {
                save(it, sound = true)
                ending = null
            }
        }
    }

    private fun beginFile(fromUs: Long) {
        recorder.startClip(File(library.folder, "climb_${System.currentTimeMillis()}.mp4"), fromUs)
    }

    private fun discard() = recorder.finishClip { it?.file?.delete() }

    /** climb is null when it was filmed by hand. */
    private fun save(climb: Climb?, sound: Boolean = false) {
        _state.update { it.copy(filming = false, byHand = false) }
        val seen = looks.toList()
        val trim = climb?.let(library.habits::trim)
        recorder.finishClip { rec ->
            if (rec == null) return@finishClip
            val length = (rec.endUs - rec.startUs) / 1000
            fun inFile(t: Double) = ((t * 1e6 - rec.startUs) / 1000).toLong().coerceIn(0, length)
            val kind = if (climb?.result == Result.SEND) Kind.SEND else Kind.ATTEMPT
            val from = trim?.let { inFile(it.first) } ?: 0
            val to = maxOf(trim?.let { inFile(it.second) } ?: length, from + 500).coerceAtMost(length)
            val picture = climb?.let { inFile(if (it.topAt.isNaN()) it.end - 0.5 else minOf(it.topAt + 0.5, it.end)) } ?: (length / 2)
            val takenAt = System.currentTimeMillis() - (System.nanoTime() / 1000 - rec.startUs) / 1000
            val begin = rec.startUs / 1e6
            val inClip = seen.filter { it.t >= begin }
            fun ms(look: Seen) = ((look.t - begin) * 1000).toLong()
            background.launch {
                if (sound) play(if (kind == Kind.SEND) Cue.SEND else Cue.ATTEMPT)
                runCatching { makeThumb(rec.file, picture) }
                val path = runCatching { follow(inClip.map { ms(it) to it.climber }, quality.sharpZoom, from..to) }.getOrNull()
                path?.runCatching { write(File(rec.file.parentFile, rec.file.nameWithoutExtension + ".path")) }
                val id = library.addClip(
                    sessionId, rec.file, takenAt, length, from, to,
                    kind, unsure = climb?.result == Result.LOST,
                    cropCenter = climb?.let { cropCenterFor(it.topY.toFloat(), it.groundY.toFloat()) } ?: 0.5f,
                    follows = path != null && library.follows.value,
                )
                if (climb != null) {
                    library.remember(id, decision(climb, begin, from, to), inClip.map { Look(ms(it), it.people) })
                }
                _state.update { it.copy(saved = Saved(id, kind)) }
            }
        }
    }

    private companion object {
        const val SPARE_BEFORE = 6.0 // seconds kept in the file before it, in case the start was found late
        const val SPARE_AFTER = 1.5 // seconds kept after what is shown
        const val KEPT_BEFORE = 8.0 // seconds of movements kept before a climb
        const val MOST_LOOKS = 9000 // 15 minutes
        /** Outlives the screen, so that the last clip is saved when the app is left. */
        val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
