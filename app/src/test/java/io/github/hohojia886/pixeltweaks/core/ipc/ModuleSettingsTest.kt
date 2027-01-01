package io.github.hohojia886.pixeltweaks.core.ipc

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.app.RemotePrefProvider
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.libxposed.api.XposedModule
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.whenever
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModuleSettingsTest {

    private lateinit var context: Context
    private lateinit var remotePrefs: SharedPreferences
    private lateinit var module: XposedModule

    @Before
    fun setUp() {
        ModuleSettings.resetForTest()
        context = ApplicationProvider.getApplicationContext()
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
            .edit(commit = true) { clear() }

        remotePrefs = context.getSharedPreferences("fake_remote_prefs", Context.MODE_PRIVATE)
        remotePrefs.edit(commit = true) { clear() }

        module = mock(XposedModule::class.java)
        whenever(module.getRemotePreferences(IpcContract.PREF_NAME)).thenReturn(remotePrefs)
    }

    @Test
    fun testEmptyRemotePrefsFallsBackToDefaultsWithoutBlockingDeReconciliation() {
        Robolectric.setupContentProvider(RemotePrefProvider::class.java, IpcContract.PROVIDER_AUTHORITY)

        val dePrefs = context.createDeviceProtectedStorageContext()
            .getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        dePrefs.edit(commit = true) {
            putBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT, true)
            putLong(PreferenceKeys.PREFS_REVISION, 5L)
        }

        ModuleSettings.initialize(module)
        assertFalse(ModuleSettings.contains(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT))
        assertFalse(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT))

        var notified = false
        ModuleSettings.observe(setOf(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT)) { event ->
            assertTrue(event.isFullSync)
            notified = true
        }

        ModuleSettings.reconcileWithDeviceProtectedStorage(context)

        assertTrue(notified)
        assertTrue(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT))
    }

    @Test
    fun testDeReconciliationOverwritesStaleRemotePrefsUsingRevision() {
        Robolectric.setupContentProvider(RemotePrefProvider::class.java, IpcContract.PROVIDER_AUTHORITY)

        // Simulate stale RemotePreferences left behind after switching frameworks
        remotePrefs.edit(commit = true) {
            putBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, true)
            putBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT, false)
            putLong(PreferenceKeys.PREFS_REVISION, 10L)
        }

        val dePrefs = context.createDeviceProtectedStorageContext()
            .getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        dePrefs.edit(commit = true) {
            putBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, false)
            putBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT, true)
            putLong(PreferenceKeys.PREFS_REVISION, 25L)
        }

        ModuleSettings.initialize(module)
        assertTrue(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC))
        assertFalse(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT))

        ModuleSettings.reconcileWithDeviceProtectedStorage(context)

        assertFalse(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC))
        assertTrue(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT))
    }

    @Test
    fun testRemotePreferencesChangeListenerDeliversLiveUpdates() {
        ModuleSettings.initialize(module)

        var observedEnabled = false
        ModuleSettings.observe(setOf(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT)) { event ->
            assertFalse(event.isFullSync)
            observedEnabled = ModuleSettings.getBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT)
        }

        remotePrefs.edit(commit = true) {
            putBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT, true)
        }

        assertTrue(observedEnabled)
        assertTrue(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_STATUSBAR_BATTERY_PERCENT))
    }

    @Test
    fun testBroadcastSyncAndSingleUpdateDistinguishFullSync() {
        var eventCount = 0
        var lastFullSync = false
        ModuleSettings.observe(setOf(PreferenceKeys.ENABLE_CLEAR_ALL)) { event ->
            eventCount++
            lastFullSync = event.isFullSync
        }

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
                putExtra(PreferenceKeys.ENABLE_CLEAR_ALL, false)
                putExtra(PreferenceKeys.PREFS_REVISION, 100L)
            }
        )
        assertEquals(1, eventCount)
        assertTrue(lastFullSync)
        assertFalse(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_CLEAR_ALL))

        // Identical full sync is deduplicated
        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
                putExtra(PreferenceKeys.ENABLE_CLEAR_ALL, false)
            }
        )
        assertEquals(1, eventCount)

        // Single user toggle arrives with isFullSync = false
        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_CLEAR_ALL)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
            }
        )
        assertEquals(2, eventCount)
        assertFalse(lastFullSync)
        assertTrue(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_CLEAR_ALL))
    }

    @Test
    fun testDeReconciliationOverwritesEqualRevisionAndTracksReconciledFlag() {
        Robolectric.setupContentProvider(RemotePrefProvider::class.java, IpcContract.PROVIDER_AUTHORITY)

        remotePrefs.edit(commit = true) {
            putBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, true)
            putLong(PreferenceKeys.PREFS_REVISION, 25L)
        }
        val dePrefs = context.createDeviceProtectedStorageContext()
            .getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        dePrefs.edit(commit = true) {
            putBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, false)
            putLong(PreferenceKeys.PREFS_REVISION, 25L)
        }

        ModuleSettings.initialize(module)
        assertFalse(ModuleSettings.isDeReconciled)
        assertTrue(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC))

        assertTrue(ModuleSettings.reconcileWithDeviceProtectedStorage(context))
        assertTrue(ModuleSettings.isDeReconciled)
        assertFalse(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC))

        ModuleSettings.resetForTest()
        assertFalse(ModuleSettings.isDeReconciled)
    }

    @Test
    fun testStaleRevisionBroadcastsAreIgnoredWhileEqualAndZeroRevisionsApply() {
        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
                putExtra(PreferenceKeys.ENABLE_CLEAR_ALL, false)
                putExtra(PreferenceKeys.PREFS_REVISION, 200L)
            }
        )
        assertFalse(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_CLEAR_ALL))

        // Older non-zero revision full sync and single update must both be ignored
        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTINGS_SYNC).apply {
                putExtra(PreferenceKeys.ENABLE_CLEAR_ALL, true)
                putExtra(PreferenceKeys.PREFS_REVISION, 150L)
            }
        )
        assertFalse(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_CLEAR_ALL))

        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_CLEAR_ALL)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
                putExtra(PreferenceKeys.PREFS_REVISION, 150L)
            }
        )
        assertFalse(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_CLEAR_ALL))

        // Equal revision applies normally
        ModuleSettings.applyBroadcast(
            Intent(IpcContract.ACTION_SETTING_CHANGED).apply {
                putExtra(PreferenceKeys.EXTRA_KEY, PreferenceKeys.ENABLE_CLEAR_ALL)
                putExtra(PreferenceKeys.EXTRA_VALUE, true)
                putExtra(PreferenceKeys.PREFS_REVISION, 200L)
            }
        )
        assertTrue(ModuleSettings.getBoolean(PreferenceKeys.ENABLE_CLEAR_ALL))
    }
}
