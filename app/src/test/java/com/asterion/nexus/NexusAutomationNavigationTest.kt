package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAutomationNavigationTest {
    @Test fun exactLocalViewsAndNoCrossSystemEdge() {
        val views=listOf("Activity","Review","Tiers","Laboratory")
        assertEquals(views,NexusAutomationNavigation.sections)
        for((i,view) in views.withIndex()){
            assertEquals(views.getOrNull(i+1),NexusAutomationNavigation.adjacent(view,1))
            assertEquals(views.getOrNull(i-1),NexusAutomationNavigation.adjacent(view,-1))
            assertEquals("Organising",NexusNavigationFrame.destination(view))
            assertEquals(view,NexusNavigationFrame.visibleChoice(view))
            val saved=NexusNavigationFrame(view,"All","",true,"owner",false)
            assertEquals(saved,NexusNavigationFrame.decode(saved.encode()))
            assertEquals(saved,NexusNavigationFrame.decode(saved.copy(query="stale Gallery query",search=true).encode()))
        }
        assertNull(NexusAutomationNavigation.adjacent("Gallery",1))
    }

    @Test fun restoredLegacyDashboardNeverBecomesAFifthEverydayView() {
        val expected=mapOf("Review:files" to "Review","Preference suggestions" to "Review",
            "Preferences" to "Tiers","Autonomy" to "Activity","In action" to "Activity",
            "Intelligence" to "Activity","Organize" to "Activity","Taxonomy" to "Activity","Core:Automation" to "Activity","Core:Dashboard" to "Activity")
        for((legacy,root) in expected){
            val frame=NexusNavigationFrame(legacy,"All","stale",true,"owner",true)
            assertEquals(root,NexusNavigationFrame.activeSection(legacy))
            assertEquals(frame.copy(section=root,query="",search=false),NexusNavigationFrame.decode(frame.encode()))
        }
        // Specialist routes are not erased by presentation migration.
        assertEquals("Core:Tags",NexusNavigationFrame.activeSection("Core:Tags"))
        assertEquals("Core:ReviewQueue",NexusNavigationFrame.activeSection("Core:ReviewQueue"))
        assertEquals("Organising",NexusNavigationFrame.destination("EpisodeAssembly"))
        assertEquals("Organising",NexusNavigationFrame.destination("Review:details"))
        assertNull(NexusNavigationFrame.visibleChoice("Review:details"))
    }

    @Test fun onlyAReleasedUnconsumedHorizontalDragSelectsAnAdjacentView() {
        val swipe=NexusAutomationNavigation.Swipe(64f,500L)
        assertEquals(0,swipe.observe(-90f,12f,100L,false,false,false))
        assertEquals(1,swipe.observe(-90f,12f,150L,false,false,true))
        val back=NexusAutomationNavigation.Swipe(64f,500L)
        assertEquals(-1,back.observe(100f,0f,150L,false,false,true))
        assertEquals(0,NexusAutomationNavigation.Swipe(64f,500L).observe(48f,1f,90L,false,false,true))
    }

    @Test fun localMediaDragMultitouchHoldAndVerticalExcursionOwnTheirMotion() {
        for((consumed,multiple,elapsed) in listOf(Triple(true,false,80L),Triple(false,true,80L),Triple(false,false,505L))){
            val swipe=NexusAutomationNavigation.Swipe(64f,500L)
            assertEquals(0,swipe.observe(-40f,0f,elapsed,consumed,multiple,false))
            assertEquals(0,swipe.observe(-200f,0f,elapsed+5,false,false,true))
        }
        val vertical=NexusAutomationNavigation.Swipe(64f,500L)
        assertEquals(0,vertical.observe(-10f,120f,80L,false,false,false))
        assertEquals(0,vertical.observe(-160f,5f,150L,false,false,true))
        val cancelled=NexusAutomationNavigation.Swipe(64f,500L)
        cancelled.cancel()
        assertEquals(0,cancelled.observe(-120f,0f,100L,false,false,true))
    }
}
