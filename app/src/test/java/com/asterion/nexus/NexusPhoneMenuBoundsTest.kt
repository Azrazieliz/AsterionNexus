package com.asterion.nexus

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.*
import org.junit.Test

/** Coordinate geometry only; these fixtures are not observed Android gestures. */
class NexusPhoneMenuBoundsTest {
    @Test fun nonzeroInsetsCannotExtendTheActualPopupWindow() {
        val window=IntSize(360,420)
        val frame=NexusMenuFrame(IntRect(24,48,400,800),8)
        val menu=IntSize(280,300)
        for(direction in LayoutDirection.entries) {
            for(anchor in listOf(IntRect(330,390,378,438),IntRect(40,64,88,112))) {
                val at=frame.calculatePosition(anchor,window,direction,menu)
                assertTrue(at.x>=32 && at.y>=56)
                assertTrue(at.x+menu.width<=window.width)
                assertTrue(at.y+menu.height<=window.height)
            }
        }
    }
    @Test fun portraitAndKeyboardWindowsKeepBothEndsOfAFittingMenuVisible() {
        for(window in listOf(IntSize(360,760),IntSize(412,892),IntSize(360,312))) {
            val frame=NexusMenuFrame(IntRect(0,24,window.width,window.height-24),8)
            val menu=IntSize(minOf(280,frame.availableWidth),minOf(240,frame.availableHeight))
            val anchor=IntRect(window.width-56,window.height-80,window.width-8,window.height-32)
            val at=frame.calculatePosition(anchor,window,LayoutDirection.Ltr,menu)
            assertTrue(at.x>=8 && at.y>=32)
            assertTrue(at.x+menu.width<=window.width-8)
            assertTrue(at.y+menu.height<=window.height-32)
        }
    }
    @Test fun mainMenuHasExactlyTheFourOwnerRequestedDestinations() {
        assertEquals(listOf("Gallery","Automation","Astra","Download"),NexusLibraryNavigationMenu.choices.map(NexusLibraryNavigationMenu::label))
        assertEquals(listOf("Gallery","Automation","Astra","Download"),NexusLibraryNavigationMenu.choices)
        for(contextual in listOf("Home","Folders","Series","Library:DeviceFolders","Collections","EpisodeAssembly","CloudConnect"))
            assertFalse(contextual in NexusLibraryNavigationMenu.choices)
    }
}
