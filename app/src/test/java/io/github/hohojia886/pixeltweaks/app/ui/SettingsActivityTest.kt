package io.github.hohojia886.pixeltweaks.app.ui

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import io.github.hohojia886.pixeltweaks.app.SettingsRepository
import io.github.hohojia886.pixeltweaks.app.XposedServiceHolder
import io.github.hohojia886.pixeltweaks.core.config.PreferenceKeys
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsActivityTest {

    @Before
    fun setup() {
        SettingsRepository.resetForTest()
        XposedServiceHolder.resetForTest()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val deContext = context.createDeviceProtectedStorageContext()
        context.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }
        deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE).edit(commit = true) { clear() }
    }

    @Test
    fun testSettingsActivityLaunchesAndInitsPreferences() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertNotNull(activity)
                val deContext = activity.createDeviceProtectedStorageContext()
                val prefs = deContext.getSharedPreferences(IpcContract.PREF_NAME, Context.MODE_PRIVATE)

                assertTrue(prefs.contains(PreferenceKeys.ENABLE_NETWORK_TRAFFIC))
                assertTrue(prefs.contains(PreferenceKeys.ENABLE_TABLET_MODE))
                assertTrue(prefs.contains(PreferenceKeys.PREFS_REVISION))
                assertTrue(prefs.getBoolean(PreferenceKeys.ENABLE_NETWORK_TRAFFIC, false))
                assertTrue(prefs.getBoolean(PreferenceKeys.ENABLE_EASY_UNLOCK, false))
            }
        }
    }
}
