package com.nylio.sendcam.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder

/** Sizes are those of the camera, which lies on its side. mbPerMinute leaves some room, as the encoder does not hit its rate exactly. sharpZoom: how far a post can zoom in. */
enum class Quality(val title: String, val width: Int, val height: Int, val bitRate: Int, val mbPerMinute: Int, val sharpZoom: Float) {
    FullHd("Full HD", 1920, 1080, 15_000_000, 128, 1f),
    Uhd("4K", 3840, 2160, 45_000_000, 384, 1.25f);

    companion object {
        fun of(name: String?) = entries.find { it.name == name } ?: FullHd
    }
}

fun backCamera(manager: CameraManager): String = manager.cameraIdList.first {
    manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
}

/** Can the back camera deliver this size 30 times a second, and can the phone encode it? */
fun canFilm(context: Context, quality: Quality): Boolean = quality == Quality.FullHd || runCatching {
    val manager = context.getSystemService(CameraManager::class.java)
    val sizes = manager.getCameraCharacteristics(backCamera(manager))[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]!!
    val size = sizes.getOutputSizes(MediaRecorder::class.java).first { it.width == quality.width && it.height == quality.height }
    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_HEVC, quality.width, quality.height)
    sizes.getOutputMinFrameDuration(MediaRecorder::class.java, size) <= 1_000_000_000L / 29 &&
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
            codec.isEncoder && codec.isHardwareAccelerated && codec.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, true) } &&
                codec.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC).let {
                    it.isFormatSupported(format) && it.videoCapabilities.areSizeAndRateSupported(quality.width, quality.height, 30.0) &&
                        quality.bitRate in it.videoCapabilities.bitrateRange
                }
        }
}.getOrDefault(false)
