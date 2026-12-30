package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Eligibility and grouping tests, not evidence a native creation finished. */
class NexusObservedKnowledgeDiscoveryTest {
    private val source="a".repeat(64)
    private val output="b".repeat(64)
    private val receipt="c".repeat(64)
    private val producer="d".repeat(64)
    private val id="10477ad4-c0bf-4cce-b23d-22e93165989a"
    private val first="8c8fdb77-2086-4a9e-9ef7-615370ac42f1"
    private val second="dad22c1b-c479-4bb5-bb97-fd131ef997b1"
    private fun row(profile:String,native:JSONObject,mime:String="image/png")=JSONObject()
        .put("id",id).put("profile",profile).put("executableSha256",producer).put("nativeResult",native)
        .put("files",JSONArray().put(JSONObject().put("mime",mime).put("sha256",output)))
    private fun credit(name:String,role:String="vocals",artist:String="performer-1")=JSONObject()
        .put("name",name).put("role",role).put("id",artist)
    @Test fun soleExactVocalAttributionRequired(){
        val data=JSONObject().put("recordingReadback",JSONObject().put("artist","Example Artist"))
            .put("preferenceContext",JSONObject().put("metadata",JSONObject().put("audioCreditScope","recording").put("credits",JSONArray().put(credit("Example Artist"))) ))
        val exact=NexusObservedArtistDiscovery.credit(data,"publisher:example.test")
        assertNotNull(exact)
        assertEquals("Example Artist",exact!!.name)
        assertNull(NexusObservedArtistDiscovery.credit(data,""))
        assertNotEquals(exact.identity,NexusObservedArtistDiscovery.credit(data,"publisher:other.test")!!.identity)
        val credits=data.getJSONObject("preferenceContext").getJSONObject("metadata").getJSONArray("credits")
        credits.put(credit("Someone Else","vocals","performer-2"))
        assertNull(NexusObservedArtistDiscovery.credit(data,"publisher:example.test"))
        credits.remove(1)
        data.getJSONObject("recordingReadback").put("artist","Other credit")
        assertNull(NexusObservedArtistDiscovery.credit(data,"publisher:example.test"))
    }
    @Test fun distinctRecordingsNeedActualPublisherIdentityNotTranscodes(){
        val metadata=JSONObject().put("audioCreditScope","recording").put("recordingId","real-recording")
        val raw=JSONObject().put("preferenceContext",JSONObject().put("metadata",metadata))
        assertNull(NexusObservedArtistDiscovery.recordingIdentity(raw))
        metadata.put("recordingIdentityEvidence","source-member")
        assertNull(NexusObservedArtistDiscovery.recordingIdentity(raw))
        metadata.put("recordingIdentityEvidence","publisher-declared")
        assertEquals("real-recording",NexusObservedArtistDiscovery.recordingIdentity(raw))
        raw.put("recordingId","other")
        assertNull(NexusObservedArtistDiscovery.recordingIdentity(raw))
        raw.remove("recordingId")
        metadata.put("audioCreditScope","release")
        assertNull(NexusObservedArtistDiscovery.recordingIdentity(raw))
    }
    @Test fun methodologyRequiresActualProtectedPixelReadback(){
        val observed=JSONObject().put("kind","selective-transformation").put("coverage","complete-original-pixels")
            .put("referenceFidelityUsed",true).put("protectedPixels",2000).put("changedProtectedPixels",0)
            .put("editablePixels",300).put("meanEditableChange",.1).put("sourceSha256",source)
        val native=JSONObject().put("brief","Change one selected feature").put("review",JSONObject().put("regime",observed))
        val first=NexusObservedKnowledgeDiscovery.candidate(row("E01",native),receipt)
        assertEquals("K02",first?.profile)
        observed.put("sourceSha256","e".repeat(64))
        val next=NexusObservedKnowledgeDiscovery.candidate(row("E01",native),receipt)
        assertEquals(first?.group,next?.group)
        assertNotEquals(first?.distinct,next?.distinct)
        observed.put("changedProtectedPixels",1)
        assertNull(NexusObservedKnowledgeDiscovery.candidate(row("E01",native),receipt))
    }
    @Test fun sharedFreeBriefCannotNominateKnowledgeEvenAcrossExactCharacterIdentities(){
        val native=JSONObject().put("brief","Flat ink treatment").put("artworkPlan",JSONObject())
        fun knowledge(ns:String,profile:String)=JSONObject().put("profile",profile).put("namespace",ns)
            .put("revision",source).put("sha256",receipt)
        native.put("knowledge",JSONArray().put(knowledge(first,"K01")))
        val one=NexusObservedKnowledgeDiscovery.candidate(row("E01",native),receipt)
        native.put("knowledge",JSONArray().put(knowledge(second,"K01")))
        val two=NexusObservedKnowledgeDiscovery.candidate(row("E01",native),receipt)
        // Different signed Character pins do not establish an intended
        // Style identity or independently sourced K04 reference roster.
        assertNull(one);assertNull(two)
        native.getJSONArray("knowledge").put(knowledge(first,"K04"))
        assertNull(NexusObservedKnowledgeDiscovery.candidate(row("E01",native),receipt))
    }
    @Test fun motionOnlyUsesCompleteObservedLoop(){
        val native=JSONObject().put("studioLoop",true).put("exactTiming",true).put("frames",12).put("fps",24)
            .put("shotEvidence",JSONArray().put(JSONObject())).put("coverageGaps",0)
        val evidence=NexusObservedKnowledgeDiscovery.candidate(row("E04",native,"image/apng"),receipt)
        assertEquals("K06",evidence?.profile)
        native.put("coverageGaps",1)
        assertNull(NexusObservedKnowledgeDiscovery.candidate(row("E04",native,"image/apng"),receipt))
        native.put("coverageGaps",0).put("studioLoop",false)
        assertNull(NexusObservedKnowledgeDiscovery.candidate(row("E04",native,"image/apng"),receipt))
    }
}
