package com.comfort.app.ui.music

import com.comfort.app.theme.SheetDragController
import com.comfort.app.theme.shouldDismissSheet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSheetsTest {

    private val density = 3f // typical xxhdpi/xxxhdpi phone

    @Test
    fun zeroOrNegativeOffsetNeverDismisses() {
        assertFalse(shouldDismissSheet(offsetPx = 0f, velocityPxPerSec = 5000f, sheetHeightPx = 1500f, density = density))
        assertFalse(shouldDismissSheet(offsetPx = -10f, velocityPxPerSec = 5000f, sheetHeightPx = 1500f, density = density))
    }

    @Test
    fun pullingPastUnifiedDistanceThresholdDismissesTallAndShortSheets() {
        // Tall sheet (500dp = 1500px): threshold is 136dp = 408px
        assertFalse(shouldDismissSheet(offsetPx = 390f, velocityPxPerSec = 0f, sheetHeightPx = 1500f, density = density))
        assertTrue(shouldDismissSheet(offsetPx = 415f, velocityPxPerSec = 0f, sheetHeightPx = 1500f, density = density))

        // Short sheet (200dp = 600px): threshold is 38% = 228px
        assertFalse(shouldDismissSheet(offsetPx = 215f, velocityPxPerSec = 0f, sheetHeightPx = 600f, density = density))
        assertTrue(shouldDismissSheet(offsetPx = 235f, velocityPxPerSec = 0f, sheetHeightPx = 600f, density = density))
    }

    @Test
    fun firmDownwardFlingDismissesOnlyPastMinTravelAndVelocity() {
        // Below old Music speed (800dp/s = 2400px/s) or under 56dp (168px): springs back
        assertFalse(shouldDismissSheet(offsetPx = 180f, velocityPxPerSec = 2400f, sheetHeightPx = 1500f, density = density))
        assertFalse(shouldDismissSheet(offsetPx = 120f, velocityPxPerSec = 3900f, sheetHeightPx = 1500f, density = density))

        // Deliberate downward flick (1200dp/s = 3600px/s) past 56dp (168px): dismisses
        assertTrue(shouldDismissSheet(offsetPx = 180f, velocityPxPerSec = 3600f, sheetHeightPx = 1500f, density = density))
    }

    @Test
    fun upwardFlickCancelsDismissalEvenPastDistanceThreshold() {
        // Pulled past 136dp, then user changed mind and flicked back up (-500dp/s = -1500px/s)
        assertFalse(shouldDismissSheet(offsetPx = 500f, velocityPxPerSec = -1500f, sheetHeightPx = 1500f, density = density))
    }

    @Test
    fun sheetDragControllerTracksSynchronouslySnapAndClampsAtZero() {
        val controller = SheetDragController()
        controller.dragBy(45f)
        controller.dragBy(30f)
        assertEquals(75f, controller.offset, 1e-4f)
        controller.snapTo(20f)
        assertEquals(20f, controller.offset, 1e-4f)
        controller.dragBy(-120f)
        assertEquals(0f, controller.offset, 1e-4f)
        assertFalse(controller.dismissing)
    }
}
