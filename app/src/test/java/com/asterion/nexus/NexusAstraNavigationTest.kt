package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAstraNavigationTest {
    @Test fun creativeRosterIsExactAndIdentificationRemainsAutomation(){
        assertEquals(listOf("E01","E02","E03","E04","E05","E06","E07","E09"),NexusAstraNavigation.creative)
        for(route in listOf("Astra:E08","Astra:K07")){
            assertEquals("Activity",NexusNavigationFrame.activeSection(route))
            assertEquals("Organising",NexusNavigationFrame.destination(route))
            assertNull(NexusNavigationFrame.visibleChoice(route))
        }
        assertFalse("K07" in NexusAstraNavigation.knowledge)
    }
    @Test fun executableSwipesAreLocalAndNeverOpenALegacyChooser(){
        for(old in listOf("Astra:Art","Astra:Sound","Astra:Foundry","Astra:Writer")){
            assertEquals("Astra:Executables",NexusNavigationFrame.activeSection(old))
        }
        val root=NexusNavigationFrame("Astra:E01","All","",true,"",false)
        val next=NexusNavigationFrame.explicitRoute(root,"Astra:E06",null)
        assertEquals("Astra:E06",next.section)
        assertTrue(NexusNavigationFrame.localTabSwitch(root.section,next.section))
        assertEquals("E06",NexusNavigationFrame.visibleChoice(next.section))
    }
}
