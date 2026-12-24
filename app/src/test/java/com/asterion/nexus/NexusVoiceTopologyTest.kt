package com.asterion.nexus

import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoiceTopologyTest {
    @Test fun exactLibraryGraphSharesOnlyCompatibleAcousticParameters(){
        val top=NexusVoiceIntake.library
        val root=listOf(File("src/main/assets"),File("app/src/main/assets")).first{it.exists()}
        val graph=File(root,top.asset).readBytes()
        assertEquals(top.graphBytes,graph.size)
        assertEquals(top.sha,NexusVoiceIntake.hash(graph))
        val target=JSONObject(String(graph,Charsets.UTF_8)).getJSONObject("architecture")
        assertEquals(48000,target.getJSONObject("source").getJSONObject("ownedArchitecture").getInt("sample_rate"))
        val sha="a".repeat(64)
        val course=NexusCreatorCurriculum("4b9b7801-45f1-4851-b2aa-e9fb6befa260","E06","b".repeat(64),1)
        val projection=JSONObject().put("originalSha256",sha).put("observedFrames",48000L).put("observedRate",48000)
            .put("sourceFrames",48000L).put("sourceRate",48000).put("decodedSha256","c".repeat(64))
        course.add(sha){count,emit->course.voiceObserved(sha,48000L,projection,count,{}, {0.125f},emit)}
        val parent=course.request().getJSONObject("proposal").getJSONObject("architecture").getJSONObject("parameters")
        val next=target.getJSONObject("parameters")
        val names=next.keys().asSequence().filter{it.startsWith("parameter/waveform.codec.")||it in setOf(
            "parameter/alignment_features.0.weight","parameter/alignment_features.0.bias",
            "parameter/transcription_context.weight","parameter/transcription_context.bias")}.toList()
        assertEquals(28,names.size)
        for(name in names){
            val old=parent.getJSONObject(name); val new=next.getJSONObject(name)
            assertEquals(name,old.getJSONArray("shape").toString(),new.getJSONArray("shape").toString())
            assertEquals(name,old.get("dtype"),new.get("dtype"))
            assertEquals(name,old.get("trainable"),new.get("trainable"))
        }
        assertTrue(next.length()>names.size)
    }
    @Test fun transitionIsBoundToExactPriorEditionAndCurrentRequest(){
        val baseline=NexusPrivateReviewSource.Binding("integrated","a".repeat(64),"voice","E06","b".repeat(64),"c".repeat(64),640L)
        val p="d".repeat(64); val q="e".repeat(64)
        val row=NexusVoiceTopologyTransition.record(baseline,p,q)
        assertTrue(NexusVoiceTopologyTransition.matches(row,baseline,p,q))
        assertFalse(NexusVoiceTopologyTransition.matches(row,baseline.copy(revision="f".repeat(64)),p,q))
        assertFalse(NexusVoiceTopologyTransition.matches(row,baseline,p,"f".repeat(64)))
        assertFalse(NexusVoiceTopologyTransition.matches(row,baseline,null,q))
    }
}
