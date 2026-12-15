package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

class NexusVoiceTransitionsTest {
    @Test fun caseEditorKeepsAutomaticPhoneTruthAndClockOutOfTheSuppliedFields(){
        val form=NexusReviewQuestionnaire("E06",true)
        val data=mapOf("family" to "independent","request" to "request","brief" to "one night",
            "expected" to "1 2 3 4","foil" to "one light","alternate" to "1 2 5 4",
            "start" to "2400","end" to "3200","foilStart" to "2400","foilEnd" to "3200",
            "rival" to "light.wav","after" to "night.wav","wordBreak" to "1","phoneBreak" to "2",
            "pause" to "100","positiveEnd" to "1600","negativeEnd" to "1584")
        check(form.variants.size==9)
        val row=form.encode("Paused automatic speech",data)
        check(row.size==13&&row[3].isEmpty()&&row[4].isEmpty()&&row[10]=="1 2 100 1600 1584")
        check(row.takeLast(2)==listOf("light.wav","night.wav"))
        check(form.encode("Joined automatic speech",data)[10]=="1 2 0 1600 1584")
        check(form.encode("Automatic speech",data).size==12)
        check(runCatching{form.encode("Paused automatic speech",data+("phoneBreak" to "3"))}.isFailure)
        check(runCatching{form.encode("Paused automatic speech",data+("pause" to "0"))}.isFailure)
    }

    @Test fun intakeChecksBothSidesOfEveryChunkAndTheRoundedPauseClock(){
        val plan=JSONObject().put("pauseMs",5).put("positiveEnd",128).put("negativeEnd",160)
        val wanted=NexusVoiceReview.pauseBytes(plan,"positive",44100)
        val rival=NexusVoiceReview.pauseBytes(plan,"negative",44100)
        check(wanted==(512L until 1396L)&&rival==(640L until 1524L))
        NexusVoiceReview.checkPause(wanted,511L,byteArrayOf(1,0),2)
        NexusVoiceReview.checkPause(wanted,1395L,byteArrayOf(0,1),2)
        check(runCatching{NexusVoiceReview.checkPause(wanted,511L,byteArrayOf(0,1),2)}.isFailure)
        check(runCatching{NexusVoiceReview.checkPause(wanted,1395L,byteArrayOf(1,0),2)}.isFailure)
        check(NexusVoiceReview.pauseBytes(plan.put("pauseMs",0),"positive",44100)==null)
    }

    @Test fun earlierContractsCannotSupplyASecondLineOrOverrideTiming(){
        val inv=NexusVoiceInventory.Snapshot(4,1536,8000,listOf(NexusVoiceInventory.Phone("ja",1,"a")),16)
        fun checkScript(script:String,pause:Int,scope:Boolean)=NexusVoiceScore.bounds(
            NexusVoicePhrases.scriptRows(script),inv,pause,true,phraseSequence=scope)
        check(runCatching{checkScript("one\ntwo",0,false)}.isFailure)
        check(runCatching{checkScript("one",120,true)}.isFailure)
        check(runCatching{checkScript("one\ntwo\nthree",0,true)}.isFailure)
        check(runCatching{checkScript("one\nja | あ | 1",0,true)}.isFailure)
        check(checkScript("one\ntwo",100,true).gap==800L)
        check(checkScript("one\ntwo",0,true).minimumWave==44L+6L*256L)
    }

    @Test fun completeExactChecksAreRequiredForTheExtendedScope(){
        val checks=JSONArray(listOf("aligned-phones-pitch-and-export",NexusVoiceReview.check,NexusProductionMatrix.CHECK))
        val cap=JSONObject().put("exactChecks",checks).put("conditions",JSONArray(NexusVoiceReview.extended))
            .put("metrics",JSONArray(listOf("delivered-vocal-path")))
        val contract=JSONObject().put("profile","E06").put("activation","whole_revision")
            .put("capabilities",JSONObject().put("produce/voice",cap))
        check(!NexusVoiceReview.phraseSequence(contract))
        checks.put(NexusVoiceReview.CHECK)
        check(NexusVoiceReview.phraseSequence(contract))
        cap.put("conditions",JSONArray(NexusVoiceReview.conditions))
        check(!NexusVoiceReview.phraseSequence(contract))
    }
}
