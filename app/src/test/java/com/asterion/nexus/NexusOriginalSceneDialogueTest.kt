package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusOriginalSceneDialogueTest {
    private val p=NexusCorpusProtocol
    private val scene=NexusOriginalSceneDialogue
    private val project="10000000-0000-0000-0000-000000000001"
    private val story="10000000-0000-0000-0000-000000000002"
    private val source=JSONObject().put("profile","E07").put("sha",p.digest("source"))
    private fun turn(n:Int,speaker:String,start:Int,scope:String="scene",section:Int=1):JSONObject{
        val word="Utterance $n.";val span="$speaker: $word";val parser=p.digest("parser")
        val identity=NexusOriginalNarrativeSpeaker.identity(project,speaker,scope)
        val actor=JSONObject().put("identityKey",identity).put("speaker",speaker).put("scope",scope).put("parser",parser)
            .put("namespace","20000000-0000-0000-0000-${n.toString().padStart(12,'0')}")
            .put("revision",p.digest("revision")).put("manifest",p.digest("character manifest $n")).put("sha256",p.digest("character $n"))
        val range=JSONArray().put(start).put(start+span.codePointCount(0,span.length))
        val quote=JSONObject().put("commitment","quoted").put("speaker",speaker).put("atom",JSONObject().put("scope",scope))
            .put("span",range).put("spanSha256",p.digest(span))
        val key=p.digest(JSONObject().put("project",project).put("source",source.getString("sha")).put("section",section)
            .put("span",range).put("spanSha256",p.digest(span)).put("identity",identity))
        val narrative=JSONObject().put("schema",NexusOriginalNarrativeSpeaker.SCHEMA).put("project",project).put("storyWork",story)
            .put("source",source).put("receiptSha256",p.digest("story receipt")).put("section",section).put("quote",quote).put("span",span)
            .put("literal",word).put("literalSha256",p.digest(word)).put("utteranceKey",key).put("character",actor)
            .put("assertedIdentityWitness",p.digest("assertion $n")).put("ownerAccepted",false).put("independentIdentityAccepted",false)
        return JSONObject().put("narrative",narrative).put("work","30000000-0000-0000-0000-${n.toString().padStart(12,'0')}")
            .put("source",JSONObject().put("profile","E06").put("sha",p.digest("wave $n"))).put("receiptSha256",p.digest("voice receipt $n"))
            .put("voiceDefinition",NexusOriginalArtistVoice.characterIdentity(project,narrative)).put("frames",8000).put("independentIdentityAccepted",false)
    }
    private fun actor(turn:JSONObject)=JSONObject().put("definition",turn.getJSONObject("voiceDefinition"))
        .put("uri","content://exact-k05/${turn.getString("work")}").put("sha256",p.digest(turn.getString("work")))
        .put("manifest",p.digest("manifest ${turn.getString("work")}"))
    @Test fun exactSceneOrdersActualNativeSpansNotFreeLabels(){
        val a=turn(1,"Mira",0);val b=turn(2,"Ivo",30)
        val selected=scene.make(listOf(b,a),listOf(actor(b),actor(a)))
        assertEquals("Mira: Utterance 1.\nIvo: Utterance 2.",scene.script(selected))
        assertEquals(scene.keyFor(listOf(b.getJSONObject("narrative"),a.getJSONObject("narrative"))),selected.getString("key"))
        assertFalse(selected.getBoolean("completeSceneClaim"));assertFalse(selected.getBoolean("independentIdentityAccepted"))
        assertThrows(IllegalArgumentException::class.java){scene.make(listOf(a,b),listOf(actor(a),actor(b).put("sha256",actor(a).getString("sha256"))))}
    }
    @Test fun distinctSceneScopeSectionOrOverlappingClaimsNeverMerged(){
        val a=turn(1,"Mira",0);val b=turn(2,"Ivo",30,"other")
        val c=turn(3,"Ivo",30,section=2);val d=turn(4,"Ivo",2)
        for(other in listOf(b,c,d))assertThrows(IllegalArgumentException::class.java){scene.make(listOf(a,other),listOf(actor(a),actor(other)))}
    }
}
