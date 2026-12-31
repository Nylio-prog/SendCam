package com.nylio.sendcam

import com.nylio.sendcam.camera.Cue
import com.nylio.sendcam.camera.Patch
import com.nylio.sendcam.camera.samples
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataOutputStream
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** The sounds of the app, and how they are kept out of the videos. */
class CuesTest {
    @Test fun soundsAreShortSoftAndWithoutClicks() {
        for (cue in Cue.entries) {
            val s = cue.samples()
            val lead = s.takeWhile { it.toInt() == 0 }.size
            assertEquals("silence for earbuds that wake up", 250f, lead / 48f, 2f)
            assertTrue("${cue.name} lasts ${(s.size - lead) / 48} ms", (s.size - lead) / 48 < 320)
            assertTrue("soft", s.maxOf { abs(it.toInt()) } in 3000..10_000)
            assertTrue("ends in silence", abs(s.last().toInt()) < 20)
            wav(File("build/sounds/${cue.name.lowercase()}.wav").apply { parentFile!!.mkdirs() }, s)
        }
    }

    private fun wav(file: File, s: ShortArray) = DataOutputStream(file.outputStream().buffered()).use { o ->
        fun int(v: Int) = o.writeInt(Integer.reverseBytes(v))
        fun short(v: Int) = o.writeShort(java.lang.Short.reverseBytes(v.toShort()).toInt())
        o.writeBytes("RIFF"); int(36 + s.size * 2); o.writeBytes("WAVEfmt "); int(16); short(1); short(1); int(48_000); int(96_000); short(2); short(16)
        o.writeBytes("data"); int(s.size * 2); s.forEach { short(it.toInt()) }
    }

    private fun Patch.run(sound: ShortArray, hideAt: Int = -1, ms: Int = 0): ShortArray {
        val out = ShortArray(sound.size)
        for (from in sound.indices step 1024) {
            val n = minOf(1024, sound.size - from)
            if (hideAt in from until from + 1024) hide(ms)
            val pcm = ByteArray(2048)
            for (i in 0 until n) { pcm[2 * i] = sound[from + i].toByte(); pcm[2 * i + 1] = (sound[from + i].toInt() shr 8).toByte() }
            process(pcm, 2 * n)
            for (i in 0 until n) out[from + i] = ((pcm[2 * i].toInt() and 255) or (pcm[2 * i + 1].toInt() shl 8)).toShort()
        }
        return out
    }

    @Test fun microphoneIsNotChangedOtherwise() {
        val sound = ShortArray(48_000) { (30_000 * sin(it / 9.0)).toInt().toShort() }
        assertArrayEquals(sound, Patch().run(sound))
    }

    @Test fun appSoundStaysOutOfTheVideo() {
        val beep = Cue.SEND.samples().drop(12_000)
        // A quiet hum. The sound of the app comes 60 ms after it was asked for, much louder.
        val hum = ShortArray(3 * 48_000) { (500 * sin(2 * PI * 100 * it / 48_000)).toInt().toShort() }
        val at = 48_128
        val heard = ShortArray(hum.size) { i -> (hum[i] + (beep.getOrNull(i - at - 2880) ?: 0)).toShort() }
        assertTrue(heard.maxOf { it.toInt() } > 5000)
        val kept = Patch().run(heard, at, 310 + 250)
        assertTrue("loudest: ${kept.maxOf { it.toInt() }}", kept.maxOf { abs(it.toInt()) } <= 520)
        assertTrue("no hole", kept.toList().subList(at, at + 24_000).chunked(960).all { part -> part.maxOf { abs(it.toInt()) } > 250 })
        assertTrue("no click", kept.toList().zipWithNext { a, b -> abs(a - b) }.max() < 30)
        assertArrayEquals("unchanged again", heard.copyOfRange(at + 28_000, heard.size), kept.copyOfRange(at + 28_000, kept.size))
    }

    @Test fun soundRightAfterTheStartAndTwiceIsNoProblem() {
        val hum = ShortArray(96_000) { 100 }
        assertArrayEquals(hum, Patch().run(hum, 0, 500))
        assertArrayEquals(hum, Patch().apply { run(hum, 10_000, 500) }.run(hum, 1000, 1500))
    }
}
