package com.ailm.android.runtime

import org.junit.Assert.*
import org.junit.Test

class AutomationSceneryPathTest {
    @Test fun sceneryIsDistinctFromOriginalCharacterAndHasCanonicalPrefix(){
        val plan=AutomationPathPolicy.plan(emptyList(),scenery=true)
        assertNotNull(plan)
        assertEquals("Scenery",plan!!.filenamePrefix)
        assertEquals("",plan.primaryCharacter)
        assertEquals("",plan.primarySeries)
        assertNull(AutomationPathPolicy.plan(emptyList(),originalCharacter=true,scenery=true))
        assertNull(AutomationPathPolicy.plan(listOf(ResolvedCharacterPathInput(0,0.5,"A","SE1","Series")),scenery=true))
        assertNull(AutomationPathPolicy.plan(emptyList()))
    }
}
