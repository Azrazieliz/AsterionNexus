package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Canonical parsing and denials only; these strings grant no authority
 * and are never signed, enrolled, persisted or sent to a runtime. */
class NexusGenesisPairTest{
    private val p=NexusCorpusProtocol
    private val target="f0000000-0000-4000-8000-000000000001"
    private val resolver="10000000-0000-4000-8000-000000000002"
    private fun member(job:String,profile:String)=JSONObject().put("job",job).put("profile",profile)
        .put("requestSha256",p.digest("request:$job")).put("checkpointSha256",p.digest("checkpoint:$job"))
        .put("modelRevision",p.digest("model:$job")).put("selectorDigest",p.digest("selector:$job"))
        .put("approvalBinding",p.digest("common evidence batch"))
    private fun selection()=JSONObject().put("schema","asterion.initial-native-resolver-pair/1")
        .put("hostSpkiPin",p.digest("host")).put("operatorSpkiPin",p.digest("operator"))
        .put("notBeforeUtcMs",200).put("expiresAtUtcMs",500)
        .put("target",member(target,"E05")).put("resolver",member(resolver,"E07"))
    private fun parse(row:JSONObject,now:Long=250):NexusGenesisPair{
        val raw=p.canonical(row)
        return NexusGenesisPair.parse(raw,p.digest(raw),now)
    }
    private val namespace="b0000000-0000-4000-8000-000000000003"
    private fun lowering()=selection().put("schema","asterion.initial-native-genesis-pair-lowering/1")
        .put("namespace",namespace).put("authorityEpoch",0).put("maximumSourceBytes",8L shl 30)
        .put("heldOutSha256",JSONArray().put("1".repeat(64)).put("2".repeat(64)))
    private fun parseLower(row:JSONObject,now:Long=250):NexusGenesisPair{
        val raw=p.canonical(row)
        return NexusGenesisPair.parseLowering(raw,p.digest(raw),now)
    }

    @Test fun creatorRequiresASeparateLiveCanonicalScopeAndNeverFallsThrough(){
        fun scope()=lowering().put("schema","asterion.initial-native-genesis-creator-lowering/1")
            .put("target",member(target,"E09")).put("creatorGateSha256",p.digest("gate"))
        fun parseCreator(row:JSONObject,now:Long=250):NexusGenesisPair{
            val raw=p.canonical(row).replace("\\/","/")
            return NexusGenesisPair.parseCreator(raw,p.digest(raw),now)
        }
        val q=parseCreator(scope())
        assertEquals("E09",q.target.profile)
        assertEquals("E07",q.resolver.profile)
        assertEquals(p.digest("gate"),requireNotNull(q.lowering).creatorGateSha256)
        assertTrue(runCatching{parseLower(scope())}.isFailure)
        assertTrue(runCatching{parseCreator(lowering())}.isFailure)
        assertTrue(runCatching{parseCreator(scope(),500)}.isFailure)
        for(change in listOf<(JSONObject)->Unit>(
            {it.remove("creatorGateSha256")},{it.put("creatorGateSha256","0".repeat(64))},
            {it.getJSONObject("target").put("profile","E05")},{it.getJSONObject("resolver").put("profile","E09")},
            {it.put("writePrivate",true)},{it.put("checkerSpkiHex","untrusted")}
        ))assertTrue(runCatching{parseCreator(scope().apply(change))}.isFailure)
    }

    @Test fun inspectionAndLoweringCannotSubstituteForOneAnother(){
        val grant=parseLower(lowering(),200)
        assertEquals(listOf(resolver,target),grant.lockOrder)
        assertEquals(8L shl 30,grant.lowering!!.maximum)
        // The signed byte grant now follows the exact portable storage
        // range rather than the old 8 GiB demonstration ceiling.
        val expanded=parseLower(lowering().put("maximumSourceBytes",(8L shl 30)+1))
        assertEquals((8L shl 30)+1,expanded.lowering!!.maximum)
        assertTrue(runCatching{parseLower(selection())}.isFailure)
        assertTrue(runCatching{parse(lowering())}.isFailure)
        assertTrue(runCatching{parseLower(lowering(),500)}.isFailure)
        val raw=p.canonical(lowering())
        assertTrue(runCatching{NexusGenesisPair.parseLowering(raw,p.digest(raw+" "),250)}.isFailure)
        for(change in listOf<(JSONObject)->Unit>(
            {it.put("schema","asterion.initial-native-resolver-pair/1")},
            {it.put("namespace",resolver)},{it.put("namespace",target)},
            {it.put("authorityEpoch",-1)},{it.put("authorityEpoch","0")},
            {it.put("maximumSourceBytes",0)},{it.put("maximumSourceBytes",NexusCreatorSpans.STORAGE_LIMIT+1)},
            {it.put("heldOutSha256",JSONArray().put("0".repeat(64)))},
            {it.getJSONArray("heldOutSha256").put("2".repeat(64))},
            {it.getJSONArray("heldOutSha256").put("1".repeat(64))},
            {it.getJSONObject("target").put("profile","E06")},
            {it.put("operatorSpkiPin",it.get("hostSpkiPin"))},
            {it.put("writePrivate",true)},{it.put("chunks",JSONArray())}
        ))assertTrue(runCatching{parseLower(lowering().apply(change))}.isFailure)
    }

    @Test fun localReviewUsesTheExactCanonicalWireAndCannotSwitchMembers(){
        val scope=lowering()
        val pair=parseLower(scope,300)
        val policy=checkNotNull(pair.lowering)
        fun review(target:NexusGenesisPair.Member=pair.target,resolver:NexusGenesisPair.Member=pair.resolver,
                   maximum:Long=policy.maximum,now:Long=300)=NexusGenesisPair.soundReview(target,resolver,
            pair.host,pair.operator,policy.namespace,policy.epoch,maximum,policy.heldOut,pair.notBefore,pair.expires,now)
        val raw=review()
        assertEquals(p.canonical(scope).replace("\\/","/"),raw)
        assertEquals(pair.digest,p.digest(raw))
        assertThrows(IllegalArgumentException::class.java){review(pair.resolver,pair.target)}
        assertThrows(IllegalArgumentException::class.java){review(now=pair.expires)}
        val changed=review(maximum=policy.maximum-1)
        assertThrows(IllegalArgumentException::class.java){NexusGenesisPair.parseLowering(changed,pair.digest,300)}
    }

    @Test fun signedReviewBytesCannotBeAliasedByCaller(){
        val body=byteArrayOf(1,2)
        val signature=byteArrayOf(3,4)
        val signed=NexusGenesisJobs.SignedPairReview(body,signature,p.digest("scope"))
        body[0]=0
        signature[0]=0
        signed.bytes()[1]=0
        signed.signature()[1]=0
        assertArrayEquals(byteArrayOf(1,2),signed.bytes())
        assertArrayEquals(byteArrayOf(3,4),signed.signature())
    }

    @Test fun additionalNativeRolesOnlyEnterTheDisposablePreviewRoute(){
        for(role in (1..9).map{"E0$it"}){
            val q=lowering().apply{getJSONObject("target").put("profile",role)}
            val raw=p.canonical(q).replace("\\/","/")
            val sha=p.digest(raw)
            val allowed=role !in setOf("E07","E09")
            assertEquals(allowed,NexusGenesisPair.canPreview(role))
            assertEquals(allowed,runCatching{NexusGenesisPair.parsePreview(raw,sha,300)}.isSuccess)
            assertEquals(role=="E05",runCatching{NexusGenesisPair.parseLowering(raw,sha,300)}.isSuccess)
        }
    }

    @Test fun onlyWritingIsAdmittedToTheSingleJournalWriter(){
        assertEquals((1..9).map { it == 7 }, (1..9).map { NexusGenesisJobs.singleJob("E0$it") })
        for(profile in listOf("", "e07", "E007", "K05", "E07 ")) assertFalse(NexusGenesisJobs.singleJob(profile))
        val pair=parseLower(lowering())
        assertEquals("E05",pair.target.profile)
        assertFalse(NexusGenesisJobs.singleJob(pair.target.profile))
        assertTrue(NexusGenesisJobs.singleJob(pair.resolver.profile))
    }

    @Test fun bothReturnedJournalPinsAndExactLoweringScopeAreMandatory(){
        val scope=lowering()
        val grant=parseLower(scope)
        val left=scope.getJSONObject("target")
        val right=scope.getJSONObject("resolver").put("scopeSha256",grant.digest).put("tokenizerRevision",p.digest("tokens"))
        val plan=JSONObject().put("schema","nexus.first-file-plan/1").put("profile","E05")
            .put("namespace",namespace).put("authorityEpoch",0).put("dependencies",JSONArray())
            .put("discovery",JSONObject().put("initialOwnedRegistry",left).put("requestResolver",right))
        NexusGenesisSound.binding(plan,grant)
        for(role in listOf("initialOwnedRegistry","requestResolver")){
            for(field in listOf("requestSha256","checkpointSha256","modelRevision","selectorDigest")){
                val changed=p.copy(plan)
                changed.getJSONObject("discovery").getJSONObject(role).put(field,p.digest("stale"))
                assertThrows(IllegalArgumentException::class.java){NexusGenesisSound.binding(changed,grant)}
            }
        }
        right.put("scopeSha256",parse(selection()).digest)
        assertThrows(IllegalArgumentException::class.java){NexusGenesisSound.binding(plan,grant)}
    }
    @Test fun leaseOrderDoesNotReplaceTheSelectedDirection(){
        val scope=parse(selection(),200)
        assertEquals(listOf(resolver,target),scope.lockOrder)
        assertEquals(target,scope.target.job)
        assertEquals(resolver,scope.resolver.job)
        scope.requireCurrent(499)
        assertThrows(IllegalArgumentException::class.java){scope.requireCurrent(500)}
        assertThrows(IllegalArgumentException::class.java){parse(selection(),199)}
    }
    @Test fun aChangedScopeCannotAcquireAnInspection(){
        val raw=p.canonical(selection())
        for(bad in listOf(raw+"\n",raw.replace("/1","\\/1"),raw.replace("E05","E07"))){
            assertTrue(runCatching{NexusGenesisPair.parse(bad,p.digest(bad),250)}.isFailure)
        }
        assertTrue(runCatching{NexusGenesisPair.parse(raw,p.digest("other"),250)}.isFailure)
        for(change in listOf<(JSONObject)->Unit>(
            {it.getJSONObject("resolver").put("job",target)},
            {it.getJSONObject("target").put("profile","K01")},
            {it.getJSONObject("target").put("modelRevision",it.getJSONObject("resolver").get("modelRevision"))},
            {it.getJSONObject("target").put("selectorDigest",it.getJSONObject("resolver").get("selectorDigest"))},
            {it.getJSONObject("resolver").put("profile","E05")},
            {it.put("operatorSpkiPin",it.get("hostSpkiPin"))},
            {it.put("expiresAtUtcMs","500")},
            {it.put("expiresAtUtcMs",9_007_199_254_740_992L)},
            {it.put("packageCreated",true)},
            {it.getJSONObject("target").put("checkpointSha256","0".repeat(64))}
        ))assertTrue(runCatching{parse(selection().apply(change))}.isFailure)
    }
    @Test fun aLateForeignOrExecutionBearingReceiptCannotPass(){
        val pair=parse(selection())
        fun fields()=JSONObject().put("schema","asterion.initial-native-resolver-inspection/1")
            .put("profile","E05").put("job",target).put("resolverJob",resolver)
            .put("modelRevision",pair.target.model).put("resolverRevision",pair.resolver.model)
            .put("scopeSha256",pair.digest).put("hostSpkiPin",pair.host).put("operatorSpkiPin",pair.operator)
            .put("expiresAtUtcMs",500).put("packageCreated",false).put("executionGranted",false)
            .put("accepted",false).put("canonicalWrite",false).put("qualityVerified",false)
        assertThrows(IllegalArgumentException::class.java){pair.receipt(fields(),500)}
        for(field in listOf("scopeSha256","job","resolverJob","resolverRevision","modelRevision","hostSpkiPin","operatorSpkiPin"))
            assertThrows(IllegalArgumentException::class.java){pair.receipt(fields().put(field,p.digest("foreign")),250)}
        for(field in listOf("packageCreated","executionGranted","accepted","canonicalWrite","qualityVerified"))
            assertThrows(IllegalArgumentException::class.java){pair.receipt(fields().put(field,true),250)}
    }
}
