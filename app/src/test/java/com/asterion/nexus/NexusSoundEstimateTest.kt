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

    @Test fun ordinaryBriefBecomesOneRealScoreSectionAndKeepsTheSignedClock(){
        val brief="Quiet brushed drums\nwith a low bass line"
        val task=NexusSoundEstimate.taskScore(true,brief,"")
        check(task.fromBrief&&task.problem==null&&task.score=="Quiet brushed drums with a low bass line")
        check(NexusSoundEstimate.sections(NexusSoundEstimate.lines(task.score),120,4,1)==listOf(listOf(task.score)))
        val planned=NexusSoundEstimate.preview(snapshot,brief,task.score,"120","4","1",1L,false,false)
        check(planned.problem==null&&planned.summary.contains("2.000 s")&&planned.summary.contains("192044 bytes"))
    }

    @Test fun taskDoesNotImplyAlternativesTruncationOrExpertDefault(){
        val separator=NexusSoundEstimate.taskScore(true,"Piano | soft brass","")
        check(separator.fromBrief&&separator.score.isEmpty()&&separator.problem!=null)
        val brief="a".repeat(96)
        val oversized=NexusSoundEstimate.taskScore(true,brief,"")
        check(oversized.score==brief)
        check(NexusSoundEstimate.preview(snapshot,brief,oversized.score,"120","4","1",1L,false,false).problem!=null)
        check(NexusSoundEstimate.taskScore(false,"Piano","").score.isEmpty())
        val explicit="Warm piano\nSoft brass | brushes"
        for(ordinary in listOf(false,true)){
            val task=NexusSoundEstimate.taskScore(ordinary,"Irrelevant brief",explicit)
            check(!task.fromBrief&&task.problem==null&&task.score==explicit)
        }
    }

    @Test fun productionClockAndScoreExceedFormerExperimentDimensions(){
        val score=List(300){i->"Section $i"}.joinToString("\n")
        val rows=NexusSoundEstimate.lines(score)
        check(rows.size==300)
        check(NexusSoundEstimate.choices(listOf("a | b | c | d | e")).single().size==5)
        val ending=NexusSoundEstimate.durationEnds(16000,rows.size,100_000)
        check(ending.size==301&&ending.last()==480_000L)
        val longSection=NexusSoundEstimate.space(layout,1,300,1,240,false,true)
        check(longSection.frames==768_000L)
        check(NexusSoundEstimate.formSuffix(listOf("long unused","a","b"),listOf("c"),6)==listOf("a","b"))
    }

    @Test fun authoredMeterAndTempoOutsideConventionalTrainingBandKeepExactSampleClock(){
        check(NexusSoundEstimate.sections(listOf("independent section"),20,19,1).size==1)
        check(NexusSoundEstimate.space(layout,1,20,19,1,false,true).frames==912_000L)
        check(NexusSoundEstimate.space(layout,2,480,21,2,false,true).frames==168_000L)
        check(runCatching{NexusSoundEstimate.space(layout,2,Int.MAX_VALUE,1,1,false,true)}.isFailure)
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
