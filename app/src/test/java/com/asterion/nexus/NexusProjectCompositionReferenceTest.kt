package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusProjectCompositionReferenceTest {
    private val p=NexusCorpusProtocol
    private val project="00000000-0000-0000-0000-000000000001"
    private fun hash(x:Int)=x.toString(16).padStart(64,'0')
    private fun scene()=JSONObject().put("project",project).put("id","story")
        .put("source",JSONObject().put("profile","E07").put("sha",hash(7)))
        .put("section",1).put("page",0).put("excerpt","Original scene").put("excerptSha",p.digest("Original scene"))
    private fun source(n:Int,profile:String,brief:String="Separate interpretation $n",sha:String=hash(n))=
        NexusProjectVisualReference.source(project,"00000000-0000-0000-0000-00000000000$n",hash(n+20),hash(n+20),hash(n+30),
            JSONObject().put("profile",profile).put("mime","image/png").put("file","output-0.png").put("sha",sha).put("producer",hash(n+40)).put("bytes",100),
            JSONObject().put("location",n).put("sha",sha).put("bytes",100).put("mime","image/png"),brief)
    @Test fun exactIndependentPairHasStableIdentityAndNoOwnerAuthority(){
        val a=source(2,"E01");val b=source(3,"E02")
        val x=NexusProjectCompositionReference.create(scene(),a,b)
        assertEquals(NexusProjectCompositionReference.key(x),NexusProjectCompositionReference.key(NexusProjectCompositionReference.create(scene(),b,a)))
        assertEquals(setOf(hash(2),hash(3)),NexusProjectCompositionReference.roots(x).keys)
        assertFalse(x.getBoolean("ownerSelected"));assertFalse(x.getBoolean("externalAcquisition"))
        assertTrue(NexusProjectCompositionReference.direction(x).contains("without reproducing either image"))
    }
    @Test fun sameImageSameBriefOrSameProducerDomainCannotCorroborate(){
        val a=source(2,"E01")
        for(b in listOf(source(3,"E01"),source(3,"E02",brief=a.getString("brief")),source(3,"E02",sha=hash(2)))){
            assertTrue(runCatching{NexusProjectCompositionReference.create(scene(),a,b)}.isFailure)
        }
    }
    @Test fun alteredRetainedPassageCannotKeepSceneKey(){
        val x=NexusProjectCompositionReference.create(scene(),source(2,"E01"),source(3,"E02"))
        x.getJSONObject("context").put("excerpt","Different scene")
        assertTrue(runCatching{NexusProjectCompositionReference.validate(x)}.isFailure)
    }
}
