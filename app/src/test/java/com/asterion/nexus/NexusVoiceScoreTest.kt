package com.asterion.nexus

import org.junit.Test

class NexusVoiceScoreTest {
    private val inventory=NexusVoiceInventory.Snapshot(4,1536,8000,listOf(
        NexusVoiceInventory.Phone("ja",1,"a"),NexusVoiceInventory.Phone("ja",2,"i"),
        NexusVoiceInventory.Phone("en",3,"v")),16)
    private fun bounds(text:String,pause:Int=0,reviewed:Boolean=false)=
        NexusVoiceScore.bounds(NexusVoicePhrases.scriptRows(text),inventory,pause,reviewed)

    @Test fun exactNotesAndKnownPausesStaySeparateFromUnknownSpeech(){
        val text="ja | あい | 1 2 | 220/600 330/800"
        val sung=bounds(text+"\n"+text,120)
        check(sung.sung==2&&sung.minimum==3760L&&sung.maximum==3760L&&sung.gap==960L)
        check(sung.minimumWave==11324L)
        val mixed=bounds(text+"\nhello",120)
        check(mixed.sung==1&&mixed.minimum==2361L&&mixed.maximum==3896L)
        check(bounds(text,reviewed=true).minimumWave==8444L)
    }

    @Test fun longOrdinaryPausesUseTheExactWavExtentNotTheReviewClock(){
        val phrase="ja | あい | 1 2 | 220/600 330/800"
        val result=bounds(phrase+"\n"+phrase,15000)
        check(result.gap==120000L&&result.minimum==122800L&&result.maximum==122800L)
        check(result.minimumWave==368444L)
        check(NexusVoiceScore.preview(phrase+"\n"+phrase,inventory,15000,1,false,false).issue==null)
        check(runCatching{bounds(phrase+"\n"+phrase,Int.MAX_VALUE)}.isFailure)
        check(runCatching{NexusVoiceScore.bounds(NexusVoicePhrases.scriptRows(phrase+"\n"+phrase),inventory,15000,true,phraseSequence=true)}.isFailure)
    }
    @Test fun rejectInvalidLaterLinesBeforeRenderingTheFirstPhrase(){
        for(line in listOf("ja|x|1 3","en|x|1","ja|x|1|4001/600","ja|x|1|240/1537",
            "ja|x|1 2|220/700","ja|x|1|240/0","ja|x|1|NaN/100","ja|x|1 2 1 2 1","あ".repeat(6))){
            val view=NexusVoiceScore.preview("first\n"+line,inventory,120,1,false,false)
            check(view.issue?.startsWith("Phrase 2")==true)
        }
    }

    @Test fun preserveReviewedConstraintsAndExplicitLimits(){
        check(runCatching{bounds("ja|あ|1|220/127",reviewed=true)}.isFailure)
        check(runCatching{bounds("ja|あ",reviewed=true)}.isFailure)
        check(runCatching{bounds("one\ntwo",reviewed=true)}.isFailure)
        check(bounds("あ",reviewed=true).minimum==128L)
        val tooLong=List(12){"a"}.joinToString("\n")
        check(NexusVoiceScore.preview(tooLong,inventory,5000,1,false,false).issue!=null)
        check(NexusVoiceScore.preview(tooLong,inventory,5000,2,false,false).issue==null)
    }

    @Test fun explicitPhoneEditorRoundsCumulativeSampleEndsAndPreservesExistingText(){
        val clock=inventory.copy(rate=11025)
        val a=NexusVoiceScore.Pick(clock.phones[0],220.0,33)
        val i=NexusVoiceScore.Pick(clock.phones[1],330.0,33)
        val line=NexusVoiceScore.line(clock,"あい",listOf(a,i),true)
        check(line=="ja | あい | 1 2 | 220.0/364 330.0/364")
        val edited=NexusVoiceScore.insert("first\n",line,false)
        check(edited=="first\n"+line)
        check(runCatching{NexusVoiceScore.insert("first",line,true)}.isFailure)
        check(runCatching{NexusVoiceScore.line(clock,"oops|extra",listOf(a),false)}.isFailure)
        check(runCatching{NexusVoiceScore.line(clock,"あ",listOf(a,i.copy(phone=clock.phones.last())),false)}.isFailure)
        check(runCatching{NexusVoiceScore.line(clock,"あ",listOf(a.copy(milliseconds=500)),false)}.isFailure)
        val third=NexusVoiceScore.line(clock,"あいあ",listOf(a,i,a),true)
        check(third.endsWith("220.0/363"))
    }
}
