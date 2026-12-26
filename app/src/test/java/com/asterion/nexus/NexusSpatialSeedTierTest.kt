package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

class NexusSpatialSeedTierTest{
    @Test fun directTierSelectionUsesActualCurrentStorageAndNeverSilentlyCreatesLegacy(){
        for(profile in listOf("E03","E04")){
            val (large,professional)=NexusSpatialSeedTier.options(profile)
            assertEquals("large",NexusSpatialSeedTier.choose(profile,large.sourceMemory,large.denseStateBytes).key)
            assertEquals("professional",NexusSpatialSeedTier.choose(profile,maxOf(large.sourceMemory,professional.sourceMemory),large.denseStateBytes-1).key)
            assertTrue(runCatching{NexusSpatialSeedTier.choose(profile,Long.MAX_VALUE,professional.denseStateBytes-1)}.isFailure)
            assertTrue(runCatching{NexusSpatialSeedTier.choose(profile,professional.sourceMemory-1,Long.MAX_VALUE)}.isFailure)
            val stem=if(profile=="E03")"geometry" else "animation"
            for(tier in listOf(large,professional)){
                val relative="vendor/asterion-format/native/src/"+stem+"_training_seed_"+tier.key+".json.gz"
                val seed=generateSequence(File(System.getProperty("user.dir"))){it.parentFile}.map{File(it,relative)}.first{it.isFile}
                val descriptor=GZIPInputStream(seed.inputStream()).bufferedReader().use{JSONObject(it.readText())}.getJSONObject("sourceTier")
                assertEquals(tier.parameters,descriptor.getLong("declaredTrainableParameters"))
                assertEquals(tier.denseStateBytes,descriptor.getLong("parameterBytesIncludingDenseAdamMasterAndMomentsIfFullyResident"))
                val marker=JSONObject().put("sourceTier",descriptor)
                NexusSpatialSeedTier.verify(profile,tier.key,marker)
                assertTrue(runCatching{NexusSpatialSeedTier.verify(profile,"legacy",marker)}.isFailure)
            }
            NexusSpatialSeedTier.verify(profile,"legacy",JSONObject())
        }
    }
}
