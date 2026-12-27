package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCapacityGrowthPlannerTest {
    @Test fun realDeepImageBranchCapacity(){
        val p=NexusCapacityGrowthPlanner.deepParameters(384,2048,8)
        assertEquals(30_947_712L,p)
        assertEquals(617_093_541L,121_930_149L+16*p)
        val grant=NexusCapacityGrowthPlanner.Grant(2_000_000_000L,512L shl 20,512_000_000_000L)
        val next=checkNotNull(NexusCapacityGrowthPlanner.next(121_930_149L,600_000_000L,384,1024,12,grant))
        assertTrue(next.newParameters>1_000_000L&&next.width>=384&&next.depth>=2)
        assertTrue(next.reserveForRetainedAndCandidate<=grant.additionalStorageBytes)
        assertTrue(next.activationWorkspaceEstimate<=grant.activeWorkspaceBytes)
        assertTrue(next.operationEstimate<=grant.sliceWork)
        assertEquals(next.newParameters*20,next.branchStorageWithMoments)
        assertTrue(next.current+next.branchesToTarget*next.newParameters>=next.target)
    }
    @Test fun independentCorrectiveExperimentUsesMeasuredFeatureWidthAndCompactFactors(){
        val grant=NexusCapacityGrowthPlanner.Grant(4_000_000_000L,512L shl 20,800_000_000_000L)
        val current=12_000_000_000L
        val chosen=checkNotNull(NexusCapacityGrowthPlanner.experiment(current,384,512,true,grant))
        val ladder=checkNotNull(NexusCapacityGrowthPlanner.nextContextual(current,NexusCapacityGrowthPlanner.nextTarget(current),384,512,12,grant))
        assertEquals(384,chosen.width);assertEquals(2,chosen.depth);assertTrue(chosen.hiddenRank>0&&chosen.attentionRank>0)
        assertEquals(current+chosen.newParameters,chosen.target)
        assertEquals(384L+2L*384*chosen.width+2L*chosen.width*chosen.hiddenRank+chosen.width+4L*chosen.width*chosen.attentionRank,chosen.newParameters)
        assertTrue(chosen.newParameters<ladder.newParameters&&chosen.operationEstimate<ladder.operationEstimate)
        assertTrue(chosen.reserveForRetainedAndCandidate<=grant.additionalStorageBytes)
        assertTrue(chosen.activationWorkspaceEstimate<=grant.activeWorkspaceBytes&&chosen.operationEstimate<=grant.sliceWork)
        assertNull(NexusCapacityGrowthPlanner.experiment(current,384,512,true,NexusCapacityGrowthPlanner.Grant(1,1,1)))
    }
    @Test fun targetsNeverBecomeAnArchitectureCeiling(){
        assertEquals(600_000_000L,NexusCapacityGrowthPlanner.nextTarget(121_930_149))
        assertEquals(1_500_000_000L,NexusCapacityGrowthPlanner.nextTarget(735_543_829))
        assertEquals(50_000_000_000L,NexusCapacityGrowthPlanner.nextTarget(35_000_000_000))
        assertEquals(100_000_000_000L,NexusCapacityGrowthPlanner.nextTarget(50_000_000_000))
        assertNull(NexusCapacityGrowthPlanner.next(1_000_000,600_000_000,384,1024,12,
            NexusCapacityGrowthPlanner.Grant(10_000,128_000,10_000)))
    }
    @Test fun contextualRankIsActuallyIncludedAndScheduled(){
        val grant=NexusCapacityGrowthPlanner.Grant(4_000_000_000L,512L shl 20,800_000_000_000L)
        val p=checkNotNull(NexusCapacityGrowthPlanner.nextContextual(121_930_149L,1_500_000_000L,384,512,12,grant))
        assertTrue(p.attentionHeads>0&&p.attentionRank>0&&p.depth>=2)
        assertEquals(0,p.attentionRank%p.attentionHeads)
        val ordinary=NexusCapacityGrowthPlanner.deepParameters(384,p.width.toLong(),p.depth.toLong())
        val reduction=if(p.hiddenRank>0)(p.width.toLong()*p.width-2L*p.width*p.hiddenRank)*(p.depth-1)else 0L
        assertEquals(ordinary-reduction+4L*p.width*p.attentionRank*(p.depth-1),p.newParameters)
        assertTrue(p.reserveForRetainedAndCandidate<=grant.additionalStorageBytes)
        assertTrue(p.activationWorkspaceEstimate<=grant.activeWorkspaceBytes)
        assertTrue(p.operationEstimate<=grant.sliceWork)
    }

    @Test fun almostReachedMilestoneCannotPreventActualSpecialistExpansion(){
        val grant=NexusCapacityGrowthPlanner.Grant(4_000_000_000L,512L shl 20,800_000_000_000L)
        val current=599_999_999L
        val goal=NexusCapacityGrowthPlanner.nextTarget(current)
        assertEquals(600_000_000L,goal)
        val next=checkNotNull(NexusCapacityGrowthPlanner.nextContextual(current,goal,384,512,12,grant))
        assertTrue(next.newParameters>1_000_000L)
        assertTrue(current+next.newParameters>goal)
        assertTrue(next.reserveForRetainedAndCandidate<=grant.additionalStorageBytes)
        assertTrue(next.activationWorkspaceEstimate<=grant.activeWorkspaceBytes)
        assertTrue(next.operationEstimate<=grant.sliceWork)
    }
}
