package com.asterion.nexus

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusExecutableInitialReadinessTest {
    @Test fun shippedSymbolicShapesAreMeasuredSeparatelyFromLearnedValues() {
        val root=listOf(File("src/main/assets/asterion"),File("app/src/main/assets/asterion")).first{it.isDirectory}
        val roster=linkedMapOf("image" to 41589L,"radiometric" to 72125L,"geometry" to 53016L,
            "animation" to 63069L,"sound" to 41558L,"voice" to 24638L,
            "writing" to 38811L,"recognition" to 32981L,"creator" to 18819L)
        roster.entries.forEachIndexed{i,(name,slots)->
            val template=NexusExecutableArchitecture.template(JSONObject(File(root,"$name-graphs-v1.json").readText()),"E0${i+1}")
            assertEquals(slots,template.valueSlots)
            assertEquals(slots,template.trainableValueSlots)
        }
        assertEquals(0L,NexusExecutableParameterInventory().values)
    }
    @Test fun sharedHeadsCountOnceButDifferentOwnedSlotsCountIndependently() {
        val inventory=NexusExecutableParameterInventory()
        val model="a".repeat(64);val sha="b".repeat(64)
        repeat(5){inventory.add(model,"decoder",sha,40)}
        inventory.add(model,"output",sha,40)
        inventory.add("c".repeat(64),"decoder",sha,40)
        assertEquals(3,inventory.parameters)
        assertEquals(120L,inventory.logicalBytes)
        assertEquals(30L,inventory.values)
    }
    @Test fun ownerMethodologyPreparationOnlyCommitsCompleteExactBundleAndRetriesInterruption() {
        val first="a".repeat(64);val revised="b".repeat(64)
        var retained:String?=null;var attempts=0
        fun prepare(pin:String,fail:Boolean=false)=NexusBundledMethodologies.prepareManifest(pin,retained,{
            attempts++
            if(fail)error("interrupted owner bundle reconciliation")
        },{retained=it})
        assertThrows(IllegalStateException::class.java){prepare(first,true)}
        assertNull(retained)
        assertTrue(prepare(first));assertEquals(first,retained)
        assertFalse(prepare(first));assertEquals(2,attempts)
        assertThrows(IllegalStateException::class.java){prepare(revised,true)}
        assertEquals(first,retained)
        assertTrue(prepare(revised));assertEquals(revised,retained)
        assertFalse(prepare(revised));assertEquals(4,attempts)
    }
    @Test fun firstCreatorCourseUsesCompleteDetailBeforeCapacityGrowthWithoutCappingExplicitTraining() {
        val detail=NexusCreatorIntake.Graph.DETAIL
        val large=NexusCreatorIntake.Graph.LARGE_CONSTRUCTION
        assertEquals(detail,NexusCreatorIntake.Graph.initial(large.storageEstimate,large.activeWorkingFloor))
        assertEquals(large,NexusCreatorIntake.Graph.fresh(large.storageEstimate,large.activeWorkingFloor))
        assertNull(NexusCreatorIntake.Graph.initial(detail.storageEstimate-1,large.activeWorkingFloor))
        assertNull(NexusCreatorIntake.Graph.initial(large.storageEstimate,detail.minimumWorkingEstimate-1))
        assertEquals(1346415L,detail.bankParameters)
        assertEquals(64,detail.side);assertEquals(2048,detail.audioSamples)
    }
    @Test fun contradictoryAndIncompleteAcquisitionDescriptorsNeverCount() {
        val inventory=NexusExecutableParameterInventory()
        val model="a".repeat(64);val sha="b".repeat(64)
        assertThrows(IllegalArgumentException::class.java){inventory.add(model,"decoder",sha,31)}
        assertThrows(IllegalArgumentException::class.java){inventory.add(model,"decoder","",32)}
        inventory.add(model,"decoder",sha,32)
        assertThrows(IllegalArgumentException::class.java){inventory.add(model,"decoder","c".repeat(64),32)}
        assertEquals(8L,inventory.values)
    }
}
