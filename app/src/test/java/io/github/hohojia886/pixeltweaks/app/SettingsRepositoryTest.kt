package io.github.hohojia886.pixeltweaks.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.UserManager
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
import org.robolectric.Shadows.shadowOf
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
        val um = context.getSystemService(UserManager::class.java)
        if (um != null) {
            shadowOf(um).setUserUnlocked(true)
        }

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

    @Test
    fun testDirectBootLockedStateAvoidsCeStorageAndReconcilesAfterUnlock() {
        SettingsRepository.resetForTest()
        val deContext = context.createDeviceProtectedStorageContext()
        deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }
        context.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }

        val um = context.getSystemService(UserManager::class.java)!!
        shadowOf(um).setUserUnlocked(false)

        val lockedCeGuardContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun createDeviceProtectedStorageContext(): Context = deContext

            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                if (!um.isUserUnlocked) {
                    throw IllegalStateException(
                        "SharedPreferences in credential encrypted storage are not available until after user (id 0) is unlocked"
                    )
                }
                return super.getSharedPreferences(name, mode)
            }
        }

        // Constructing and mutating during Direct Boot must succeed without accessing CE storage.
        val lockedRepo = SettingsRepository.getInstance(lockedCeGuardContext)
        lockedRepo.savePreference(PreferenceKeys.ENABLE_HIDE_VPN_ICON, true)
        lockedRepo.resetTransientSecurityOnBoot()
        assertTrue(
            deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
                .getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, false)
        )

        // Simulate user unlock: reconciling must populate CE storage from DE seamlessly.
        shadowOf(um).setUserUnlocked(true)
        lockedRepo.reconcileCeStorageIfUnlocked()

        val cePrefs = context.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        assertTrue(cePrefs.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, false))
        assertTrue(cePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L) > 0L)
    }

    @Test
    fun testDirectBootProvisionalSeedPreservesPreExistingCeSettingsAfterUnlock() {
        SettingsRepository.resetForTest()
        val deContext = context.createDeviceProtectedStorageContext()
        val dePrefs = deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        val cePrefs = context.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        dePrefs.edit(commit = true) { clear() }
        cePrefs.edit(commit = true) {
            clear()
            putBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, false)
            putBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, true)
            putLong(PreferenceKeys.PREFS_REVISION, 500L)
        }

        val um = context.getSystemService(UserManager::class.java)!!
        shadowOf(um).setUserUnlocked(false)
        val lockedCeGuardContext = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun createDeviceProtectedStorageContext(): Context = deContext
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                if (!um.isUserUnlocked) {
                    throw IllegalStateException("CE storage locked")
                }
                return super.getSharedPreferences(name, mode)
            }
        }

        val lockedRepo = SettingsRepository.getInstance(lockedCeGuardContext)
        assertTrue(dePrefs.getBoolean(SettingsRepository.DE_PROVISIONAL_SEED_KEY, false))
        lockedRepo.resetTransientSecurityOnBoot()
        val provisionalRev = dePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L)

        shadowOf(um).setUserUnlocked(true)
        lockedRepo.reconcileCeStorageIfUnlocked()

        assertFalse(dePrefs.getBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, true))
        assertTrue(dePrefs.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, false))
        assertFalse(dePrefs.contains(SettingsRepository.DE_PROVISIONAL_SEED_KEY))
        assertFalse(cePrefs.getBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, true))
        assertTrue(cePrefs.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, false))
        assertTrue(dePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L) > provisionalRev)
        assertEquals(
            dePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L),
            cePrefs.getLong(PreferenceKeys.PREFS_REVISION, 0L),
        )
    }

    @Test
    fun testSteadyStateReconcileCopiesNewerCeValuesToDe() {
        SettingsRepository.resetForTest()
        val deContext = context.createDeviceProtectedStorageContext()
        val dePrefs = deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        val cePrefs = context.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        dePrefs.edit(commit = true) {
            clear()
            putBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, true)
            putBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, false)
            putLong(PreferenceKeys.PREFS_REVISION, 100L)
        }
        cePrefs.edit(commit = true) {
            clear()
            putBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, true)
            putBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, true)
            putLong(PreferenceKeys.PREFS_REVISION, 200L)
        }

        val repo = SettingsRepository.getInstance(context)
        assertTrue(dePrefs.getBoolean(PreferenceKeys.ENABLE_HIDE_VPN_ICON, false))
        assertEquals(200L, repo.currentRevision())
    }
}
