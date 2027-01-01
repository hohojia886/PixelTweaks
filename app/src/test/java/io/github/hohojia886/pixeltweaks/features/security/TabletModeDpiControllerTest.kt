package io.github.hohojia886.pixeltweaks.features.security

import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TabletModeDpiControllerTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        TabletModeDpiController.resetForTest()
        context = ApplicationProvider.getApplicationContext()
        Settings.Secure.putString(context.contentResolver, "display_density_forced", null)
    }

    @After
    fun tearDown() {
        TabletModeDpiController.resetForTest()
    }

    @Suppress("unused")
    private class FakeWindowManagerWithOverloads {
        var setArgs: Triple<Int, Int, Int>? = null
        var clearArgs: Pair<Int, Int>? = null

        fun setForcedDisplayDensityForUser(displayId: Int, density: String) {
            throw AssertionError("Wrong overload invoked")
        }

        fun setForcedDisplayDensityForUser(displayId: Int, density: Int, userId: Int) {
            setArgs = Triple(displayId, density, userId)
        }

        fun clearForcedDisplayDensityForUser(displayId: Int) {
            throw AssertionError("Wrong overload invoked")
        }

        fun clearForcedDisplayDensityForUser(displayId: Int, userId: Int) {
            clearArgs = Pair(displayId, userId)
        }
    }

    @Suppress("unused")
    private class ThrowingWindowManager {
        fun setForcedDisplayDensityForUser(displayId: Int, density: Int, userId: Int) {
            throw RuntimeException("binder failure")
        }

        fun clearForcedDisplayDensityForUser(displayId: Int, userId: Int) {
            throw RuntimeException("binder failure")
        }
    }

    @Test
    fun testDecideDensityActionTruthTable() {
        assertEquals(true, TabletModeDpiController.decideDensityAction(isFullSync = false, requested = true, applied = true))
        assertEquals(false, TabletModeDpiController.decideDensityAction(isFullSync = false, requested = false, applied = false))

        assertEquals(true, TabletModeDpiController.decideDensityAction(isFullSync = true, requested = true, applied = null))
        assertEquals(true, TabletModeDpiController.decideDensityAction(isFullSync = true, requested = true, applied = false))
        assertNull(TabletModeDpiController.decideDensityAction(isFullSync = true, requested = true, applied = true))
        assertEquals(false, TabletModeDpiController.decideDensityAction(isFullSync = true, requested = false, applied = true))
        assertNull(TabletModeDpiController.decideDensityAction(isFullSync = true, requested = false, applied = null))
        assertNull(TabletModeDpiController.decideDensityAction(isFullSync = true, requested = false, applied = false))
    }

    @Test
    fun testIWindowManagerMatchesExactIntOverloads() {
        val fakeWm = FakeWindowManagerWithOverloads()
        TabletModeDpiController.windowManagerProviderForTest = { fakeWm }

        TabletModeDpiController.applyIfNeeded(context, isFullSync = false, requested = true)
        assertEquals(true, TabletModeDpiController.appliedTabletMode)
        assertEquals(0, fakeWm.setArgs?.first)
        assertTrue((fakeWm.setArgs?.second ?: 0) >= 120)
        assertEquals(-2, fakeWm.setArgs?.third)

        TabletModeDpiController.applyIfNeeded(context, isFullSync = false, requested = false)
        assertEquals(false, TabletModeDpiController.appliedTabletMode)
        assertEquals(Pair(0, -2), fakeWm.clearArgs)
    }

    @Test
    fun testIWindowManagerFailureFallsBackToSettingsSecure() {
        TabletModeDpiController.windowManagerProviderForTest = { ThrowingWindowManager() }

        TabletModeDpiController.applyIfNeeded(context, isFullSync = false, requested = true)
        assertEquals(true, TabletModeDpiController.appliedTabletMode)
        val stored = Settings.Secure.getInt(context.contentResolver, "display_density_forced", -1)
        assertTrue(stored >= 120)

        TabletModeDpiController.applyIfNeeded(context, isFullSync = false, requested = false)
        assertFalse(TabletModeDpiController.appliedTabletMode ?: true)
        assertNull(Settings.Secure.getString(context.contentResolver, "display_density_forced"))
    }
}
