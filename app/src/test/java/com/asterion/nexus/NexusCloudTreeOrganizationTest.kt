package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCloudTreeOrganizationTest {
    @Test fun affectedTreePathsRespectRootAndSegmentBoundaries(){
        assertTrue(NexusCloudTreeOrganization.overlaps("/","/abc"))
        assertTrue(NexusCloudTreeOrganization.overlaps("/a/b","/a"))
        assertTrue(NexusCloudTreeOrganization.overlaps("/a","/a/b"))
        assertFalse(NexusCloudTreeOrganization.overlaps("/a","/abc"))
    }

    @Test fun crossAccountIdentityIsScoped(){
        val source=listOf(NexusCloudTreeOrganization.Node("",1,false,3,7,"","a".repeat(64)))
        val copied=listOf(NexusCloudTreeOrganization.Node("",1,false,3,8,"","a".repeat(64)))
        assertTrue(NexusCloudTreeOrganization.sameCrossTree(source,copied,mapOf("" to 1L)))
        assertFalse(NexusCloudTreeOrganization.sameCrossTree(source,copied,mapOf("" to 2L)))
        assertFalse(NexusCloudTreeOrganization.sameCrossTree(source,copied.map{it.copy(sha="b".repeat(64))},mapOf("" to 1L)))
        val pick=NexusCloudTreeOrganization.Pick("source","/same/name",4,false,3,7)
        assertEquals(listOf("/same/name"),NexusCloudTreeOrganization.crossTargets(listOf(pick),"/same"))
    }

    private val scope="a".repeat(36)
    private fun pick(path:String,id:Long,folder:Boolean=false)=NexusCloudTreeOrganization.Pick(scope,path,id,folder,10L,1000L)
    private fun node(path:String,id:Long,folder:Boolean=false,sha:String="a".repeat(64))=
        NexusCloudTreeOrganization.Node(path,id,folder,if(folder)0L else 10L,if(folder)0L else 1000L,"",if(folder)"" else sha)
    @Test fun wholeTreeMoveKeepsEveryIdentityAndRelativePath(){
        val before=listOf(node("",1,true),node("sub",2,true),node("sub/p.png",3))
        assertTrue(NexusCloudTreeOrganization.sameTree(before,before,false))
        assertFalse(NexusCloudTreeOrganization.sameTree(before,before.dropLast(1),false))
        assertFalse(NexusCloudTreeOrganization.sameTree(before,before.dropLast(1)+node("sub/p.png",4),false))
    }
    @Test fun copyRequiresNewObjectsAndIdenticalFileBytes(){
        val old=listOf(node("",1,true),node("p",2))
        assertTrue(NexusCloudTreeOrganization.sameTree(old,listOf(node("",3,true),node("p",4)),true))
        assertFalse(NexusCloudTreeOrganization.sameTree(old,listOf(node("",3,true),node("p",2)),true))
        assertFalse(NexusCloudTreeOrganization.sameTree(old,listOf(node("",3,true),node("p",4,sha="b".repeat(64))),true))
    }
    @Test fun rejectsCollidingTargetsAndMovingFolderIntoItsChild(){
        assertThrows(IllegalArgumentException::class.java){
            NexusCloudTreeOrganization.targets(listOf(pick("/a",1,true)),"/a/inside",null)
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusCloudTreeOrganization.targets(listOf(pick("/a/X",1),pick("/b/x",2)),"/out",null)
        }
        assertEquals(listOf("/out/A","/out/B"),NexusCloudTreeOrganization.targets(listOf(pick("/a/A",1),pick("/a/B",2)),"/out",null))
    }

    @Test fun batchChecksOnlyWholeAncestorsAndPreservesOrder() {
        val items=(1..5000).map { pick("/root/r$it",it.toLong()) }
        val targets=NexusCloudTreeOrganization.targets(items,"/out",null)
        assertEquals((1..5000).map { "/out/r$it" },targets)
        val mixed=listOf(pick("/root/a/inner/item",1),pick("/root/a",2,true))
        assertThrows(IllegalArgumentException::class.java){NexusCloudTreeOrganization.targets(mixed,"/out",null)}
        assertThrows(IllegalArgumentException::class.java){NexusCloudTreeOrganization.crossTargets(mixed,"/out")}
        assertEquals(2,NexusCloudTreeOrganization.crossTargets(
            listOf(pick("/root/a",1,true),pick("/root/ab/item",2)),"/out").size)
    }

    @Test fun aRepeatedOrOrphanedReceiptCannotHideAnotherOutput() {
        val expected=listOf(node("",1,true),node("a",2),node("a",2))
        val real=listOf(node("",1,true),node("a",2),node("b",3))
        assertFalse(NexusCloudTreeOrganization.sameTree(expected,real,false))
        assertFalse(NexusCloudTreeOrganization.sameCrossTree(expected,real,mapOf("" to 1L,"a" to 2L,"b" to 3L)))
        val orphan=listOf(node("",1,true),node("missing/file",2))
        assertFalse(NexusCloudTreeOrganization.sameTree(orphan,orphan,false))
    }
}
