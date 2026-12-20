package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCloudSearchMergeTest {
    private data class File(val key:NexusCloudSearchMerge.Key,val version:NexusCloudSearchMerge.Revision,val label:String)
    private val path=NexusCloudSearchMerge.Key("account-a","/Art/Reflection.png")
    private val exactId="9007199254740993"
    private fun observed(label:String,id:String=exactId,clock:Long=10,size:Long=32,checksum:String?="a".repeat(32),
                         folder:Boolean=false,key:NexusCloudSearchMerge.Key=path)=
        File(key,NexusCloudSearchMerge.Revision(id,clock,size,checksum,folder),label)
    private fun merge(hints:List<File>,index:List<File>)=
        NexusCloudSearchMerge.reconcile(hints,index,File::key,File::version)

    @Test fun anOlderFolderHintCannotHideANewerRevisionOfTheSameOriginal() {
        val old=observed("direct folder",clock=10)
        val current=observed("recursive result",clock=20,size=64,checksum="b".repeat(32))
        assertSame(current,merge(listOf(old),listOf(current)).rows.single())
        assertSame(current,merge(listOf(current),listOf(old)).rows.single())
        assertTrue(merge(listOf(old),listOf(current)).conflicts.isEmpty())
    }

    @Test fun changedObjectOrAmbiguousMetadataNeverSelectsAnotherOriginal() {
        val selected=observed("selected")
        val other=observed("same path, other account",key=path.copy(account="account-b"))
        for(ambiguous in listOf(
            observed("replacement",id="9007199254740992",clock=22),
            observed("same extent and clock, different bytes",checksum="b".repeat(32)),
            observed("same clock with different extent",size=64),
            observed("wrong kind",folder=true),
            observed("unidentified revision change",id="",clock=22)
        )){
            val result=merge(listOf(selected,other),listOf(ambiguous))
            assertEquals(setOf(path),result.conflicts)
            assertEquals(listOf(other),result.rows)
        }
    }

    @Test fun keepsUnindexedFolderHintsAndUsesACompleteObservationWithoutMixingFields() {
        val unrelated=observed("not indexed yet",key=path.copy(path="/Art/Unindexed.png"))
        val partial=observed("partial index row",clock=0,checksum=null)
        val exact=observed("complete prior listing")
        assertEquals(listOf(unrelated,exact),merge(listOf(unrelated,exact),listOf(partial)).rows)
        val equal=exact.copy(label="recursive result with the same revision")
        assertSame(equal,merge(listOf(exact),listOf(equal)).rows.single())
        assertEquals(listOf(unrelated),merge(listOf(unrelated),emptyList()).rows)
    }
}
