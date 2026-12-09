package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusFolderViewPolicyTest {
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
    @Test fun orderingWaitsForCompleteDirectFolderAndKeepsUnknownValuesLast(){
        val rows=listOf(Row("B",5,0),Row("folder",-1,3,true),Row("A",0,10),Row("C",-1,1))
        assertEquals(rows,order(rows,"Largest first",false))
        assertEquals(listOf("folder","B","A","C"),order(rows,"Largest first",true).map{it.name})
        assertEquals(listOf("folder","A","B","C"),order(rows,"Smallest first",true).map{it.name})
        assertEquals(listOf("folder","A","C","B"),order(rows,"Newest first",true).map{it.name})
    }
}
