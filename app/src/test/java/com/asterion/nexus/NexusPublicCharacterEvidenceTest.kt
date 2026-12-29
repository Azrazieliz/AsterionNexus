package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import java.security.MessageDigest

class NexusPublicCharacterEvidenceTest {
    private val hash="a".repeat(64)
    private fun source()=JSONObject().put("provider","wikidata").put("work","Q10").put("character","Q20")
        .put("relationship","P674").put("responseSha256",hash).put("labelSha256",hash)
    private fun match()=JSONObject().put("taxonomyNamespace","10000000-1000-4000-8000-100000000000")
        .put("series",JSONObject().put("canonicalId","SE1").put("canonicalName","Series").put("lifecycle","active")
            .put("livingRosterSource",JSONObject().put("provider","wikidata").put("work","Q10")))
        .put("character",JSONObject().put("canonicalId","CH2").put("canonicalName","Character").put("lifecycle","active").put("sourceRecord",source()))
    @Test fun exactPublicBindingAndWatchRejectPrivateNamesAndConflicts(){
        val binding=checkNotNull(NexusPublicCharacterEvidence.binding(match()))
        assertEquals("Q20",binding.external)
        val watch=JSONObject().put("id",hash).put("writer","writer").put("canonicalSeries","SE1").put("sourceItem","Q10").put("enabled",true)
        assertEquals(hash,NexusPublicCharacterEvidence.matchingWatch(binding,"writer",listOf(watch)))
        assertNull(NexusPublicCharacterEvidence.matchingWatch(binding,"other",listOf(watch)))
        assertNull(NexusPublicCharacterEvidence.matchingWatch(binding,"writer",listOf(watch.put("enabled",false))))
        val wrong=match().also{it.getJSONObject("character").getJSONObject("sourceRecord").put("work","Q99")}
        assertNull(NexusPublicCharacterEvidence.binding(wrong))
        val private=match().also{it.getJSONObject("character").remove("sourceRecord")}
        assertNull(NexusPublicCharacterEvidence.binding(private))
        val legacy=match().also{it.getJSONObject("character").remove("sourceRecord")
            it.getJSONObject("character").put("evidence",org.json.JSONArray().put("wikidata-roster:Q10:Q20"))}
        assertEquals("Q20",NexusPublicCharacterEvidence.binding(legacy)?.external)
        legacy.getJSONObject("character").getJSONArray("evidence").put("wikidata-roster:Q10:Q99")
        assertNull(NexusPublicCharacterEvidence.binding(legacy))
        val linked=match().also{it.getJSONObject("character").put("character",JSONObject().put("namespace","already"))}
        assertNull(NexusPublicCharacterEvidence.binding(linked))
        val corrected=match().also{it.getJSONObject("character").put("associationStatus","conflicted")}
        assertNull(NexusPublicCharacterEvidence.binding(corrected))
    }
    @Test fun comparesExactProviderDigestNotJustExtent(){
        val bytes=MessageDigest.getInstance("SHA-1").digest("actual-original".toByteArray())
        val n=BigInteger(1,bytes)
        assertTrue(NexusPublicCharacterEvidence.sameSha1(n.toString(16).padStart(40,'0'),bytes))
        assertTrue(NexusPublicCharacterEvidence.sameSha1(n.toString(36).padStart(31,'0'),bytes))
        assertFalse(NexusPublicCharacterEvidence.sameSha1("0".repeat(40),bytes))
        assertFalse(NexusPublicCharacterEvidence.sameSha1("x",bytes))
    }
    @Test fun decodedDuplicateIsNotAnIndependentView(){
        val left=buildString{repeat(32){repeat(32){x->append(if(x<16)"000000ff" else "ffffffff")}}}
        val top=buildString{repeat(32){y->repeat(32){append(if(y<16)"000000ff" else "ffffffff")}}}
        assertFalse(NexusPublicCharacterEvidence.distinct(left,left))
        assertTrue(NexusPublicCharacterEvidence.distinct(left,top))
    }
    @Test fun structuralObjectIsNotAnAcquiredImageObservation(){
        val scope=JSONObject().put("parentRegionId",JSONObject.NULL).put("sourceWidth",100).put("sourceHeight",200)
            .put("encodedRasterRect",org.json.JSONArray(listOf(0,0,100,200)))
        val row=JSONObject().put("scope",scope).put("complete",true).put("operation","interpret/image")
            .put("inputSha256",hash).put("outputSha256",hash).put("alternatives",org.json.JSONArray().put(JSONObject().put("observed",true)))
        val report=JSONObject().put("schema","nexus.creator-acquired-observation/1").put("sourceSha256",hash)
            .put("producerRevision","revision").put("modality","image").put("independentlyAccepted",false)
            .put("claimsCanonicalTruth",false).put("windows",org.json.JSONArray().put(row))
        assertTrue(NexusPublicCharacterEvidence.wholeObservation(report,hash,"revision",100,200))
        row.put("complete",false)
        assertFalse(NexusPublicCharacterEvidence.wholeObservation(report,hash,"revision",100,200))
        row.put("complete",true);scope.put("parentRegionId","crop")
        assertFalse(NexusPublicCharacterEvidence.wholeObservation(report,hash,"revision",100,200))
    }
    @Test fun directAndReverseCurrentMembershipRequireExactEntity(){
        fun claim(property:String,id:String)=JSONObject("""{"rank":"normal","mainsnak":{"property":"$property","snaktype":"value","datavalue":{"type":"wikibase-entityid","value":{"entity-type":"item","id":"$id"}}}}""")
        val direct=JSONObject().put("entities",JSONObject().put("Q10",JSONObject().put("id","Q10").put("claims",JSONObject().put("P674",org.json.JSONArray().put(claim("P674","Q20"))))))
        val reverse=JSONObject().put("entities",JSONObject().put("Q20",JSONObject().put("id","Q20").put("claims",JSONObject().put("P1441",org.json.JSONArray().put(claim("P1441","Q10"))))))
        assertTrue(NexusK07Wikidata.exactMembership(direct,hash,"Q10","Q20","P674"))
        assertTrue(NexusK07Wikidata.exactMembership(reverse,hash,"Q10","Q20","P1441"))
        assertFalse(NexusK07Wikidata.exactMembership(direct,hash,"Q99","Q20","P674"))
        assertFalse(NexusK07Wikidata.exactMembership(reverse,hash,"Q99","Q20","P1441"))
    }
}
