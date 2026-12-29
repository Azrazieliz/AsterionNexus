package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusOriginalDuetTest {
    private val p=NexusCorpusProtocol
    private val duet=NexusOriginalDuet
    private val project="10000000-0000-0000-0000-000000000001"
    private val story="10000000-0000-0000-0000-000000000002"
    private val source=JSONObject().put("profile","E07").put("sha",p.digest("source"))
    private fun turn(n:Int,speaker:String,start:Int):JSONObject{
        val word="Utterance $n.";val span="$speaker: $word";val parser=p.digest("parser");val scope="scene"
        val identity=NexusOriginalNarrativeSpeaker.identity(project,speaker,scope)
        val actor=JSONObject().put("identityKey",identity).put("speaker",speaker).put("scope",scope).put("parser",parser)
            .put("namespace","20000000-0000-0000-0000-${n.toString().padStart(12,'0')}")
            .put("revision",p.digest("revision")).put("manifest",p.digest("character manifest $n")).put("sha256",p.digest("character $n"))
        val range=JSONArray().put(start).put(start+span.codePointCount(0,span.length))
        val quote=JSONObject().put("commitment","quoted").put("speaker",speaker).put("atom",JSONObject().put("scope",scope))
            .put("span",range).put("spanSha256",p.digest(span))
        val key=p.digest(JSONObject().put("project",project).put("source",source.getString("sha")).put("section",1)
            .put("span",range).put("spanSha256",p.digest(span)).put("identity",identity))
        val nrow=JSONObject().put("schema",NexusOriginalNarrativeSpeaker.SCHEMA).put("project",project).put("storyWork",story)
            .put("source",source).put("receiptSha256",p.digest("story receipt")).put("section",1).put("quote",quote).put("span",span)
            .put("literal",word).put("literalSha256",p.digest(word)).put("utteranceKey",key).put("character",actor)
            .put("assertedIdentityWitness",p.digest("assertion $n")).put("ownerAccepted",false).put("independentIdentityAccepted",false)
        return JSONObject().put("narrative",nrow).put("work","30000000-0000-0000-0000-${n.toString().padStart(12,'0')}")
            .put("source",JSONObject().put("profile","E06").put("sha",p.digest("wave $n"))).put("receiptSha256",p.digest("voice receipt $n"))
            .put("voiceDefinition",NexusOriginalArtistVoice.characterIdentity(project,nrow)).put("frames",8000).put("independentIdentityAccepted",false)
    }
    private fun actor(turn:JSONObject)=JSONObject().put("definition",turn.getJSONObject("voiceDefinition"))
        .put("uri","content://exact-k05/${turn.getString("work")}").put("sha256",p.digest(turn.getString("work")))
        .put("manifest",p.digest("manifest ${turn.getString("work")}"))
    private fun proof():JSONObject{
        val a=turn(1,"Mira",0);val b=turn(2,"Ivo",30)
        val scene=NexusOriginalSceneDialogue.make(listOf(a,b),listOf(actor(a),actor(b)))
        val writer=NexusPrivateReviewSource.Binding("integrated",p.digest("writer"),story,"E07",p.digest("writer rev"),p.digest("writer"),123)
        val text="Musical identity: Original trial\nIdentity character: Gentle answer\nTempo BPM: 90\nBeats per bar: 4\nBars: 4\nPart: lead\nPart: response\nVoice A: first\nVoice B: second\nVoice A: third"
        val receipt=JSONObject().put("schema","asterion.writing-section/1").put("revision",writer.revision).put("namespace",writer.namespace)
            .put("complete",true).put("canonicalWrite",false).put("qualityAccepted",false).put("operationDigest",p.digest("operation"))
            .put("capturedSha256",p.digest("capture")).put("text",text).put("literalSha256",p.digest(text))
        return duet.proof(scene,receipt,writer)
    }
    @Test fun explicitJointRoleAssignmentDoesNotAcceptCopiedParts(){
        val proof=proof();assertEquals("first\nsecond\nthird",proof.getString("lyrics"))
        assertEquals("Voice A: first\nVoice B: second\nVoice A: third",proof.getString("script"))
        assertFalse(proof.getBoolean("simultaneousHarmony"))
        val literal=proof.getJSONObject("writer").getJSONObject("receipt").getString("text")
        assertThrows(IllegalArgumentException::class.java){duet.assigned(literal.replace("Voice B: second","Voice A: second"))}
        assertThrows(IllegalArgumentException::class.java){duet.assigned(literal+"\nUnassigned words") }
        assertThrows(IllegalArgumentException::class.java){duet.validate(proof.put("lyrics","first\nthird"))}
    }
    @Test fun exactJointFormBindsDisjointNativePhraseEventsToRoles(){
        val proof=proof();val pin=NexusPrivateReviewSource.Binding("integrated",p.digest("voice"),story,"E06",p.digest("voice rev"),p.digest("voice"),123)
        val formPolicy="asterion.voice-original-form-continuity/1";var prior:Any=JSONObject.NULL
        val entries=JSONArray();val bindings=JSONArray()
        for((i,word) in listOf("first","second","third").withIndex()){
            // Structural fixture of a single low-level score event, not an actual composed song or a native output claim.
            val entry=JSONObject().put("text",word).put("policy",NexusOriginalSingingPlan.POLICY).put("revision",pin.revision)
                .put("independentOriginalityAccepted",false).put("independentMusicalQualityAccepted",false).put("sampleRate",8000)
                .put("notes",JSONArray().put(JSONObject().put("frequency_hz",100.0).put("samples",80)))
                .put("phones",JSONArray().put(1)).put("language","en").put("frames",80)
                .put("originalScore",JSONObject().put("kind","singing")).put("alignment",JSONObject().put("segments",JSONArray().put(JSONObject())))
                .put("scoreConditioningPolicy","asterion.voice-source-score-conditioned-performance/1")
            val request=JSONObject().put("method","nativeVoicePhrase").put("expected",pin.revision).put("mode","plan-singing").put("text",word)
                .put("instruction",duet.instruction(proof,i)).put("originalForm",JSONObject().put("policy",formPolicy).put("ordinal",i).put("previous",prior))
            val next=JSONObject().put("digest",p.digest("form $i")).put("body",JSONObject().put("policy",formPolicy).put("revision",pin.revision)
                .put("through",i+1).put("summary",JSONArray(listOf(0,0,0,0))))
            entry.put("originalForm",JSONObject().put("policy",formPolicy).put("ordinal",i).put("previous",prior).put("next",next)
                .put("claimsIndependentMusicalQuality",false).put("nativeScoreCandidate",0).put("alignmentCandidatesTried",1)
                .put("meanTokenNll",0.1).put("continuityPrior",0.1));prior=next
            entries.put(entry);bindings.put(duet.binding(proof,i,request,entry))
        }
        val joint=JSONObject().put("schema","nexus.original-singing-plan/1").put("policy",NexusOriginalSingingPlan.POLICY).put("producer",pin.sha)
            .put("revision",pin.revision).put("scriptDigest",p.digest(proof.getString("lyrics"))).put("phrases",entries).put("originalFormPolicy",formPolicy)
            .put("duetPolicy",duet.SCORE).put("duetSource",p.digest(proof)).put("duetRoleBindings",bindings)
        val score=duet.score(proof,joint.toString(),pin)
        assertEquals(listOf("Voice A","Voice B","Voice A"),score.parts.map{it.speaker})
        assertEquals(3,score.plan.rows.size)
        bindings.getJSONObject(1).put("role","Voice A")
        assertThrows(IllegalArgumentException::class.java){duet.score(proof,joint.toString(),pin)}
    }
}
