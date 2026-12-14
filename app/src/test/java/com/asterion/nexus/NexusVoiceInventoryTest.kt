package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusVoiceInventoryTest {
    @Test fun exactIdAndLanguageReachLaterPagesWithoutDroppingPhones() {
        val phones=(1..80).map{NexusVoiceInventory.Phone(if(it%2==0)"ja" else "en",it,"s$it")}
        val later=NexusVoiceInventory.page(phones,"",3)
        assertEquals(80,later.total)
        assertEquals(73,later.rows.first().id)
        assertEquals(80,later.rows.last().id)
        assertEquals(listOf(76),NexusVoiceInventory.page(phones,"ja 76",0).rows.map{it.id})
        assertTrue(NexusVoiceInventory.page(phones,"en 76",0).rows.isEmpty())
    }
}
