package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVisualViewportWindowTest {
    @Test fun viewAtOddEdgeKeepsTheLastActualPixel() {
        val window = checkNotNull(NexusVisualViewportWindow.at(1921, 513, 320, 256, 2000, 514, 100_000))
        assertEquals(NexusVisualViewportWindow(1601, 257, 320, 256), window)
        assertEquals(1921, window.left + window.width)
        assertEquals(513, window.top + window.height)
        assertTrue(window.pixels > 8_192)
    }

    @Test fun residentBudgetNarrowsTheWindowWithoutExtendingOrResampling() {
        val window = checkNotNull(NexusVisualViewportWindow.at(8000, 6000, 1080, 1440, 4012, 3150, 20_000))
        assertTrue(window.width < 1024 && window.height < 1024)
        assertTrue(window.pixels <= 20_000)
        assertEquals(4012, window.left + window.width / 2)
        assertEquals(3150, window.top + window.height / 2)
    }

    @Test fun panningATallOriginalRetainsTheSameOneToOneWindow() {
        val window = checkNotNull(NexusVisualViewportWindow.at(72, 5113, 320, 256, 36, 3800, 100_000))
        assertEquals(0, window.left)
        assertEquals(window, window.panBy(72, 5113, 128, 0))
        val moved = window.panBy(72, 5113, 0, 128)
        assertEquals(NexusVisualViewportWindow(0, window.top + 128, 72, 256), moved)
        assertEquals(window.pixels, moved.pixels)
        val bottom = moved.panBy(72, 5113, Int.MIN_VALUE, Int.MAX_VALUE)
        assertEquals(NexusVisualViewportWindow(0, 5113 - 256, 72, 256), bottom)
        assertEquals(bottom, bottom.panBy(72, 5113, 0, 1))
        val top = bottom.panBy(72, 5113, 0, Int.MIN_VALUE)
        assertEquals(NexusVisualViewportWindow(0, 0, 72, 256), top)
        assertEquals(top, top.panBy(72, 5113, 0, -1))
    }

    @Test fun zeroBudgetOrUnmeasuredViewportNeverDecode() {
        assertNull(NexusVisualViewportWindow.at(8000, 6000, 0, 720, 24, 24, 20_000))
        assertNull(NexusVisualViewportWindow.at(8000, 6000, 1080, 720, 24, 24, 0))
        assertThrows(IllegalArgumentException::class.java) {
            NexusVisualViewportWindow(1880, 8, 320, 256).requireInside(1921, 513)
        }
    }
}
