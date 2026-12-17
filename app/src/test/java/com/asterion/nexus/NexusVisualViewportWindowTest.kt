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

    @Test fun zeroBudgetOrUnmeasuredViewportNeverDecode() {
        assertNull(NexusVisualViewportWindow.at(8000, 6000, 0, 720, 24, 24, 20_000))
        assertNull(NexusVisualViewportWindow.at(8000, 6000, 1080, 720, 24, 24, 0))
        assertThrows(IllegalArgumentException::class.java) {
            NexusVisualViewportWindow(1880, 8, 320, 256).requireInside(1921, 513)
        }
    }
}
