package com.nylio.sendcam.camera

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val RATE = 48_000
private const val LEAD_MS = 250 // silence first: wireless earbuds swallow the beginning of a sound
private const val NOTE_MS = 110
private const val VOLUME = .22f

/** Short, soft sounds, so that the climber knows from the wall what the app does. Each is one or two notes, in Hz. */
enum class Cue(vararg val notes: Double) {
    START(880.0),
    SEND(880.0, 1318.5), // up
    ATTEMPT(880.0, 659.3), // down
}

val Cue.lengthMs get() = notes.size * NOTE_MS + 90 // the last note fades out longer

/** The silence, then the notes. */
fun Cue.samples(): ShortArray {
    val lead = LEAD_MS * RATE / 1000
    val out = ShortArray(lead + lengthMs * RATE / 1000)
    for (i in lead until out.size) {
        val t = (i - lead).toDouble() / RATE
        var v = 0.0
        notes.forEachIndexed { n, hz ->
            val since = t - n * NOTE_MS / 1000.0
            if (since > 0) v += sin(2 * PI * hz * since) * min(1.0, since / .008) * exp(-since / .05) // no click at the beginning
        }
        val end = min(1.0, (out.size - 1 - i) / (.02 * RATE))
        out[i] = (v * end * VOLUME * Short.MAX_VALUE).toInt().toShort()
    }
    return out
}

/**
 * Plays the sounds where music plays: in the earbuds, or else on the phone. It does not ask for the audio focus, so music goes on.
 */
class Cues(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val tracks = mutableMapOf<Cue, AudioTrack>()
    private var released = false

    private val inEars get() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in EARS }

    /** Returns for how long the microphone hears it, in ms: 0 in earbuds. */
    @Synchronized fun play(cue: Cue): Int = runCatching {
        if (released) return 0
        val track = tracks.getOrPut(cue) { track(cue.samples()) }
        if (track.playState != AudioTrack.PLAYSTATE_STOPPED) track.stop()
        track.reloadStaticData()
        val ears = inEars
        if (!ears) track.setPlaybackHeadPosition(LEAD_MS * RATE / 1000)
        track.play()
        if (ears) 0 else cue.lengthMs + ECHO_MS
    }.onFailure { Log.w("Cues", "$cue", it) }.getOrDefault(0)

    private fun track(samples: ShortArray) = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(samples.size * 2).build()
        .apply { write(samples, 0, samples.size) }

    @Synchronized fun release() {
        released = true
        tracks.values.forEach { it.release() }
        tracks.clear()
    }

    private companion object {
        const val ECHO_MS = 250 // the phone plays it a little late, and the room echoes
        val EARS = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
        )
    }
}

/**
 * Keeps the app's own sounds out of the video. While one plays, the sound of the moment before is repeated backwards,
 * softly blended at both ends, which goes unnoticed in the noise of a gym.
 */
class Patch(private val rate: Int = RATE) {
    @Volatile private var wanted = 0
    private val past = ShortArray(rate) // the last second, going round
    private var written = 0L
    private var fill = ShortArray(0)
    private var at = 0

    /** From any thread: hide the next ms. */
    fun hide(ms: Int) { wanted = ms }

    /** Changes the sound in place: 16 bits, low byte first. */
    fun process(pcm: ByteArray, bytes: Int) {
        wanted.takeIf { it > 0 }?.let { ms ->
            wanted = 0
            val have = min(written, (rate - 1).toLong()).toInt()
            if (have > rate / 10) {
                // Back through the last moments, and forth again if they are too short
                fill = ShortArray(min(ms, 2000) * rate / 1000) { i -> past[((written - 1 - (i % (2 * have)).let { if (it < have) it else 2 * have - 1 - it }) % rate).toInt()] }
                at = 0
            }
        }
        val soft = rate / 50
        for (i in 0 until bytes / 2) {
            var v = (pcm[2 * i].toInt() and 255) or (pcm[2 * i + 1].toInt() shl 8)
            if (at < fill.size) {
                val part = min(1f, min(at + 1, fill.size - at).toFloat() / soft)
                v = (fill[at++] * part + v * (1 - part)).roundToInt()
                pcm[2 * i] = v.toByte()
                pcm[2 * i + 1] = (v shr 8).toByte()
            }
            past[(written++ % rate).toInt()] = v.toShort()
        }
    }
}
