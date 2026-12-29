package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusGeometryRoleAssignmentTest {
    private val partitions=setOf("construction","development","sealed")
    @Test fun independentRoleCoverageIsConstructedFromActualGroupCapabilities(){
        val groups=(0..2).flatMap{i->listOf(NexusGeometryRoleAssignment.Group("rig-$i",3,null),
            NexusGeometryRoleAssignment.Group("surface-$i",60,null),NexusGeometryRoleAssignment.Group("texture-$i",192,null))}
        val result=checkNotNull(NexusGeometryRoleAssignment.solve(groups){})
        for(role in partitions)assertTrue(groups.filter{result[it.id]==role}.fold(0){mask,g->mask or g.mask}==255)
    }
    @Test fun retainedGroupsStayInTheirPriorPartition(){
        val groups=listOf(NexusGeometryRoleAssignment.Group("old",255,"sealed"),
            NexusGeometryRoleAssignment.Group("new-a",255,null),NexusGeometryRoleAssignment.Group("new-b",255,null))
        val result=checkNotNull(NexusGeometryRoleAssignment.solve(groups){})
        assertEquals("sealed",result["old"]);assertEquals(partitions,result.values.toSet())
    }
    @Test fun noFabricatedCoverageWhenAnOriginalRoleIsAbsent(){
        val groups=(0..5).map{NexusGeometryRoleAssignment.Group("g-$it",127,null)}
        assertNull(NexusGeometryRoleAssignment.solve(groups){})
    }
    @Test fun diagnoseMissingIndependentWorksAndPinnedRoles(){
        val groups=listOf(NexusGeometryRoleAssignment.Group("first",255,"construction"),
            NexusGeometryRoleAssignment.Group("second",255,"construction"),NexusGeometryRoleAssignment.Group("third",127,null))
        val failures=NexusGeometryRoleAssignment.shortfalls(groups)
        assertTrue(failures.any{it.role==7&&it.independentGroups==2})
        assertTrue(failures.any{it.role==0&&it.independentGroups==3&&it.unassignedGroups==1&&it.missingPartitions.size==2})
    }
    @Test fun focusedCourseDoesNotDemandUnrelatedUnavailableRoles(){
        val groups=listOf("a","b","c").map{NexusGeometryRoleAssignment.Group(it,3,null)}
        assertNull(NexusGeometryRoleAssignment.solve(groups){})
        val actual=checkNotNull(NexusGeometryRoleAssignment.solveSubset(groups,3){})
        assertEquals(setOf("construction","development","sealed"),actual.values.toSet())
    }
}
