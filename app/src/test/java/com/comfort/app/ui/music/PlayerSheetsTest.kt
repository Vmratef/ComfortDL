package com.comfort.app.ui.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerSheetsTest {

    private val density = 3f // typical xxhdpi/xxxhdpi phone

    @Test
    fun zeroOrNegativeOffsetNeverDismisses() {
        assertFalse(shouldDismissPlayerSheet(offsetPx = 0f, velocityPxPerSec = 4000f, sheetHeightPx = 1500f, density = density))
        assertFalse(shouldDismissPlayerSheet(offsetPx = -10f, velocityPxPerSec = 4000f, sheetHeightPx = 1500f, density = density))
    }

    @Test
    fun pullingPastDistanceThresholdDismissesTallAndShortSheets() {
        // Tall sheet (500dp = 1500px): threshold is 112dp = 336px
        assertFalse(shouldDismissPlayerSheet(offsetPx = 300f, velocityPxPerSec = 0f, sheetHeightPx = 1500f, density = density))
        assertTrue(shouldDismissPlayerSheet(offsetPx = 340f, velocityPxPerSec = 0f, sheetHeightPx = 1500f, density = density))

        // Short sheet (200dp = 600px): threshold is 32% = 192px (easier than 112dp)
        assertFalse(shouldDismissPlayerSheet(offsetPx = 180f, velocityPxPerSec = 0f, sheetHeightPx = 600f, density = density))
        assertTrue(shouldDismissPlayerSheet(offsetPx = 195f, velocityPxPerSec = 0f, sheetHeightPx = 600f, density = density))
    }

    @Test
    fun crispDownwardFlingDismissesPastMinTravel() {
        // Fast downward flick (800dp/s = 2400px/s) after 40dp (120px) dismisses smoothly
        assertTrue(shouldDismissPlayerSheet(offsetPx = 120f, velocityPxPerSec = 2400f, sheetHeightPx = 1500f, density = density))
        // Micro-twitch under 32dp (96px) does not dismiss accidentally
        assertFalse(shouldDismissPlayerSheet(offsetPx = 60f, velocityPxPerSec = 3000f, sheetHeightPx = 1500f, density = density))
    }

    @Test
    fun upwardFlickCancelsDismissalEvenPastDistanceThreshold() {
        // Pulled past 112dp, then user changed mind and flicked back up (-500dp/s = -1500px/s)
        assertFalse(shouldDismissPlayerSheet(offsetPx = 450f, velocityPxPerSec = -1500f, sheetHeightPx = 1500f, density = density))
    }

    @Test
    fun sheetDragControllerTracksSynchronouslyAndClampsAtZero() {
        val controller = SheetDragController()
        controller.dragBy(45f)
        controller.dragBy(30f)
        assertEquals(75f, controller.offset, 1e-4f)
        controller.dragBy(-120f)
        assertEquals(0f, controller.offset, 1e-4f)
        assertFalse(controller.dismissing)
    }
}
