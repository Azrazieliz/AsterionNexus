package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusRetiredDiagnosisRetryTest {
    private val policy=NexusRetiredDiagnosisRetry
    private val a="a".repeat(64)
    private val b="b".repeat(64)
    private fun envelope(trial:String):JSONObject{
        val result=JSONObject().put("schema","asterion.learning-diagnosis-result/1").put("profile","E03")
            .put("baseline","old").put("candidate","trial").put("baselineSha256","c".repeat(64)).put("candidateSha256",trial)
            .put("contractDigest","d".repeat(64)).put("findings",JSONArray()).put("unknowns",JSONArray()).put("actions",JSONArray())
            .put("qualificationRequired",true).put("published",false)
        val checked=JSONObject(result.toString()).put("schema","asterion.verified-learning-diagnosis/1").put("issuer","reviewer")
            .put("namespace","producer").put("diagnosisDigest","e".repeat(64)).put("reviewDigest","f".repeat(64))
        fun signed(domain:String,body:JSONObject)=JSONObject().put("issuer","reviewer").put("domain",domain)
            .put("digest","1".repeat(64)).put("proof",JSONObject().put("publicKey","key")).put("body",body)
        val review=signed("independent-review",JSONObject().put("diagnosis",result))
        val body=JSONObject().put("schema","asterion.learning-diagnosis/1").put("namespace","producer").put("profile","E03")
            .put("reviewDigest",checked.getString("reviewDigest")).put("contractDigest",checked.getString("contractDigest"))
            .put("review",review).put("result",result)
        return JSONObject().put("verification",checked).put("envelope",signed("learning-diagnosis",body))
    }
    private fun inspect(trial:String,retained:Boolean=true,live:Boolean=false,load:()->JSONObject?,authorized:Boolean=true)=
        policy.inspect("E03",trial,retained,live,load,{a,b->NexusCorpusProtocol.canonical(a)==NexusCorpusProtocol.canonical(b)}){require(authorized)}
    @Test fun restoredAfterCursorDoesNotRequireReplayOfOtherHistory(){
        val records=mutableMapOf<String,JSONObject>(b to envelope(b));val admitted=linkedSetOf<String>()
        val missing=mutableSetOf<String>();var cursor=0;val reopened=mutableListOf<String>()
        fun observe(id:String){when(inspect(id,load={reopened+=id;records[id]?:throw IllegalStateException("damaged")})){
            is NexusRetiredDiagnosisRetry.Result.Verified->{admitted+=id;missing-=id}
            is NexusRetiredDiagnosisRetry.Result.Held->missing+=id
        }}
        for(id in listOf(a,b)){observe(id);cursor++}
        assertEquals(2,cursor);assertEquals(setOf(b),admitted);assertEquals(setOf(a),missing)
        records[a]=envelope(a)
        missing.toList().forEach(::observe)
        assertEquals(2,cursor);assertEquals(setOf(b,a),admitted);assertTrue(missing.isEmpty());assertEquals(listOf(a,b,a),reopened)
        observe(a);assertEquals(2,admitted.size) // observer's exact event uniqueness
    }
    @Test fun missingAuthorityAndMembershipAreNotVerified(){
        val held=NexusRetiredDiagnosisRetry.Result.Held::class.java
        fun state(result:NexusRetiredDiagnosisRetry.Result)=held.cast(result).state
        assertEquals(NexusRetiredDiagnosisRetry.State.MISSING,state(inspect(a,load={null})))
        assertEquals(NexusRetiredDiagnosisRetry.State.AUTHORITY_HELD,state(inspect(a,load={envelope(a)},authorized=false)))
        assertEquals(NexusRetiredDiagnosisRetry.State.NOT_RETAINED,state(inspect(a,retained=false,load={error("no read")})))
        assertEquals(NexusRetiredDiagnosisRetry.State.LIVE,state(inspect(a,live=true,load={error("no read")})))
        assertEquals(NexusRetiredDiagnosisRetry.State.UNREADABLE,state(inspect(a,load={envelope(b)})))
    }
    @Test fun changedVerificationDoesNotBecomeHistoricalEvidence(){
        val modified=envelope(a)
        modified.getJSONObject("verification").put("findings",JSONArray().put(JSONObject().put("kind","fabricated")))
        val r=inspect(a,load={modified}) as NexusRetiredDiagnosisRetry.Result.Held
        assertEquals(NexusRetiredDiagnosisRetry.State.UNREADABLE,r.state)
    }
    @Test fun backoffIsBoundedButNeverImmediate(){
        val first=policy.defer(100,0);assertEquals(60_100L,first.nextRetry);assertEquals(1,first.attempts)
        val second=policy.defer(100,first.attempts);assertTrue(second.nextRetry>first.nextRetry)
        assertEquals(100+6*60*60_000L,policy.defer(100,Int.MAX_VALUE).nextRetry)
        assertEquals(Int.MAX_VALUE,policy.defer(100,Int.MAX_VALUE).attempts)
        assertEquals(Long.MAX_VALUE,policy.defer(Long.MAX_VALUE-1,5).nextRetry)
    }
}
