package io.homeassistant.companion.android.common.util

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit4Rule
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [34]) // Build.VERSION_CODES.UPSIDE_DOWN_CAKE
class BluetoothVoiceRouteTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherJUnit4Rule()

    private val sco = mockk<AudioDeviceInfo> {
        every { type } returns AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        every { productName } returns "watch"
        every { address } returns WATCH_ADDRESS
    }
    private var communicationDevice: AudioDeviceInfo? = null
    private val audioManager = mockk<AudioManager>(relaxed = true) {
        every { availableCommunicationDevices } returns listOf(sco)
        every { communicationDevice } answers { this@BluetoothVoiceRouteTest.communicationDevice }
        every { setCommunicationDevice(sco) } answers {
            this@BluetoothVoiceRouteTest.communicationDevice = sco
            true
        }
    }
    private val device = mockk<BluetoothDevice> { every { address } returns WATCH_ADDRESS }
    private val otherDevice = mockk<BluetoothDevice> { every { address } returns "00:00:00:00:00:02" }
    private var audioConnected = false
    private var voiceRecognitionAccepted = true
    private val headset = mockk<BluetoothHeadset>(relaxed = true) {
        every { connectedDevices } returns listOf(otherDevice, device)
        every { startVoiceRecognition(device) } answers { voiceRecognitionAccepted }
        every { isAudioConnected(device) } answers { audioConnected }
    }
    private val listener = slot<BluetoothProfile.ServiceListener>()

    /** Whether the profile connects at once; false: the test calls [connectProfile], like a real device. */
    private var connectImmediately = true
    private val adapter = mockk<BluetoothAdapter> {
        every { getProfileProxy(any(), capture(listener), BluetoothProfile.HEADSET) } answers {
            if (connectImmediately) connectProfile()
            true
        }
        every { closeProfileProxy(BluetoothProfile.HEADSET, any()) } just Runs
    }
    private lateinit var context: Context

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        val bluetoothManager = mockk<BluetoothManager> { every { this@mockk.adapter } returns this@BluetoothVoiceRouteTest.adapter }
        context = mockk {
            every { applicationContext } answers { this@mockk }
            every { getSystemService(AudioManager::class.java) } returns audioManager
            every { getSystemService(BluetoothManager::class.java) } returns bluetoothManager
            every { checkPermission(any(), any(), any()) } answers { app.checkPermission(firstArg(), secondArg(), thirdArg()) }
        }
    }

    @After
    fun tearDown() {
        BluetoothVoiceRoute.disarm()
    }

    private fun connectProfile() {
        listener.captured.onServiceConnected(BluetoothProfile.HEADSET, headset)
    }

    private fun idleMainLooper(duration: kotlin.time.Duration) {
        shadowOf(Looper.getMainLooper()).idleFor(duration.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    }

    @Test
    fun `Given not armed when acquiring then the session stays on the phone`() = runTest {
        BluetoothVoiceRoute.acquire(context)
        BluetoothVoiceRoute.awaitReady()

        assertFalse(BluetoothVoiceRoute.active)
        verify(exactly = 0) { headset.startVoiceRecognition(any()) }
    }

    @Test
    fun `Given armed when the headset link comes up then the device is selected only afterwards and records from it`() = runTest(mainDispatcherRule.testDispatcher) {
        BluetoothVoiceRoute.arm()
        BluetoothVoiceRoute.acquire(context)

        verify { headset.startVoiceRecognition(device) }
        verify(exactly = 0) { audioManager.setCommunicationDevice(any()) }

        val waiting = launch { BluetoothVoiceRoute.awaitReady() }
        advanceTimeBy(500.milliseconds)
        verify(exactly = 0) { audioManager.setCommunicationDevice(any()) }

        audioConnected = true
        advanceUntilIdle()

        assertTrue(waiting.isCompleted)
        verify { audioManager.setCommunicationDevice(sco) }
        assertTrue(BluetoothVoiceRoute.routed)
    }

    @Test
    fun `Given the headset refuses the voice session when waiting then the phone is used`() = runTest(mainDispatcherRule.testDispatcher) {
        voiceRecognitionAccepted = false
        BluetoothVoiceRoute.arm()
        BluetoothVoiceRoute.acquire(context)

        BluetoothVoiceRoute.awaitReady()

        assertFalse(BluetoothVoiceRoute.active)
        assertFalse(BluetoothVoiceRoute.routed)
        verify(exactly = 0) { audioManager.setCommunicationDevice(any()) }
    }

    @Test
    fun `Given a session still recording when an old reply finishes then the session is kept`() = runTest {
        BluetoothVoiceRoute.arm()
        BluetoothVoiceRoute.acquire(context)

        BluetoothVoiceRoute.replyFinished()
        idleMainLooper(5.seconds)

        assertTrue(BluetoothVoiceRoute.active)
    }

    @Test
    fun `Given recording stopped when the reply finishes then the session is released`() = runTest {
        BluetoothVoiceRoute.arm()
        BluetoothVoiceRoute.acquire(context)

        BluetoothVoiceRoute.captureStopped()
        idleMainLooper(0.seconds)
        BluetoothVoiceRoute.replyFinished()
        idleMainLooper(1.seconds)

        assertFalse(BluetoothVoiceRoute.active)
        verify { headset.stopVoiceRecognition(device) }
        assertTrue(BluetoothVoiceRoute.armed)
    }

    @Test
    fun `Given a pending release when a new session starts then the new session answers the headset again`() = runTest {
        BluetoothVoiceRoute.arm()
        BluetoothVoiceRoute.acquire(context)
        BluetoothVoiceRoute.captureStopped()
        idleMainLooper(0.seconds)

        BluetoothVoiceRoute.acquire(context)
        idleMainLooper(20.seconds)

        assertTrue(BluetoothVoiceRoute.active)
        verify(exactly = 2) { headset.startVoiceRecognition(device) }
    }

    @Test
    fun `Given a routed session when disarming then it is released`() = runTest {
        BluetoothVoiceRoute.arm()
        BluetoothVoiceRoute.acquire(context)

        BluetoothVoiceRoute.disarm()

        assertFalse(BluetoothVoiceRoute.active)
        assertFalse(BluetoothVoiceRoute.armed)
        verify { headset.stopVoiceRecognition(device) }
    }

    @Test
    fun `Given the profile connects later when the link comes up then the session is routed`() = runTest(mainDispatcherRule.testDispatcher) {
        connectImmediately = false
        BluetoothVoiceRoute.arm()
        BluetoothVoiceRoute.acquire(context)
        val waiting = launch { BluetoothVoiceRoute.awaitReady() }
        advanceTimeBy(300.milliseconds)

        connectProfile()
        audioConnected = true
        advanceUntilIdle()

        assertTrue(waiting.isCompleted)
        assertTrue(BluetoothVoiceRoute.routed)
    }

    @Test
    fun `Given the headset link never comes up when waiting then the phone is used without forcing a call link`() = runTest(mainDispatcherRule.testDispatcher) {
        BluetoothVoiceRoute.arm()
        BluetoothVoiceRoute.acquire(context)

        BluetoothVoiceRoute.awaitReady()

        assertFalse(BluetoothVoiceRoute.active)
        assertFalse(BluetoothVoiceRoute.routed)
        verify(exactly = 0) { audioManager.setCommunicationDevice(any()) }
    }

    @Test
    fun `Given no Bluetooth permission when waiting then the phone is used`() = runTest(mainDispatcherRule.testDispatcher) {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        BluetoothVoiceRoute.arm()
        BluetoothVoiceRoute.acquire(context)

        BluetoothVoiceRoute.awaitReady()

        assertFalse(BluetoothVoiceRoute.active)
        verify(exactly = 0) { adapter.getProfileProxy(any(), any(), any()) }
    }

    @Test
    fun `Given a reply player waiting for the route when the headset refuses then it is told the phone is used`() = runTest(mainDispatcherRule.testDispatcher) {
        voiceRecognitionAccepted = false
        BluetoothVoiceRoute.arm()
        BluetoothVoiceRoute.acquire(context)
        val player = launch { BluetoothVoiceRoute.awaitDecision() }
        advanceTimeBy(1.seconds)
        assertFalse(player.isCompleted)

        BluetoothVoiceRoute.awaitReady()
        advanceUntilIdle()

        assertTrue(player.isCompleted)
        assertFalse(BluetoothVoiceRoute.routed)
    }

    @Test
    fun `Given a long reply when the fallback delay passes then the session is kept until the reply ends`() = runTest {
        BluetoothVoiceRoute.arm()
        BluetoothVoiceRoute.acquire(context)
        BluetoothVoiceRoute.captureStopped()
        idleMainLooper(0.seconds)

        BluetoothVoiceRoute.replyStarted()
        idleMainLooper(30.seconds)
        assertTrue(BluetoothVoiceRoute.active)

        BluetoothVoiceRoute.replyFinished()
        idleMainLooper(1.seconds)
        assertFalse(BluetoothVoiceRoute.active)
    }
}

private const val WATCH_ADDRESS = "00:00:00:00:00:01"
