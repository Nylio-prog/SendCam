package com.nylio.sendcam

import android.app.Application
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import com.nylio.sendcam.camera.phoneMicrophone
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.util.ReflectionHelpers

/** With *Phone microphone* on, earbuds never give the sound of a video. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MicrophoneTest {
    @Test fun thePhonesOwnIsFoundBehindEarbuds() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val audio = shadowOf(context.getSystemService(AudioManager::class.java))
        val earbuds = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET).map(::device)
        // Robolectric only knows the types of outputs, so this one gets Android's own number for the microphone
        val own = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        ReflectionHelpers.setField(ReflectionHelpers.getField<Any>(own, "mPort"), "mType", 0x80000004.toInt())
        audio.setInputDevices(earbuds + own)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_MIC, phoneMicrophone(context)?.type)
        audio.setInputDevices(emptyList())
        assertEquals(null, phoneMicrophone(context))
    }

    private fun device(type: Int) = AudioDeviceInfoBuilder.newBuilder().setType(type).build()
}
