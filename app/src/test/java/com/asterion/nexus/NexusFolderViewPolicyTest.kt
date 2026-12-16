package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusFolderViewPolicyTest {
    @Test fun appendDoesNotRebuildTheWholeDirectoryForEachIncomingPage(){
        val existing=object:AbstractSet<String>(){
            override val size=100_000
            override fun iterator():Iterator<String> = error("Existing directory copied")
            override fun contains(element:String)=element.startsWith("old:")
        }
        NexusFolderViewPolicy.requireDisjoint(existing,listOf("new:1","new:2"))
        assertTrue(runCatching{NexusFolderViewPolicy.requireDisjoint(existing,listOf("old:8"))}.isFailure)
        assertTrue(runCatching{NexusFolderViewPolicy.requireDisjoint(existing,listOf("new:1","new:1"))}.isFailure)
    }
    @Test fun retryRefreshesThroughTheFailedNextPageButDoesNotJumpAnUnobservedGap(){
        assertEquals(4,NexusFolderViewPolicy.refreshDepth(3,4))
        assertEquals(3,NexusFolderViewPolicy.refreshDepth(3,null))
        assertEquals(3,NexusFolderViewPolicy.refreshDepth(3,1))
        assertEquals(3,NexusFolderViewPolicy.refreshDepth(3,7))
    }
    data class Row(val name:String,val size:Long,val modified:Long,val folder:Boolean=false)
    private fun order(rows:List<Row>,order:String,complete:Boolean)=
        NexusFolderViewPolicy.ordered(rows,order,complete,{it.name},{it.modified},{it.size},{it.name},{it.folder})
    @Test fun filteringNeverHidesFolders(){
        NexusFolderViewPolicy.filters.forEach{
            assertTrue(NexusFolderViewPolicy.accepts(it,"/physical/Folder","application/octet-stream",true))
        }
        assertFalse(NexusFolderViewPolicy.accepts("Videos","/physical/page.png","image/png",false))
        assertTrue(NexusFolderViewPolicy.accepts("Documents","/physical/a.xlsx","application/octet-stream",false))
        assertTrue(NexusFolderViewPolicy.accepts("Books","/Manga/a.cbz","application/x-cbz",false))
    }
    @Test fun overlappingAndRepeatedPagesDoNotBecomeCompletedResults(){
        NexusFolderViewPolicy.requireDisjoint(listOf("a","b"),listOf("c","d"))
        for(incoming in listOf(listOf("b","c"),listOf("c","c"),listOf("a","b"))){
            try{
                NexusFolderViewPolicy.requireDisjoint(listOf("a","b"),incoming)
                fail("An inconsistent page must not be admitted")
            }catch(expected:java.io.IOException){}
        }
    }
    @Test fun onlyAnExhaustedProviderWindowCanBeResortedInMemory(){
        val scopes=listOf("one","two")
        val complete=mapOf("one" to 0,"two" to 0)
        fun reusable(next:Map<String,Int>,indexed:Set<String> = emptySet(),failed:Boolean=false)=
            NexusFolderViewPolicy.reusableProviderWindow(scopes,next,indexed,failed)
        assertTrue(reusable(complete))
        assertFalse(reusable(complete+("two" to 2)))
        assertFalse(reusable(complete-"two"))
        assertFalse(reusable(complete,setOf("one")))
        assertFalse(reusable(complete,failed=true))
    }
    @Test fun nameDirectionMatchesRetainedNoCaseAndNeverReversesFolders(){
        val rows=listOf(Row("b",1,0),Row("A",2,0),Row("z",-1,0,true),Row("É",3,0))
        assertEquals(listOf("z","A","b","É"),order(rows,"Name A–Z",true).map{it.name})
        assertEquals(listOf("z","É","b","A"),order(rows,"Name Z–A",true).map{it.name})
    }
    @Test fun orderingWaitsForCompleteDirectFolderAndKeepsUnknownValuesLast(){
        val rows=listOf(Row("B",5,0),Row("folder",-1,3,true),Row("A",0,10),Row("C",-1,1))
        assertEquals(rows,order(rows,"Largest first",false))
        assertEquals(listOf("folder","B","A","C"),order(rows,"Largest first",true).map{it.name})
        assertEquals(listOf("folder","A","B","C"),order(rows,"Smallest first",true).map{it.name})
        assertEquals(listOf("folder","A","C","B"),order(rows,"Newest first",true).map{it.name})
    }
}
