package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusPublicIdentityLeadTest {
    private val p=NexusPublicIdentityLead.Pairing("Q10","Q20")
    private fun entity(type:String,id:String)=JSONObject().put("@type",type).put("sameAs","https://www.wikidata.org/wiki/$id")
    private fun image()=JSONObject().put("@type","ImageObject").put("about",entity("FictionalCharacter","Q20"))
        .put("partOfSeries",entity("TVSeries","Q10"))
    @Test fun exactPublicTypedOnly(){
        assertEquals(p,NexusPublicIdentityLead.extract(listOf(image())))
        assertNull(NexusPublicIdentityLead.extract(listOf(image().put("about",entity("Person","Q20")))))
        assertNull(NexusPublicIdentityLead.extract(listOf(image().put("about",JSONArray(listOf(entity("FictionalCharacter","Q20"),entity("FictionalCharacter","Q21")))))))
        assertNull(NexusPublicIdentityLead.extract(listOf(image(),image())))
        assertNull(NexusPublicIdentityLead.extract(listOf(image().put("partOfSeries","Public title"))))
        assertNull(NexusPublicIdentityLead.extract(listOf(image().put("about",entity("FictionalCharacter","Q20").put("sameAs","https://evil.org/wiki/Q20")))))
        assertNull(NexusPublicIdentityLead.extract(listOf(image().put("about",entity("FictionalCharacter","Q20").put("sameAs","https://www.wikidata.org/wiki/Q20?token=secret")))))
        assertEquals(p,NexusPublicIdentityLead.parse(JSONObject().put(NexusPublicIdentityLead.FIELD,p.json())))
    }
    private fun claim(host:String,id:String,sha:String,raster:String,pair:NexusPublicIdentityLead.Pairing=p)=
        NexusPublicIdentityLead.Claim(pair,host,id,sha,raster)
    @Test fun independentSourcesOnly(){
        val first=claim("abc.org","1","a","a")
        assertNull(NexusPublicIdentityLead.corroborate(listOf(first,claim("abc.org","2","b","b"))))
        assertNull(NexusPublicIdentityLead.corroborate(listOf(first,claim("xyz.org","1","b","b"))))
        assertNull(NexusPublicIdentityLead.corroborate(listOf(first,claim("xyz.org","2","a","b"))))
        assertNull(NexusPublicIdentityLead.corroborate(listOf(first,claim("xyz.org","2","b","a"))))
        val second=claim("xyz.org","2","b","b")
        assertEquals(p,NexusPublicIdentityLead.corroborate(listOf(first,second)))
        assertNull(NexusPublicIdentityLead.corroborate(listOf(first,second,claim("abc.org","3","c","c",NexusPublicIdentityLead.Pairing("Q10","Q30")))))
    }
    @Test fun subdomainAndLocalDoNotInventIndependence(){
        assertEquals("abc.org",NexusPublicIdentityLead.publisher("https://art.abc.org/a"))
        assertEquals("abc.org",NexusPublicIdentityLead.publisher("https://preview.abc.org/b"))
        assertNull(NexusPublicIdentityLead.publisher("http://abc.org/a"))
        assertNull(NexusPublicIdentityLead.publisher("https://127.0.0.1/a"))
        assertNull(NexusPublicIdentityLead.publisher("https://user:pass@abc.org/a"))
    }
}
