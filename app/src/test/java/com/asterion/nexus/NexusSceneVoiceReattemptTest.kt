package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusSceneVoiceReattemptTest {
    private fun actor(id:String,pin:String)=JSONObject().put("definition",JSONObject().put("identity",id))
        .put("sha256",pin.repeat(64)).put("manifest",pin.repeat(64)).put("uri",pin)
    private fun scene(a:JSONObject,b:JSONObject)=JSONObject().put("key","scene").put("project","project")
        .put("turns",JSONArray(listOf(JSONObject().put("text","original exact turn")))).put("actors",JSONArray(listOf(a,b)))
    private fun work(s:JSONObject,phase:String="unfinished")=JSONObject().put("phase",phase).put("id","retained").put("projectSceneDialogue",s)
    @Test fun exactSelectedCorrectiveActorCanRetryOnlySameUnfinishedScene(){
        val prior=work(scene(actor("first","a"),actor("second","b")));val current=scene(actor("first","c"),actor("second","b"))
        val proof=checkNotNull(NexusSceneVoiceReattempt.proof(prior,current){old,next->
            assertEquals("a".repeat(64),old.getString("sha256"));assertEquals("c".repeat(64),next.getString("sha256"));"d".repeat(64)})
        assertTrue(NexusSceneVoiceReattempt.valid(prior,current,proof))
        assertFalse(NexusSceneVoiceReattempt.valid(prior,scene(actor("first","e"),actor("second","b")),proof))
        assertNull(NexusSceneVoiceReattempt.proof(prior,current){_,_->null})
    }
    @Test fun completedWithdrawnOrAlreadyQualifiedSceneCannotBeReplaced(){
        val prior=scene(actor("first","a"),actor("second","b"));val next=scene(actor("first","c"),actor("second","b"))
        for(phase in listOf("finished","withdrawn","workspace"))assertNull(NexusSceneVoiceReattempt.proof(work(prior,phase),next){_,_->"d".repeat(64)})
        assertNull(NexusSceneVoiceReattempt.proof(work(prior).put("originalSceneQualification",JSONObject()),next){_,_->"d".repeat(64)})
    }
    @Test fun unchangedActorSetOrChangedOriginalTurnsCannotCreateRetry(){
        val prior=work(scene(actor("first","a"),actor("second","b")))
        assertNull(NexusSceneVoiceReattempt.proof(prior,prior.getJSONObject("projectSceneDialogue")){_,_->error("unchanged")})
        val changed=scene(actor("first","c"),actor("second","b")).put("turns",JSONArray(listOf(JSONObject().put("text","new turn"))))
        assertNull(NexusSceneVoiceReattempt.proof(prior,changed){_,_->error("unrelated")})
        assertNull(NexusSceneVoiceReattempt.proof(prior,scene(actor("third","c"),actor("second","b"))){_,_->error("different actor")})
    }
}
