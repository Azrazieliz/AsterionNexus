package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11SubjectPolicyTest {
    private fun objective(module:String="Artworks",subject:String="Example",metadata:String="{}",action:String="maintain") =
        NexusDownloadV11Store.Objective("local-monitor",module,subject,listOf("Alternative"),"past+future",action,metadata)
    @Test fun oldBroadAcquisitionBecomesMonitoring() {
        for(module in listOf("Artworks","Cosplays","Porn","Hentai","Audio","3D Assets","Books","Custom")){
            val monitored=NexusDownloadV11SubjectPolicy.normalizedObjective(objective(module))
            assertEquals(NexusDownloadV11SubjectPolicy.MONITOR,monitored.action)
            assertFalse(NexusDownloadV11SubjectPolicy.maintainsSelectedBook(monitored))
        }
        // The separate Games campaign has not been changed.
        assertEquals("maintain",NexusDownloadV11SubjectPolicy.normalizedObjective(objective("Games")).action)
    }
    @Test fun exactVerifiedSelectedBookIntentRetainsCoverage() {
        val retained=objective("Books","Example",JSONObject().put("legacyIntent","maintained-series")
            .put("legacyAccountVerified",true).put("legacyDestinationVerified",true).put("exactWorkUrl","https://publisher.example/book").toString())
        assertTrue(NexusDownloadV11SubjectPolicy.maintainsSelectedBook(retained))
        assertEquals(retained,NexusDownloadV11SubjectPolicy.normalizedObjective(retained))
        assertFalse(NexusDownloadV11SubjectPolicy.maintainsSelectedBook(retained.copy(metadata=JSONObject(retained.metadata)
            .put("legacyDestinationVerified",false).toString())))
    }
    @Test fun tagsDoNotEstablishPersonOrAcquisitionAuthority(){
        val watch=objective(action=NexusDownloadV11SubjectPolicy.MONITOR)
        val tags=JSONObject().put("tags",JSONArray(listOf("Example","Alternative"))).toString()
        assertFalse(NexusDownloadV11SubjectPolicy.matches(watch,"Example post",tags))
        val exact=JSONObject().put("artist","Alternative").toString()
        assertTrue(NexusDownloadV11SubjectPolicy.matches(watch,"Original work",exact))
        // Same credited display name is still an unresolved individual.
        assertFalse(NexusDownloadV11SubjectPolicy.relevance(watch,"Original work",exact))
    }
    @Test fun selectedNumericIdentityAndVerifiedReciprocalAliasesOnly(){
        val links=JSONArray().put(JSONObject().put("url","https://x.com/alias").put("artistId","20").put("evidence","Reciprocal explicit creator profile links"))
            .put(JSONObject().put("url","https://x.com/namesake").put("artistId","30").put("evidence","Unverified name match"))
        val bindings=NexusDownloadV11SubjectPolicy.artistBindings("Pixiv","10",links)
        val watch=objective(metadata=JSONObject().put("subjectKind","person").put("verifiedSubjectBindings",bindings).toString(),
            action=NexusDownloadV11SubjectPolicy.MONITOR)
        fun facts(site:String,id:String)=JSONObject().put("site",site).put("artistId",id).put("artist","Example").toString()
        assertTrue(NexusDownloadV11SubjectPolicy.relevance(watch,"Work",facts("Pixiv","10")))
        assertTrue(NexusDownloadV11SubjectPolicy.relevance(watch,"Work",facts("X","20")))
        assertFalse(NexusDownloadV11SubjectPolicy.matches(watch,"Work",facts("X","10")))
        assertFalse(NexusDownloadV11SubjectPolicy.matches(watch,"Work",facts("X","30")))
    }
}
