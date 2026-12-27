package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceAutoJoinsTest {
    @Test fun capacityCutsDoNotInsertOwnerLinePauses(){
        val original="Words  remain continuous.\n次の段落です。🌱"
        val fragments=listOf("Words","remain continuous.","次の","段落です。","🌱")
        val plan=requireNotNull(NexusVoiceAutoJoins.plan(original,fragments))
        assertEquals(listOf(false,true,false,true,true),plan.continued)
        assertEquals(listOf(0L,0L,7200L,0L,0L),fragments.indices.map{plan.pause(it,7200)})
        assertEquals(plan,NexusVoiceAutoJoins.plan(original,fragments))
        assertNull(NexusVoiceAutoJoins.plan("One\nTwo",listOf("One","Two")))
    }
    @Test fun refusesChangedOmittedOrMergedOwnerLines(){
        for(fragments in listOf(listOf("One","word"),listOf("One"),listOf("One Two"),listOf("One","  Two"))){
            assertTrue(runCatching{NexusVoiceAutoJoins.plan("One\nTwo",fragments)}.isFailure)
        }
        assertTrue(runCatching{NexusVoiceAutoJoins.plan("🌱",listOf("\uD83C","\uDF31"))}.isFailure)
    }
}
