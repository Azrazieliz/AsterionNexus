package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature

class NexusNamedRegionSourceTest {
    private val p=NexusCorpusProtocol
    private val issuer="2292584d-8fe1-4efb-8316-59e4ac316e89"
    private val sha="a".repeat(64)
    @Test fun exactExternalPolarityAndAuthority(){
        val key=KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val public=p.hex(key.public.encoded.takeLast(32).toByteArray())
        val trust=JSONObject().put("trustedKeys",JSONObject().put(issuer,JSONArray().put(public)))
        val assertion=JSONObject().put("schema",NexusNamedRegionSource.SCHEMA)
            .put("issuer",issuer).put("epoch",3).put("annotation","https://publisher.org/annotation/1")
            .put("concept","https://ontology.org/concept/7").put("name","Independent region concept")
            .put("definition","Exact independently sourced definition").put("scope","subject")
            .put("originalSha256",sha).put("originalBytes",1234).put("extent",JSONArray(listOf(40,50)))
            .put("bounds",JSONArray(listOf(1,2,10,20))).put("positive",false)
            .put("observation","direct-independent-region-annotation")
        fun sign(body:JSONObject)=JSONObject().put("signed",p.copy(body)).put("publicKey",public)
            .put("signature",p.hex(Signature.getInstance("Ed25519").run{
                initSign(key.private);update(p.utf8(NexusNamedRegionSource.SCHEMA+"\u0000"+p.canonical(body)));sign()
            }))
        val actual=sign(assertion)
        val accepted=assertNotNullClaim(actual,trust)
        assertFalse(accepted.positive)
        assertEquals("https://ontology.org/concept/7",accepted.concept)
        val duplicate=assertNotNullClaim(sign(p.copy(assertion).put("annotation","https://publisher.org/annotation/2")),trust)
        assertNotEquals(accepted.receipt,duplicate.receipt)
        assertTrue(accepted.agreesWith(duplicate))
        assertTrue(duplicate.agreesWith(accepted))
        for(conflict in listOf(p.copy(assertion).put("positive",true),
            p.copy(assertion).put("bounds",JSONArray(listOf(2,2,10,20))),
            p.copy(assertion).put("extent",JSONArray(listOf(41,50))),
            p.copy(assertion).put("name","Different name"),
            p.copy(assertion).put("definition","Different definition"))){
            val different=assertNotNullClaim(sign(conflict),trust)
            assertFalse(accepted.agreesWith(different))
            assertFalse(different.agreesWith(accepted))
        }
        assertNull(NexusNamedRegionSource.verify(actual,trust,"other.org",sha,1234))
        assertNull(NexusNamedRegionSource.verify(actual,trust,"publisher.org","b".repeat(64),1234))
        assertNull(NexusNamedRegionSource.verify(actual,trust,"publisher.org",sha,1235))
        assertNull(NexusNamedRegionSource.verify(actual,JSONObject().put("trustedKeys",JSONObject()),"publisher.org",sha,1234))
        assertNull(NexusNamedRegionSource.verify(actual,p.copy(trust).put("revokedKeys",JSONArray().put(public)),"publisher.org",sha,1234))
        assertNull(NexusNamedRegionSource.verify(actual,p.copy(trust).put("minimumEpochs",JSONObject().put(issuer,4)),"publisher.org",sha,1234))
        val mutated=p.copy(actual).apply{getJSONObject("signed").put("positive",true)}
        assertNull(NexusNamedRegionSource.verify(mutated,trust,"publisher.org",sha,1234))
        assertNull(NexusNamedRegionSource.verify(sign(p.copy(assertion).apply{remove("positive")}),trust,"publisher.org",sha,1234))
        assertNull(NexusNamedRegionSource.verify(sign(p.copy(assertion).put("bounds",JSONArray(listOf(0,0,50,40)))),trust,"publisher.org",sha,1234))
        val source=JSONObject().put("@type","ImageObject").put("subjectOf",JSONArray().put(actual))
        assertEquals(1,NexusNamedRegionSource.extract(listOf(source))?.length())
        assertNull(NexusNamedRegionSource.extract(listOf(JSONObject().put("@type","ImageObject").put("keywords","Independent region concept"))))
    }
    private fun assertNotNullClaim(actual:JSONObject,trust:JSONObject):NexusNamedRegionSource.Claim{
        val claim=NexusNamedRegionSource.verify(actual,trust,"publisher.org",sha,1234)
        assertNotNull(claim)
        return checkNotNull(claim)
    }
}
