package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusImageSeedTiersTest {
    @Test fun directLargerBaseSelectionRequiresPhysicalResources(){
        val memory=3L shl 30
        for(profile in listOf("E01","E02")){
            val small=10_000_000_000L
            assertEquals("historic",NexusImageSeedTiers.select(profile,memory,small,small*256))
            val wide=31_000_000_000L
            assertEquals("wide",NexusImageSeedTiers.select(profile,memory,wide,wide*256))
            val deep=80_000_000_000L
            assertEquals("deep",NexusImageSeedTiers.select(profile,memory,deep,deep*256))
            val frontier=240_000_000_000L
            assertEquals("frontier",NexusImageSeedTiers.select(profile,memory,frontier,frontier*256))
            val studio=430_000_000_000L
            assertEquals("studio",NexusImageSeedTiers.select(profile,memory,studio,studio*256))
            assertEquals("historic",NexusImageSeedTiers.select(profile,64L shl 20,deep,deep*256))
            assertEquals("historic",NexusImageSeedTiers.select(profile,memory,deep,1_000_000_000))
        }
    }
}
