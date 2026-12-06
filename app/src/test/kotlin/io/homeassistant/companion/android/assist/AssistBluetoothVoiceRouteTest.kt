package io.homeassistant.companion.android.assist

import android.content.Intent
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.common.util.BluetoothVoiceRoute
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class AssistBluetoothVoiceRouteTest {

    @After
    fun tearDown() {
        BluetoothVoiceRoute.disarm()
    }

    @Test
    fun `Given Assist opened by a Bluetooth headset when updating the route then it is armed`() {
        Intent(Intent.ACTION_VOICE_COMMAND).updateBluetoothVoiceRoute()

        assertTrue(BluetoothVoiceRoute.armed)
    }

    @Test
    fun `Given an armed route when Assist is opened another way then it is disarmed`() {
        Intent(Intent.ACTION_VOICE_COMMAND).updateBluetoothVoiceRoute()

        Intent(Intent.ACTION_ASSIST).updateBluetoothVoiceRoute()

        assertFalse(BluetoothVoiceRoute.armed)
    }
}
