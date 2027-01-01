package com.nylio.sendcam.data

import com.nylio.sendcam.detect.Climb
import com.nylio.sendcam.detect.Person
import com.nylio.sendcam.detect.Result
import java.io.File
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** What the app decided about a climb it filmed by itself. Times are ms from the beginning of the file, as it was filmed. */
data class Decision(val startMs: Long, val endMs: Long, val letGoMs: Long?, val topMs: Long?, val result: Result, val fromMs: Long, val toMs: Long)

/** How the user wanted that climb: trimmed by hand, cut or saved for Instagram. */
data class Choice(val made: Decision, val fromMs: Long, val toMs: Long, val isSend: Boolean)

/** How clips are trimmed, in seconds. */
data class Habits(
    val before: Double = 1.5, // before the climb
    val after: Double = 1.5, // after the climber is back on the ground
    val afterTop: Double = 1.0, // after a send leaves the top hold. Below 0: while still holding it
) {
    /** The part of a climb to show, in the detector's time. */
    fun trim(climb: Climb): Pair<Double, Double> = climb.start - before to when {
        climb.result != Result.SEND || climb.topAt.isNaN() -> climb.end + after
        climb.letGo.isNaN() -> min(climb.topAt + AFTER_TOP, climb.end + after) // not seen leaving the top
        else -> maxOf(climb.letGo + afterTop, climb.topAt + 0.5).let {
            // Who drops from the top is shown landing, unless clips are to end before the climber lets go
            if (it > climb.letGo && climb.end - climb.letGo < DROP) maxOf(it, climb.end + 0.5) else it
        }
    }

    companion object {
        private const val AFTER_TOP = 4.0
        private const val DROP = 1.5 // seconds to the ground: longer is climbing down
        private const val ENOUGH = 5 // choices before a habit changes
        private const val MOVED = 100 // ms: less is no choice of the user
        const val LAST = 20 // only these many choices count, so that it follows a new taste

        /**
         * Learned from the user's choices, newest first. Measured from what the climber did, not from the app's own trim.
         * Only the ends the user moved count: the others repeat what the app did, and would keep a wrong habit alive. Nor does a
         * trim from the beginning of the file: then the start was found too late.
         */
        fun learn(choices: List<Choice>): Habits {
            fun habit(usual: Double, least: Double, most: Double, ms: List<Long>): Double {
                val last = ms.take(LAST).sorted()
                if (last.size < ENOUGH) return usual
                return ((last[(last.size - 1) / 2] + last[last.size / 2]) / 2000.0).coerceIn(least, most)
            }
            val usual = Habits()
            val from = choices.filter { abs(it.fromMs - it.made.fromMs) > MOVED && it.fromMs > MOVED }
            val to = choices.filter { abs(it.toMs - it.made.toMs) > MOVED }
            return Habits(
                habit(usual.before, 0.0, 3.0, from.map { it.made.startMs - it.fromMs }),
                habit(usual.after, 0.0, 5.0, to.filter { !it.isSend && it.made.result == Result.ATTEMPT }.map { it.toMs - it.made.endMs }),
                habit(usual.afterTop, -5.0, 5.0, to.filter { it.isSend && it.made.letGoMs != null }.map { it.toMs - it.made.letGoMs!! }),
            )
        }
    }
}

/** One look at the picture: when, in ms from the beginning of the file, and who was found. */
class Look(val ms: Long, val people: List<Person>)

/** The landmarks the detector uses: shoulders, wrists, hips, ankles, heels and toes. */
private val USED = listOf(11, 12, 15, 16, 23, 24, 27, 28, 29, 30, 31, 32)

/** One line per person: ms, then x and y of the landmarks in 1/10000 of the picture. Only ms when nobody was found. */
fun writeMoves(file: File, looks: List<Look>) {
    file.parentFile?.mkdirs()
    GZIPOutputStream(file.outputStream()).bufferedWriter().use { out ->
        for (look in looks) for (p in look.people.ifEmpty { listOf(null) }) {
            out.write("${look.ms}")
            if (p != null) for (i in USED) out.write(",${(p.points[i].x * 10_000).roundToInt()},${(p.points[i].y * 10_000).roundToInt()}")
            out.write("\n")
        }
    }
}

/** What the app decided, with the times counted from the beginning of the file, which began at this time. */
fun decision(climb: Climb, startOfFile: Double, fromMs: Long, toMs: Long): Decision {
    fun ms(t: Double) = ((t - startOfFile) * 1000).roundToLong()
    return Decision(
        ms(climb.start), ms(climb.end), climb.letGo.takeIf { !it.isNaN() }?.let(::ms), climb.topAt.takeIf { !it.isNaN() }?.let(::ms),
        climb.result ?: Result.LOST, fromMs, toMs,
    )
}
