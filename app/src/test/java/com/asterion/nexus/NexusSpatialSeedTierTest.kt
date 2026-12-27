package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.SequenceInputStream
import java.util.Collections
import java.util.zip.GZIPInputStream

class NexusSpatialSeedTierTest{
    @Test fun directTierSelectionUsesActualCurrentStorageAndNeverSilentlyCreatesLegacy(){
        for(profile in listOf("E03","E04")){
            val (studio,large,professional)=NexusSpatialSeedTier.options(profile)
            assertEquals(studio.key,NexusSpatialSeedTier.choose(profile,studio.sourceMemory,studio.retainedRollbackBytes).key)
            assertEquals(large.key,NexusSpatialSeedTier.choose(profile,large.sourceMemory,large.retainedRollbackBytes).key)
            assertEquals(professional.key,NexusSpatialSeedTier.choose(profile,maxOf(large.sourceMemory,professional.sourceMemory),large.retainedRollbackBytes-1).key)
            assertTrue(runCatching{NexusSpatialSeedTier.choose(profile,Long.MAX_VALUE,professional.retainedRollbackBytes-1)}.isFailure)
            assertTrue(runCatching{NexusSpatialSeedTier.choose(profile,professional.sourceMemory-1,Long.MAX_VALUE)}.isFailure)
            val stem=if(profile=="E03")"geometry" else "animation"
            for(tier in listOf(studio,large,professional)){
                val folder=generateSequence(File(System.getProperty("user.dir"))){it.parentFile}
                    .map{File(it,"vendor/asterion-format/native/src")}.first{it.isDirectory}
                val stream=if(tier.key.endsWith("-reference-articulation-v10")){
                    val label=stem+"_training_seed_"+tier.key.replace("-reference-articulation-v10","_reference_v1")+".part"
                    val parts=folder.listFiles().orEmpty().filter{it.name.startsWith(label)}.sortedBy{it.name}
                    assertTrue(parts.isNotEmpty());assertTrue(parts.all{it.length()<=(1L shl 20)})
                    SequenceInputStream(Collections.enumeration(parts.map{it.inputStream()}))
                }else File(folder,stem+"_training_seed_"+tier.key.removeSuffix("-spatial-travel-v3")+".json.gz").inputStream()
                val descriptor=GZIPInputStream(stream).bufferedReader().use{JSONObject(it.readText())}.getJSONObject("sourceTier")
                if(tier.key.endsWith("-reference-articulation-v10")){
                    assertEquals(tier.key.replace("-reference-articulation-v10","-reference-v1"),descriptor.getString("id"))
                    NexusSpatialSeedTier.verify(profile,descriptor.getString("id"),JSONObject().put("sourceTier",descriptor))
                    // Native source fixture proves the exact v2 derivation;
                    // this host test isolates the selector's declaration check.
                    val v3=tier.key.replace("-reference-articulation-v10","-pbr-rig-reference-v3")
                    descriptor.put("derivedFromSourceTier",v3.replace("-pbr-rig-reference-v3","-rig-reference-v2")).put("nativeRigSurfaceCurriculum","actual-original-bind-palette/2").put("nativeMaterialMapCurriculum","glTF-PBR-map-role/3").put("id",v3)
                    NexusSpatialSeedTier.verify(profile,v3,JSONObject().put("sourceTier",descriptor))
                    val v4=tier.key.replace("-reference-articulation-v10","-unmapped-pbr-rig-v4")
                    descriptor.put("derivedFromSourceTier",v3).put("nativeUnmappedSurfaceCurriculum","actual-original-unmapped-surface/4").put("id",v4)
                    NexusSpatialSeedTier.verify(profile,v4,JSONObject().put("sourceTier",descriptor))
                    val v5=tier.key.replace("-reference-articulation-v10","-morph-surface-v5")
                    descriptor.put("derivedFromSourceTier",v4).put("nativeMorphSurfaceCurriculum","actual-original-morph-basis/5").put("id",v5)
                    NexusSpatialSeedTier.verify(profile,v5,JSONObject().put("sourceTier",descriptor))
                    val v6=tier.key.replace("-reference-articulation-v10","-assembly-surface-v6")
                    descriptor.put("derivedFromSourceTier",v5).put("nativeAssemblySurfaceCurriculum","actual-shared-world-source-assembly/6").put("id",v6)
                    NexusSpatialSeedTier.verify(profile,v6,JSONObject().put("sourceTier",descriptor))
                    val v7=tier.key.replace("-reference-articulation-v10","-source-brief-v7")
                    descriptor.put("derivedFromSourceTier",v6).put("nativeSourceBriefCurriculum","actual-authored-and-measured-surface-brief/7").put("id",v7)
                    NexusSpatialSeedTier.verify(profile,v7,JSONObject().put("sourceTier",descriptor))
                    val v8=tier.key.replace("-reference-articulation-v10","-hierarchy-v8")
                    descriptor.put("derivedFromSourceTier",v7).put("nativeHierarchyCurriculum","actual-original-local-surface-hierarchy/8").put("id",v8)
                    NexusSpatialSeedTier.verify(profile,v8,JSONObject().put("sourceTier",descriptor))
                    val v9=tier.key.replace("-reference-articulation-v10","-articulated-hierarchy-v9")
                    descriptor.put("derivedFromSourceTier",v8).put("nativeArticulatedHierarchyCurriculum","actual-original-articulated-surface-hierarchy/9").put("id",v9)
                    NexusSpatialSeedTier.verify(profile,v9,JSONObject().put("sourceTier",descriptor))
                    descriptor.put("derivedFromSourceTier",v9).put("nativeArticulatedReferenceCurriculum","actual-reference-conditioned-articulated-hierarchy/10").put("id",tier.key)
                }
                if(tier.key.endsWith("-spatial-travel-v3")){
                    assertEquals(tier.key.removeSuffix("-spatial-travel-v3"),descriptor.getString("id"))
                    NexusSpatialSeedTier.verify(profile,descriptor.getString("id"),JSONObject().put("sourceTier",descriptor))
                    val appearance=tier.key.replace("-spatial-travel-v3","-appearance-memory-v1")
                    descriptor.put("derivedFromSourceTier",descriptor.getString("id")).put("nativeAppearanceMemoryCurriculum","observed-causal-appearance-regions/1").put("id",appearance)
                    NexusSpatialSeedTier.verify(profile,appearance,JSONObject().put("sourceTier",descriptor))
                    val rotation=tier.key.replace("-spatial-travel-v3","-spatial-rotation-v2")
                    descriptor.put("derivedFromSourceTier",appearance).put("nativeSpatialMotionCurriculum","actual-authored-local-quaternion-motion/2").put("id",rotation)
                    NexusSpatialSeedTier.verify(profile,rotation,JSONObject().put("sourceTier",descriptor))
                    descriptor.put("derivedFromSourceTier",rotation).put("nativeSpatialTranslationCurriculum","actual-authored-local-metric-translation/3").put("id",tier.key)
                }
                assertEquals(tier.parameters,descriptor.getLong("declaredTrainableParameters"))
                assertEquals(tier.denseStateBytes,descriptor.getLong("parameterBytesIncludingDenseAdamMasterAndMomentsIfFullyResident"))
                assertEquals(tier.retainedRollbackBytes,descriptor.getLong("physicalBytesForFullRetainedAndRollbackBanks"))
                val marker=JSONObject().put("sourceTier",descriptor)
                NexusSpatialSeedTier.verify(profile,tier.key,marker)
                assertTrue(runCatching{NexusSpatialSeedTier.verify(profile,"legacy",marker)}.isFailure)
            }
            if(profile=="E03"){
                // Reopen original signed source IDs; never choose them anew.
                for(old in listOf("professional","large")){
                    val selected=NexusSpatialSeedTier.options(profile).single{it.key.startsWith(old+"-")}
                    val marker=JSONObject().put("sourceTier",JSONObject()
                        .put("id",old).put("declaredTrainableParameters",selected.parameters)
                        .put("physicalBytesForFullRetainedAndRollbackBanks",selected.retainedRollbackBytes)
                        .put("state","unacquired-native-source").put("learnedQualityEstablished",false))
                    NexusSpatialSeedTier.verify(profile,old,marker)
                }
            }
            NexusSpatialSeedTier.verify(profile,"legacy",JSONObject())
        }
    }
}
