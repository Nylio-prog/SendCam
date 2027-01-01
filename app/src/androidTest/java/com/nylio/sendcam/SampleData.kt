package com.nylio.sendcam

import com.nylio.sendcam.data.Kind
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.nylio.sendcam.data.Library
import com.nylio.sendcam.data.makeThumb
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/** Fills the library with the pushed recordings, to look at the screens. Clear the app's data afterwards. */
@RunWith(AndroidJUnit4::class)
class SampleData {
    @Test fun fill() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val library = Library.get(context)
        val videos = File(context.filesDir, "replay").listFiles { f -> f.extension == "mp4" }.orEmpty().sorted()
        check(videos.size >= 6) { "push the recordings first" }
        fun at(day: LocalDate, hour: Int) = day.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        // name, first and last second shown, send
        val clips = listOf(
            Triple("125406", 5_000L to 96_000L, true), Triple("131713", 14_000L to 32_000L, true), Triple("130957", 6_000L to 39_000L, true),
            Triple("124911", 4_000L to 10_000L, false), Triple("124911", 46_000L to 52_000L, false), Triple("130009", 26_000L to 33_000L, false),
            Triple("131222", 6_000L to 17_000L, false), Triple("131222", 25_000L to 37_000L, false), Triple("131601", 5_000L to 23_000L, false), Triple("130310", 5_000L to 11_000L, false),
        )
        val dates = listOf(LocalDate.of(2026, 12, 30) to 10, LocalDate.of(2026, 12, 27) to 5, LocalDate.of(2026, 11, 21) to 7)
        for ((date, n) in dates) {
            val session = library.newSession(at(date, 12))
            clips.takeLast(n).plus(clips.take(if (n < 10) 1 else 0)).forEachIndexed { i, (name, cut, send) ->
                val source = videos.first { it.nameWithoutExtension == name }
                val file = source.copyTo(File(library.folder, "sample_${session}_$i.mp4"), true)
                makeThumb(file, cut.second - 3000)
                val length = android.media.MediaMetadataRetriever().run { setDataSource(file.path); extractMetadata(9)!!.toLong() }
                library.addClip(session, file, at(date, 12) + i * 240_000, length, cut.first, cut.second.coerceAtMost(length), if (send) Kind.SEND else Kind.ATTEMPT, unsure = name == "130310", cropCenter = .45f)
            }
        }
    }
}
