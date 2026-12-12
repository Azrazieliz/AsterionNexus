package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

/** Ephemeral trust and selection checks only. These invented pins are not
 * predecessor files, evidence, an Android keystore or a native verdict. */
class NexusGenesisSoundPermitTest {
    private val p=NexusCorpusProtocol
    private fun key()=KeyPairGenerator.getInstance("EC").apply{
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private val owner=key()
    private val operator=key()
    private val host=key()
    private fun pin(key:KeyPair)=NexusGenesisInput.sha(key.public.encoded)
    private fun id()=UUID.randomUUID().toString()
    private fun role(name:String)=JSONObject().put("job",id()).put("profile",name)
        .put("requestSha256",p.digest("request:$name")).put("checkpointSha256",p.digest("checkpoint:$name"))
        .put("approvalBinding",p.digest("approval:$name")).put("modelRevision",p.digest("model:$name"))
        .put("selectorDigest",p.digest("selector:$name"))
    private val namespace=id()
    private val held=listOf(p.digest("held A"),p.digest("held B")).sorted()
    private val scope=JSONObject().put("schema","asterion.initial-native-genesis-pair-lowering/1")
        .put("namespace",namespace).put("authorityEpoch",1).put("operatorSpkiPin",pin(operator)).put("hostSpkiPin",pin(host))
        .put("maximumSourceBytes",1000).put("notBeforeUtcMs",200).put("expiresAtUtcMs",700)
        .put("target",role("E05")).put("resolver",role("E07")).put("heldOutSha256",JSONArray(held))
    private val pair=NexusGenesisPair.parseLowering(p.canonical(scope),p.digest(scope),300)
    private val order=(1..7).map{"K0$it"}+(1..4).map{"E0$it"}
    private val previous=JSONArray(order.map{role->
        JSONObject().put("profile",role).put("namespace",id()).put("revision",p.digest("revision:$role"))
            .put("candidateSha256",p.digest("bytes:$role")).put("manifestChunk",p.digest("manifest:$role"))
            .put("closureDigest",p.digest("closure:$role"))
    })
    private fun grant()=JSONObject().put("schema","nexus.initial-sound-private-preparation/1")
        .put("scopeSha256",pair.digest).put("planSha256",p.digest("preview")).put("ownerSpkiPin",pin(owner))
        .put("namespace",namespace).put("authorityEpoch",1).put("notBeforeUtcMs",250).put("expiresAtUtcMs",600)
        .put("maximumPriorBytes",1024).put("maximumSourceBytes",950).put("heldOutSha256",JSONArray(held))
        .put("predecessors",JSONArray(previous.toString())).put("resources",NexusNativeTaskOptions.defaultResources())
    private fun approve(j:JSONObject=grant(),signer:KeyPair=owner,pinned:KeyPair=owner,
                        reviewed:String=p.digest(j),now:Long=300):NexusGenesisSoundPermit{
        val raw=p.utf8(p.canonical(j))
        val signature=Signature.getInstance("SHA256withECDSA").run{initSign(signer.private);update(raw);sign()}
        return NexusGenesisSoundPermit.approve(pair,NexusGenesisSoundPermit.Approval(raw,signature,reviewed,pinned.public),now)
    }
    private fun reject(block:()->Unit){assertTrue(runCatching{block()}.isFailure)}

    @Test fun exactIndependentSelectionYieldsOnlyOrdinaryLineageNotACreatorOrIssuanceGrant(){
        val permit=approve(now=250)
        val lineage=JSONObject(String(permit.lineage(),Charsets.UTF_8))
        assertEquals("asterion.initial-native-genesis-lineage/1",lineage.get("schema"))
        assertTrue(lineage.has("preCreator")&&lineage.isNull("preCreator"))
        assertEquals(pair.target.job,lineage.get("job"))
        assertEquals(pair.operator,lineage.get("operatorSpkiPin"))
        assertEquals(pair.host,lineage.get("signerSha256"))
        assertEquals(p.canonical(previous),p.canonical(lineage.get("predecessors")))
        assertEquals(p.canonical(JSONArray(held)),p.canonical(lineage.get("heldOutSha256")))
        assertFalse(lineage.has("phaseGrants"))
        permit.requireCurrent(599)
        reject{permit.requireCurrent(600)}
        reject{approve(now=249)}
        reject{approve(signer=operator)}
        reject{approve(reviewed=p.digest("other grant"))}
        for(k in listOf(host,operator))reject{approve(grant().put("ownerSpkiPin",pin(k)),k,k)}
    }

    @Test fun evenResignedAuthorityCannotBroadenOrSubstituteScopeOrderOrHoldout(){
        for(change in listOf<(JSONObject)->Unit>(
            {it.put("phaseGrants",JSONArray().put("product_execution"))},
            {it.put("writePrivate",true)},{it.put("namespace",id())},
            {it.put("scopeSha256",p.digest("other"))},{it.put("authorityEpoch",0)},
            {it.put("authorityEpoch","1")},{it.put("planSha256","0".repeat(64))},
            {it.put("maximumSourceBytes",1001)},{it.put("maximumPriorBytes",0)},
            {it.put("notBeforeUtcMs",199)},{it.put("expiresAtUtcMs",701)},
            {it.put("heldOutSha256",JSONArray())},{it.put("heldOutSha256",JSONArray(held.reversed()))},
            {it.getJSONObject("resources").put("read_bytes",0)},
            {it.getJSONArray("predecessors").remove(0)},
            {it.getJSONArray("predecessors").getJSONObject(10).put("profile","E05")},
            {it.getJSONArray("predecessors").getJSONObject(0).put("namespace",namespace)},
            {it.getJSONArray("predecessors").getJSONObject(0).put("namespace",pair.resolver.job)},
            {it.getJSONArray("predecessors").getJSONObject(0).put("candidateSha256",previous.getJSONObject(1).get("candidateSha256"))},
            {it.getJSONArray("predecessors").getJSONObject(0).put("candidateSha256",held.first())},
            {it.getJSONArray("predecessors").getJSONObject(0).put("closureDigest","0".repeat(64))}
        ))reject{approve(grant().apply(change))}
    }

    @Test fun exactPairProofCannotPromoteWeightsOrChangeTheResolver(){
        val permit=approve()
        val lineage=NexusGenesisInput.sha(permit.lineage())
        val proof=JSONObject().put("schema","asterion.initial-native-genesis-pair-verification/1")
            .put("scopeSha256",pair.digest).put("lineageSha256",lineage).put("planSha256",permit.planSha256)
            .put("namespace",namespace).put("profile","E05").put("job",pair.target.job)
            .put("modelRevision",pair.target.model).put("selectorDigest",pair.target.selector)
            .put("resolverJob",pair.resolver.job).put("resolverRevision",pair.resolver.model)
            .put("resolverSelectorDigest",pair.resolver.selector).put("operatorSpkiPin",pair.operator)
            .put("productionSourceBound",true).put("verified",true).put("packageCreated",false)
            .put("accepted",false).put("qualityVerified",false).put("canonicalWrite",false)
        permit.verifyReceipt(proof)
        for(field in proof.keys().asSequence().toList()){
            val value=proof.get(field)
            val bad=p.copy(proof).put(field,if(value is Boolean)!value else p.digest("different"))
            reject{permit.verifyReceipt(bad)}
        }
        reject{permit.verifyReceipt(p.copy(proof).put("executionGranted",true))}
    }
    private val packageKey=p.digest("synthetic-public-key-not-an-issuance")
    private fun prepared(permit:NexusGenesisSoundPermit)=NexusGenesisJobs.PreparedSound(namespace,pair.digest,
        permit.approvalSha256,permit.planSha256,NexusGenesisInput.sha(permit.lineage()),p.digest("verified result"),900,25)

    private fun decision(proof:NexusGenesisJobs.PreparedSound):JSONObject{
        val opening=JSONObject().put("maximumStoreBytes",8 shl 20).put("resources",NexusNativeTaskOptions.defaultResources())
            .put("minimumEpochs",JSONObject().put(namespace,1)).put("revokedKeys",JSONArray())
            .put("trustedKeys",JSONObject().put(namespace,JSONArray().put(packageKey)))
        val grant=JSONObject().put("schema","nexus.initial-genesis-grant/1").put("profile","E05")
            .put("namespace",namespace).put("job",pair.target.job).put("requestSha256",pair.target.request)
            .put("checkpointSha256",pair.target.checkpoint).put("operatorSpkiPin",pair.operator)
            .put("previous",p.copy(previous.getJSONObject(10))).put("maximumPriorBytes",1024)
            .put("maximumSourceBytes",950).put("maximumCandidateBytes",4 shl 20).put("authorityEpoch",1)
            .put("heldOutSha256",JSONArray(held)).put("construct",true).put("writePrivate",true)
            .put("phaseGrants",JSONArray(listOf("private_fixture_construction","product_execution","independent_evaluation")))
            .put("opening",opening)
        return JSONObject().put("schema","nexus.initial-sound-private-issuance/1").put("grant",grant)
            .put("ownerSpkiPin",pin(owner)).put("scopeSha256",pair.digest).put("preparationSha256",proof.approvalSha256)
            .put("planSha256",proof.planSha256).put("lineageSha256",proof.lineageSha256)
            .put("verificationSha256",proof.verificationSha256).put("notBeforeUtcMs",275).put("expiresAtUtcMs",500)
    }
    private fun issue(permit:NexusGenesisSoundPermit,row:JSONObject,signer:KeyPair=owner):NexusGenesisSoundIssue{
        val raw=p.utf8(p.canonical(row))
        val signature=Signature.getInstance("SHA256withECDSA").run{initSign(signer.private);update(raw);sign()}
        val selected=NexusGenesisSoundPermit.Approval(raw,signature,p.digest(row),signer.public)
        return NexusGenesisSoundIssue.approve(permit,prepared(permit),selected,300)
    }
    @Test fun packageSelectionNeedsASeparateSignatureOfTheExactDecisionByTheSameOwner(){
        val permit=approve()
        val decision=decision(prepared(permit))
        val authority=issue(permit,decision)
        assertEquals(packageKey,authority.packagePublicKey)
        assertEquals(p.digest(decision),authority.grantSha256)
        authority.requireCurrent(275)
        reject{authority.requireCurrent(274)}
        reject{authority.requireCurrent(500)}
        reject{issue(permit,grant())}
        reject{issue(permit,decision,operator)}
        val stranger=key()
        reject{issue(permit,p.copy(decision).put("ownerSpkiPin",pin(stranger)),stranger)}
        for(field in listOf("planSha256","lineageSha256","verificationSha256","scopeSha256","preparationSha256"))
            reject{issue(permit,p.copy(decision).put(field,p.digest("other")))}
        reject{issue(permit,p.copy(decision).put("notBeforeUtcMs",220))}
        reject{issue(permit,p.copy(decision).put("expiresAtUtcMs",601))}
        reject{issue(permit,p.copy(decision).put("publish",true))}
    }

    @Test fun evenResignedPackagePolicyCannotChangePriorOrderHeldoutSignerOrTrustBoundary(){
        val permit=approve()
        val proof=prepared(permit)
        for(change in listOf<(JSONObject)->Unit>(
            {it.put("publish",true)},{it.put("profile","E07")},{it.put("namespace",id())},
            {it.put("job",pair.resolver.job)},{it.put("operatorSpkiPin",pair.host)},
            {it.put("previous",previous.getJSONObject(9))},{it.put("maximumPriorBytes",1025)},
            {it.put("maximumSourceBytes",951)},{it.put("construct",false)},{it.put("writePrivate",false)},
            {it.put("authorityEpoch",2)},{it.put("maximumCandidateBytes",9 shl 20)},
            {it.put("phaseGrants",JSONArray().put("private_fixture_construction"))},{it.put("heldOutSha256",JSONArray())},
            {it.getJSONObject("opening").put("signingKeyFile","key")},
            {it.getJSONObject("opening").getJSONObject("trustedKeys").getJSONArray(namespace).put(packageKey)},
            {it.getJSONObject("opening").getJSONObject("resources").put("read_bytes",3L shl 30)},
            {it.getJSONObject("opening").getJSONArray("revokedKeys").put(packageKey)},
            {it.getJSONObject("opening").getJSONObject("minimumEpochs").put(namespace,2)}
        )){
            val row=decision(proof)
            change(row.getJSONObject("grant"))
            reject{issue(permit,row)}
        }
    }

    @Test fun signingIsSingleUseEvenAfterCrashAndReopenRequiresTheBurnedMarkerAndNoKey(){
        NexusGenesisSoundIssue.stage("new",false,true)
        reject{NexusGenesisSoundIssue.stage("new",true,true)}
        reject{NexusGenesisSoundIssue.stage("new",false,false)}
        reject{NexusGenesisSoundIssue.stage("resume",false,true)}
        for(action in listOf("recover","reopen")){
            NexusGenesisSoundIssue.stage(action,true,false)
            reject{NexusGenesisSoundIssue.stage(action,false,false)}
            reject{NexusGenesisSoundIssue.stage(action,true,true)}
        }
    }
    @Test fun editionTransportBindsAnIndependentPinExactPreviewAndSecondDecision(){
        val decision=NexusFirstSoundDecision
        fun envelope(row:JSONObject,signer:KeyPair=owner):String{
            val text=p.canonical(row)
            val proof=Signature.getInstance("SHA256withECDSA").run{
                initSign(signer.private);update(p.utf8(text));sign()
            }
            return p.canonical(JSONObject().put("signed",text).put("signatureDerHex",p.hex(proof))
                .put("ownerSpkiHex",p.hex(signer.public.encoded)))
        }
        val text=envelope(grant())
        val permit=decision.approval(text,pin(owner))
        val scopeBytes=p.utf8(p.canonical(scope))
        val operatorProof=Signature.getInstance("SHA256withECDSA").run{
            initSign(operator.private);update(scopeBytes);sign()
        }
        val signed=NexusGenesisJobs.SignedPairReview(scopeBytes,operatorProof,pair.digest)
        val preview=NexusGenesisSound.Summary(pair.digest,p.digest("preview"),900,25)
        val checked=decision.prepare(signed,preview,permit,300)
        val committed=prepared(checked)
        decision.verify(committed,preview,checked)
        reject{decision.approval(text,pin(operator))}
        reject{decision.approval(envelope(grant(),operator),pin(owner))}
        reject{decision.prepare(signed,preview.copy(planSha256=p.digest("other")),permit,300)}
        reject{decision.prepare(signed,preview.copy(sourceBytes=951),permit,300)}
        reject{decision.prepare(signed,preview,permit,601)}
        reject{decision.verify(committed.copy(chunks=24),preview,checked)}
        val other=decision.approval(envelope(this.decision(committed)),pin(owner))
        val approved=NexusGenesisSoundIssue.approve(checked,committed,other,300)
        val review=NexusGenesisJobs.SoundReview(committed,pin(owner),approved.grantSha256,packageKey,approved.maximum,
            p.digest("binding"),"new")
        decision.checkReview(committed,pin(owner),other.approvedSha256,review)
        reject{decision.checkReview(committed,pin(owner),permit.approvedSha256,review)}
        reject{decision.checkReview(committed,pin(owner),other.approvedSha256,review.copy(stage="resume"))}
        val trust=JSONObject().put("trustedKeys",JSONObject().put(namespace,JSONArray().put(packageKey)))
        val binding=JSONObject().put("planSha256",committed.planSha256).put("genesisSha256",review.genesisSha256)
            .put("publicTrustSha256",p.digest(trust)).put("sourceBytes",committed.sourceBytes)
        val receipt=JSONObject().put("schema","nexus.first-file-receipt/1").put("profile","E05")
            .put("key",p.digest(namespace)).put("namespace",namespace).put("published",false)
            .put("qualityAccepted",false).put("binding",binding).put("trust",trust).put("bytes",512)
            .put("operations",15)
        for(field in listOf("revision","sha256","manifestChunk","closureDigest"))receipt.put(field,p.digest(field))
        decision.arrival(review,receipt)
        reject{decision.arrival(review.copy(packagePublicKey=p.digest("other key")),receipt)}
        reject{decision.arrival(review.copy(genesisSha256=p.digest("other genesis")),receipt)}
        reject{decision.arrival(review,p.copy(receipt).put("published",true))}
        reject{decision.arrival(review,p.copy(receipt).put("qualityAccepted",true))}
        reject{decision.arrival(review,p.copy(receipt).put("profile","E07"))}
    }
}
