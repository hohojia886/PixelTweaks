package io.github.hohojia886.pixeltweaks.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.libxposed.service.XposedService
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsRepositoryTest {

    private lateinit var context: Context
    private lateinit var repository: SettingsRepository

    @Before
    fun setup() {
        SettingsRepository.resetForTest()
        XposedServiceHolder.resetForTest()

        context = ApplicationProvider.getApplicationContext()
        val deContext = context.createDeviceProtectedStorageContext()
        context.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }
        deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }

        repository = SettingsRepository.getInstance(context)
    }

    @Test
    fun testGetInstanceReturnsProcessSingleton() {
        assertSame(repository, SettingsRepository.getInstance(context))
    }

    @Test
    fun testLoadInitialStateDefaults() {
        val state = repository.loadInitialState()

        assertTrue(state.networkTraffic)
        assertFalse(state.statusbarBatteryPercent)
        assertFalse(state.cameraEnergyRing)
        assertEquals(0f, state.ringRadiusOffset)
        assertEquals(2.0f, state.ringStrokeWidth)
    }

    @Test
    fun testSavePreferenceUpdatesCeDeAndBumpsRevision() {
        val revBefore = repository.currentRevision()
        repository.savePreference(PreferenceKeys.ENABLE_CAMERA_ENERGY_RING, true)
        repository.savePreference(PreferenceKeys.RING_RADIUS_OFFSET, 1.5f)
        val revAfter = repository.currentRevision()

        val state = repository.loadInitialState()
        assertTrue(state.cameraEnergyRing)
        assertEquals(1.5f, state.ringRadiusOffset)
        assertTrue(revAfter > revBefore)
    }

    @Test
    fun testXposedServiceBindPushesDePreferencesAndRevisionToRemotePreferences() {
        val fakeRemote: SharedPreferences = context.getSharedPreferences("remote_sink", Context.MODE_PRIVATE)
        fakeRemote.edit(commit = true) { clear() }

        val mockService = mock(XposedService::class.java)
        whenever(mockService.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(fakeRemote)

        repository.savePreference(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT, true)
        XposedServiceHolder.notifyServiceBoundForTest(mockService)

        assertTrue(fakeRemote.getBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT, false))
        assertTrue(fakeRemote.getLong(PreferenceKeys.PREFS_REVISION, 0L) > 0L)
    }
}
