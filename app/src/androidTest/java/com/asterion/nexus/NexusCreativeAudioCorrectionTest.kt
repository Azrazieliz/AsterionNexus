package com.asterion.nexus

import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class NexusCreativeAudioCorrectionTest{
    @Test fun onlyExactEarlierPauseAndUntouchedPhrasesAreKept(){
        val baseFile=File.createTempFile("voice-base",".wav")
        val editFile=File.createTempFile("voice-edit",".wav")
        try{
            fun take(file:File,sha:String,values:List<Pair<Int,List<Int>>>,origin:JSONObject?):NexusVoiceRetake.Take{
                var cursor=0
                val data=JSONObject().put("knowledge",JSONArray())
                if(origin!=null)data.put("nativeRetakeSources",origin)
                val pcm=ArrayList<Byte>()
                val phrases=values.map{(pause,frames)->
                    NexusVoiceRetake.Phrase(44L+cursor*3L,pause,frames.size,JSONObject()).also{
                        cursor+=pause+frames.size
                        repeat(pause){repeat(3){pcm.add(0.toByte())}}
                        for(frame in frames)repeat(3){pcm.add(frame.toByte())}
                    }
                }
                file.writeBytes(ByteArray(44)+pcm.toByteArray())
                val saved=NexusIntegratedResults.Saved(sha,"E06","voice","audio/wav",file.name,file.length(),sha,0L,
                    "project","namespace","revision","producer")
                return NexusVoiceRetake.Take(saved,file,data,16000,1,phrases,cursor)
            }
            val earlier=listOf(1 to listOf(1,2),2 to listOf(3),1 to listOf(4,5))
            val later=listOf(1 to listOf(1,2),2 to listOf(7,8),1 to listOf(4,5))
            val base=take(baseFile,"base",earlier,null)
            val origin=JSONObject().put("base","base").put("basePhrase",2).put("deltaFrames",1)
            val edit=take(editFile,"later",later,origin)
            NexusVoiceRetake.verifyScopedEdit(base,edit,1,CancellationSignal())
            val bad=take(editFile,"later",later.dropLast(1)+(1 to listOf(4,6)),origin)
            check(runCatching{NexusVoiceRetake.verifyScopedEdit(base,bad,1,CancellationSignal())}.isFailure)
            val missing=take(editFile,"later",later.dropLast(1)+(0 to listOf(4,5)),origin)
            check(runCatching{NexusVoiceRetake.verifyScopedEdit(base,missing,1,CancellationSignal())}.isFailure)
            val untouched=take(editFile,"later",earlier,JSONObject(origin.toString()).put("deltaFrames",0))
            check(runCatching{NexusVoiceRetake.verifyScopedEdit(base,untouched,1,CancellationSignal())}.isFailure)
        }finally{baseFile.delete();editFile.delete()}
    }

    @Test fun soundCorrectionUsesEditableChoicesAndExactClockNotOnlyTheRenderedWinner(){
        val receipt=JSONObject().put("schema","nexus.sound-arrangement/3").put("revision","revision")
            .put("executable","producer").put("brief","Old melody")
            .put("choices",JSONArray(listOf("A | B","C","A"))).put("bars",12).put("bpm",120).put("beats",4)
        val score=NexusControlAssetWork.readScore(receipt,"revision","producer")
        assertEquals("A | B\nC\nA",score.parts)
        assertEquals(4,score.bars)
        check(runCatching{NexusControlAssetWork.readScore(receipt,"changed","producer")}.isFailure)
        receipt.put("bars",11)
        check(runCatching{NexusControlAssetWork.readScore(receipt,"revision","producer")}.isFailure)
    }
}
