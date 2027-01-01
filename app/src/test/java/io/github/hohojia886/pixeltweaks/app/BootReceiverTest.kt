package io.github.hohojia886.pixeltweaks.app

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.UserManager
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BootReceiverTest {

    private lateinit var baseContext: Context

    @Before
    fun setup() {
        SettingsRepository.resetForTest()
        XposedServiceHolder.resetForTest()
        baseContext = ApplicationProvider.getApplicationContext()

        val deContext = baseContext.createDeviceProtectedStorageContext()
        baseContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }
        deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }
    }

    @Test
    fun testLockedBootCompletedAndUnlockBootCompletedWorkSafelyEndToEnd() {
        val um = baseContext.getSystemService(UserManager::class.java)!!
        val deContext = baseContext.createDeviceProtectedStorageContext()

        // Seed transient flags to true in DE & CE prior to reboot simulation.
        shadowOf(um).setUserUnlocked(true)
        deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) {
            putBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, true)
            putBoolean(PreferenceKeys.ALLOW_DOWNGRADE, true)
            putBoolean(PreferenceKeys.BYPASS_SIGNATURE, true)
            putLong(PreferenceKeys.PREFS_REVISION, 100L)
        }
        baseContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) {
            putBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, true)
            putBoolean(PreferenceKeys.ALLOW_DOWNGRADE, true)
            putBoolean(PreferenceKeys.BYPASS_SIGNATURE, true)
            putLong(PreferenceKeys.PREFS_REVISION, 100L)
        }

        // Reboot into locked Direct Boot state where CE access crashes.
        shadowOf(um).setUserUnlocked(false)
        val directBootContext = object : ContextWrapper(baseContext) {
            override fun getApplicationContext(): Context = this
            override fun createDeviceProtectedStorageContext(): Context = deContext
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                if (!um.isUserUnlocked) {
                    throw IllegalStateException("CE storage locked")
                }
                return super.getSharedPreferences(name, mode)
            }
        }

        val receiver = BootReceiver()
        receiver.onReceive(directBootContext, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))

        val dePrefs = deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        assertFalse(dePrefs.getBoolean(PreferenceKeys.ALLOW_DOWNGRADE, true))
        assertFalse(dePrefs.getBoolean(PreferenceKeys.BYPASS_SIGNATURE, true))

        // Unlock device and deliver ACTION_BOOT_COMPLETED.
        shadowOf(um).setUserUnlocked(true)
        receiver.onReceive(directBootContext, Intent(Intent.ACTION_BOOT_COMPLETED))

        val cePrefs = baseContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        assertFalse(cePrefs.getBoolean(PreferenceKeys.ALLOW_DOWNGRADE, true))
        assertFalse(cePrefs.getBoolean(PreferenceKeys.BYPASS_SIGNATURE, true))
        assertTrue(cePrefs.getBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, false))
    }

    @Test
    fun testDelayedBootCompletedInSameBootPreservesActiveBypassAndNextBootResetsIt() {
        val deContext = baseContext.createDeviceProtectedStorageContext()
        val dePrefs = deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)
        android.provider.Settings.Global.putInt(baseContext.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 7)

        val receiver = BootReceiver()
        receiver.onReceive(baseContext, Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED))

        // User activates allow_downgrade after unlocking in boot 7.
        val repo = SettingsRepository.getInstance(baseContext)
        repo.savePreference(PreferenceKeys.ALLOW_DOWNGRADE, true)
        assertTrue(dePrefs.getBoolean(PreferenceKeys.ALLOW_DOWNGRADE, false))

        // Delayed ACTION_BOOT_COMPLETED for boot 7 must NOT clear active bypass.
        receiver.onReceive(baseContext, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(dePrefs.getBoolean(PreferenceKeys.ALLOW_DOWNGRADE, false))

        // Next boot (boot_count = 8) resets transient bypasses cleanly.
        android.provider.Settings.Global.putInt(baseContext.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 8)
        receiver.onReceive(baseContext, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertFalse(dePrefs.getBoolean(PreferenceKeys.ALLOW_DOWNGRADE, true))
    }
}
