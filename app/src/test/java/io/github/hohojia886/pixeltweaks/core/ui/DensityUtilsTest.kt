package io.github.hohojia886.pixeltweaks.core.ui

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DensityUtilsTest {

    @Test
    fun testCalculateTabletDpiForVariousResolutions() {
        assertEquals(288, DensityUtils.calculateTabletDpi(1080))
        assertEquals(384, DensityUtils.calculateTabletDpi(1440))
        assertEquals(358, DensityUtils.calculateTabletDpi(1344))
        assertEquals(192, DensityUtils.calculateTabletDpi(720))
        assertEquals(320, DensityUtils.calculateTabletDpi(0))
        assertEquals(320, DensityUtils.calculateTabletDpi(-1))
        assertEquals(DensityUtils.MIN_TABLET_DPI, DensityUtils.calculateTabletDpi(1))
        assertEquals(DensityUtils.MIN_TABLET_DPI, DensityUtils.calculateTabletDpi(10))
        assertEquals(DensityUtils.MIN_TABLET_DPI, DensityUtils.calculateTabletDpi(200))
        assertEquals(DensityUtils.MAX_TABLET_DPI, DensityUtils.calculateTabletDpi(4000))
    }

    @Test
    fun testResultingSmallestWidthIsAtLeast600Dp() {
        listOf(1080, 1440, 1344, 720, 1008).forEach { minPx ->
            val targetDpi = DensityUtils.calculateTabletDpi(minPx)
            val swDp = (minPx * 160.0) / targetDpi
            assertTrue(swDp >= 600.0)
        }
    }
}
