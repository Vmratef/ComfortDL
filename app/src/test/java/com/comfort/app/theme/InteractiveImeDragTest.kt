package com.comfort.app.theme

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InteractiveImeDragTest {

    @Test
    fun shouldSettleImeOpen_closesOnDownwardFlingOrPastThreshold() {
        // Flung downward even near top -> closes
        assertFalse(shouldSettleImeOpen(currentBottomPx = 760f, hiddenBottomPx = 0, shownBottomPx = 800, velocityYPxPerSec = 600f))
        // Dragged down more than 35% slowly -> closes
        assertFalse(shouldSettleImeOpen(currentBottomPx = 500f, hiddenBottomPx = 0, shownBottomPx = 800, velocityYPxPerSec = 0f))
    }

    @Test
    fun shouldSettleImeOpen_keepsOpenOnUpwardFlingOrSmallDrag() {
        // Flung upward even near bottom -> re-opens
        assertTrue(shouldSettleImeOpen(currentBottomPx = 200f, hiddenBottomPx = 0, shownBottomPx = 800, velocityYPxPerSec = -600f))
        // Dragged down only 20% slowly -> springs back open
        assertTrue(shouldSettleImeOpen(currentBottomPx = 640f, hiddenBottomPx = 0, shownBottomPx = 800, velocityYPxPerSec = 0f))
    }
}
