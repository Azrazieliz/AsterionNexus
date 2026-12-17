package com.asterion.nexus

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusMenuFrameTest {
    @Test fun libraryDockPositionsBothRowsAboveTheTriggerWhenTheyFit() {
        val frame = NexusMenuFrame(IntRect(0, 27, 360, 750), 8)
        val popup = IntSize(280, 112) // Home and Library, plus two 8dp pads
        val anchor = IntRect(10, 685, 58, 733)
        assertEquals(IntOffset(10, 565),
            frame.calculatePosition(anchor, IntSize(360, 750), LayoutDirection.Ltr, popup))
    }

    @Test fun shortSplitWindowAndImeUseOneSafeScrollableArea() {
        val frame = NexusMenuFrame(IntRect(32, 24, 305, 224), 8)
        assertEquals(257, frame.availableWidth)
        assertEquals(184, frame.availableHeight)
        val popup = IntSize(frame.availableWidth, frame.availableHeight)
        for (rtl in LayoutDirection.values()) {
            for (trigger in listOf(IntRect(245, 28, 293, 76), IntRect(40, 170, 88, 218))) {
                val p = frame.calculatePosition(trigger, IntSize(305, 224), rtl, popup)
                assertEquals(IntOffset(40, 32), p)
            }
        }
    }

    @Test fun eitherEdgeCanOpenAndResizingNeverLeavesTheMenuOutsideTheFrame() {
        val visible = IntRect(24, 36, 640, 320)
        val frame = NexusMenuFrame(visible, 8)
        // The visible frame and the anchor use host-window coordinates.
        val window = IntSize(640, 320)
        val upper = IntRect(576, 48, 624, 96)
        assertEquals(IntOffset(344, 104),
            frame.calculatePosition(upper, window, LayoutDirection.Rtl, IntSize(280, 160)))
        val narrowedWindow = IntSize(616, 284)
        assertEquals(IntOffset(336, 104),
            frame.calculatePosition(upper, narrowedWindow, LayoutDirection.Rtl, IntSize(280, 160)))
        for (x in listOf(0, 32, 118, 275, 590, 760)) {
            for (y in listOf(0, 90, 160, 240, 450)) {
                val anchor = IntRect(x, y, x + 48, y + 48)
                for (direction in LayoutDirection.values()) {
                    val p = frame.calculatePosition(anchor, window, direction, IntSize(280, 212))
                    assertTrue(p.x >= 32 && p.x + 280 <= 632)
                    assertTrue(p.y >= 44 && p.y + 212 <= 312)
                }
            }
        }
    }
}
