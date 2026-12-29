package com.asterion.nexus

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class NexusOriginalNarrativeSpeakerTest {
    @get:Rule val folder=TemporaryFolder()
    private val p=NexusCorpusProtocol
    private val narrator=NexusOriginalNarrativeSpeaker
    private val project="10000000-0000-0000-0000-000000000001"
    private val work="10000000-0000-0000-0000-000000000002"
    private val namespace="10000000-0000-0000-0000-000000000003"
    private fun quote(span:String,speaker:String,scope:String,a:Int=0)=JSONObject().put("commitment","quoted").put("speaker",speaker)
        .put("atom",JSONObject().put("scope",scope)).put("span",JSONArray().put(a).put(a+span.codePointCount(0,span.length)))
        .put("spanSha256",p.digest(span))
    private fun utterance(speaker:String,scope:String,text:String,section:Int=1):JSONObject{
        val span="$speaker: $text";val claim=quote(span,speaker,scope);val sha=p.digest("story")
        val key=narrator.identity(project,speaker,scope)
        val actor=JSONObject().put("identityKey",key).put("speaker",speaker).put("scope",scope).put("parser",p.digest("parser"))
            .put("namespace",namespace).put("revision",p.digest("revision")).put("sha256",p.digest("character")).put("manifest",p.digest("manifest"))
        val id=p.digest(JSONObject().put("project",project).put("source",sha).put("section",section).put("span",claim.getJSONArray("span"))
            .put("spanSha256",claim.getString("spanSha256")).put("identity",key))
        return JSONObject().put("schema",narrator.SCHEMA).put("project",project).put("storyWork",work)
            .put("source",JSONObject().put("profile","E07").put("sha",sha)).put("receiptSha256",p.digest("receipt"))
            .put("section",section).put("quote",claim).put("span",span).put("literal",text).put("literalSha256",p.digest(text))
            .put("utteranceKey",id).put("character",actor).put("assertedIdentityWitness",p.digest("assertion"))
            .put("ownerAccepted",false).put("independentIdentityAccepted",false)
    }
    @Test fun exactQuoteNotIndirectOrUnattributedLabel(){
        assertEquals("I found it.",narrator.direct("Mira: I found it.","Mira"))
        assertEquals("I found it.",narrator.direct("“I found it.”","Mira"))
        assertNull(narrator.direct("Mira said she found it.","Mira"))
        assertNull(narrator.direct("Mira: I found it.","Ivo"))
        assertNull(narrator.direct("Mira: A said \"I found it.\"","Mira"))
        val file=folder.newFile();val prefix="🙂\n";val exact="“見つけた。”";val rest="\nNarration."
        val section=prefix+exact+rest;file.writeBytes(p.utf8("before\n"+section+"\nafter"))
        val part=E04Writing.Passage(1,p.utf8("before\n").size.toLong(),p.utf8(section).size.toLong(),p.digest(section),true)
        assertEquals(exact,narrator.literal(file,part,quote(exact,"Mira","scene",prefix.codePointCount(0,prefix.length)),{}))
        assertThrows(IllegalArgumentException::class.java){narrator.literal(file,part,quote(exact,"Mira","scene",1),{})}
    }
    @Test fun sameExactCharacterPersistsAcrossUtterancesWithoutMergingNamesakes(){
        val a=utterance("Mira","city","First.");val b=utterance("Mira","city","Second.",2)
        val c=utterance("Mira","different-scope","First.");val d=utterance("Ivo","city","First.")
        val voice=NexusOriginalArtistVoice
        val first=voice.characterIdentity(project,a)
        assertTrue(p.same(first,voice.characterIdentity(project,b)))
        assertNotEquals(first.getString("identity"),voice.characterIdentity(project,c).getString("identity"))
        assertNotEquals(first.getString("identity"),voice.characterIdentity(project,d).getString("identity"))
        assertFalse(first.getBoolean("independentIdentityAccepted"))
        assertThrows(IllegalArgumentException::class.java){narrator.validate(a.put("literal","changed"))}
    }
}
