package com.asterion.nexus

import org.junit.Test

class NexusSoundEstimateTest {
    private val layout=NexusSoundEstimate.Edition(16000,2,2048,512,128,96,94,false)
    private val snapshot=NexusSoundEstimate.Snapshot(layout,true,0)

    @Test fun durationAndJournalShareTheRoundedNativeGrid(){
        val compressed=NexusSoundEstimate.space(layout,1,137,1,4,true,true)
        val copied=NexusSoundEstimate.space(layout,1,137,1,4,true,false)
        check(compressed.frames==28029L&&compressed.wave==168218L)
        check(compressed.records==24L&&compressed.recordBytes==69L)
        check(compressed.peak==compressed.wave+24L*69+NexusIntegratedResults.PUBLICATION_RESERVE)
        check(copied.peak-compressed.peak==compressed.wave)
        val fresh=NexusSoundEstimate.preview(snapshot,"piano","rise","137","1","4",1L,true,false)
        check(fresh.problem==null&&fresh.summary.contains("168218 bytes")&&fresh.summary.contains("resume"))
    }

    @Test fun editionBytesAreNotCharacterCountsOrConditioningSlots(){
        fun checkBrief(edition:NexusSoundEstimate.Edition)=NexusSoundEstimate.preview(
            snapshot.copy(layout=edition),"é".repeat(48),"a","120","4","1",1L,false,false)
        check(checkBrief(layout).problem!=null)
        check(checkBrief(layout.copy(merges=true)).problem==null)
        check(checkBrief(layout.copy(briefFloor=96)).problem==null)
        check(NexusSoundEstimate.preview(snapshot,"a","a\n"+"é".repeat(48),"120","4","1",1L,false,false).problem?.contains("Section 2")==true)
    }

    @Test fun noSilentClockRepairScopeWideningOrWaveGrant(){
        fun checkScore(score:String,bars:String="1",reviewed:Boolean=false,memory:Boolean=false)=
            NexusSoundEstimate.preview(snapshot,"piano",score,"120","4",bars,1L,memory,reviewed).problem
        check(checkScore("a","0")!=null)
        check(checkScore("a",memory=true)!=null)
        check(checkScore("a","6")?.contains("2 MiB")==true)
        check(checkScore("a",reviewed=true)!=null)
        check(checkScore("a\nb|c\na",reviewed=true)==null)
        check(checkScore("a\nb|c\na",reviewed=true,memory=true)!=null)
        check(checkScore("a\nb|c|\na")!=null)
        check(checkScore(List(129){"a"}.joinToString("\n"))!=null)
        check(runCatching{NexusSoundEstimate.space(layout,128,30,16,128,false,true)}.isFailure)
    }
}
