package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature

class NexusCoreAnalysisContractTest {
    private val p = NexusCorpusProtocol
    private val c = NexusCoreAnalysisContract
    private val receiver = "com.asterion.nexus.test"
    private val namespace = "10000000-0000-4000-8000-000000000001"
    private val source = "20000000-0000-4000-8000-000000000001"
    private val objectId = namespace + ":10000000-0000-4000-8000-000000000002"
    private val sourceId = source + ":20000000-0000-4000-8000-000000000002"
    private val original = NexusCoreAnalysisContract.Original("a".repeat(64), 1000, "image/png")
    private val key: KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    private val pin = p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(key.public.encoded))
    private fun body() = JSONObject().put("schema", c.GRANT).put("role", c.ROLE).put("receiver", receiver)
        .put("namespace", namespace).put("revision", "b".repeat(64)).put("manifestChunk", "c".repeat(64))
        .put("sha256", "d".repeat(64)).put("bytes", 4096L).put("object", objectId).put("contractHash", "e".repeat(64))
        .put("closureHash", "f".repeat(64)).put("maximumOriginalBytes", 80L * 1024 * 1024)
        .put("opening", JSONObject().put("trustedKeys",JSONObject().put(namespace, JSONArray().put("1".repeat(64))))
            .put("minimumEpochs", JSONObject().put(namespace, 8L))
            .put("resources", NexusNativeTaskOptions.defaultResources()).put("maximumStoreBytes", 128L * 1024 * 1024))
    private fun receipt(b: JSONObject, signer: KeyPair = key): JSONObject {
        val sig = Signature.getInstance("SHA256withECDSA").run {
            initSign(signer.private); update(p.utf8(c.GRANT + "\n" + p.canonical(b))); sign()
        }
        return JSONObject().put("body", b).put("reviewerSpkiHex", p.hex(signer.public.encoded)).put("signatureDerHex", p.hex(sig))
    }
    private fun grant(b: JSONObject = body()): NexusCoreAnalysisContract.Grant {
        val raw = receipt(b).toString()
        return NexusCoreAnalysisContract.Grant.reopen(raw, NexusCoreAnalysisContract.Approval(p.digest(raw),pin,receiver), ::JSONObject)
    }
    private fun approved() = grant().pin
    private fun nativeCap(pin: NexusCoreAnalysisContract.Pin) = JSONObject().put("protocol","asterion.native/1")
        .put("authority","Authorized").put("compute",true).put("edit",false).put("tasks",false)
        .put("preservedBaselineSha256",pin.packageSha)
    private fun manifest(pin: NexusCoreAnalysisContract.Pin) = JSONObject().put("schema","asterion.native-manifest-metadata/1")
        .put("namespace",pin.namespace).put("revision",pin.revision).put("manifestChunk",pin.manifest)
        .put("profile",JSONObject.NULL).put("complete",true).put("canonicalMutation",false)
        .put("observation","actual-signed-manifest").put("dependencies",JSONArray())
        .put("exports", JSONObject().put(c.ROLE,JSONObject().put("object",pin.exportObject)
            .put("contractHash",pin.contract).put("closureHash",pin.closure)))
    private fun input() = JSONObject().put("state","observed_input").put("receiverUnchanged",true)
        .put("native_type","native:resource").put("nativeInputPackageBuilt",true)
        .put("sha256",original.sha).put("mime",original.mime).put("size",original.bytes)
        .put("originalPayloadBytesRead",original.bytes).put("namespace",source).put("revision","8".repeat(64))
        .put("object",sourceId).put("resource",sourceId).put("lease","input:exact")
        .put("lease_epoch",0L).put("generation",1L)
    private fun dependency(pin: NexusCoreAnalysisContract.Pin) = JSONObject().put("operation","conditionImage")
        .put("leaseOperation","query").put("namespace",source).put("revision","8".repeat(64))
        .put("lease","input:exact").put("lease_epoch",0L).put("generation",1L).put("object",sourceId)
        .put("caller",pin.namespace).put("consumerRevision",pin.revision).put("consistency","historically_verified")
    private fun result() = JSONObject().put("schema",c.RESULT).put("sourceSha256",original.sha)
        .put("bytes",original.bytes).put("status","observed").put("aesthetic",78.0)
        .put("tags",JSONArray().put(JSONObject().put("id","C105").put("confidence",0.9)))
    private fun response(pin: NexusCoreAnalysisContract.Pin, deps: JSONArray = JSONArray().put(dependency(pin)),
                         result: JSONObject = result()) = JSONObject().put("namespace",pin.namespace)
        .put("revision",pin.revision).put("mechanism",pin.exportObject).put("validatedPure",true)
        .put("acquisitionGranted",false).put("dependencies",deps).put("productions",JSONArray())
        .put("receipt",JSONObject().put("fuel",40L).put("readBytes",1000L)).put("result",result)
    private fun reject(action: () -> Unit) { assertTrue(runCatching(action).isFailure) }

    @Test fun independentlyPinnedReceiverReviewCannotBeReplacedByPackageOrSelfSelectedKey() {
        val signed = receipt(body())
        val raw = signed.toString()
        assertEquals(namespace, grant().pin.namespace)
        reject { NexusCoreAnalysisContract.Grant.reopen(raw, NexusCoreAnalysisContract.Approval(p.digest(raw),"0".repeat(64),receiver), ::JSONObject) }
        reject { NexusCoreAnalysisContract.Grant.reopen(raw, NexusCoreAnalysisContract.Approval(p.digest(raw),pin,"another.app"), ::JSONObject) }
        val tampered = signed.apply { getJSONObject("body").put("sha256","1".repeat(64)) }.toString()
        reject { NexusCoreAnalysisContract.Grant.reopen(tampered, NexusCoreAnalysisContract.Approval(p.digest(tampered),pin,receiver), ::JSONObject) }
    }

    @Test fun verifiedNativeExportIsDedicatedAndExactNotE08OrAnotherEdition() {
        val g = grant()
        val p = g.pin
        c.verifyManifest(g,nativeCap(p),manifest(p))
        reject { c.verifyManifest(g,nativeCap(p),manifest(p).put("profile","E08")) }
        reject { c.verifyManifest(g,nativeCap(p),manifest(p).put("exports",JSONObject())) }
        reject { c.verifyManifest(g,nativeCap(p).put("edit",true),manifest(p)) }
        reject { c.verifyManifest(g,nativeCap(p),manifest(p).put("revision","1".repeat(64))) }
        reject { c.verifyManifest(g,nativeCap(p),manifest(p).apply {
            getJSONObject("exports").getJSONObject(c.ROLE).put("contractHash","2".repeat(64))
        }) }
    }

    @Test fun onlyActualNativeDecodeOfExactLeasedOriginalCanPublishAnalysis() {
        val pin = approved()
        val result = c.validated(pin, original, input(), response(pin))
        assertEquals(78.0, result.aesthetic!!, 1e-8)
        assertEquals(listOf(NexusCoreAnalysisContract.Tag("C105",0.9)), result.tags)
        assertEquals(pin.identity,result.editionIdentity)
        assertEquals(original.sha,result.sourceSha)
        reject { c.validated(pin,original,input().put("originalPayloadBytesRead",0),response(pin)) }
        reject { c.validated(pin,original,input(),response(pin,JSONArray())) }
        reject { c.validated(pin,original,input(),response(pin,JSONArray().put(dependency(pin).put("operation","resourceInfo")))) }
        reject { c.validated(pin,original,input(),response(pin,JSONArray().put(dependency(pin).put("lease","input:sibling")))) }
        reject { c.validated(pin,original,input(),response(pin,JSONArray().put(dependency(pin).put("object","other")))) }
        reject { c.validated(pin,original,input(),response(pin,result=result().put("sourceSha256","9".repeat(64)))) }
    }

    @Test fun ignoresNoUnknownFieldsAndCannotEmitAnOrganizationOrManualRatingCommand() {
        val pin = approved()
        reject { c.validated(pin,original,input(),response(pin,result=result().put("manualRating",100))) }
        reject { c.validated(pin,original,input(),response(pin,result=result().put("destination","elsewhere"))) }
        reject { c.validated(pin,original,input(),response(pin,result=result().put("aesthetic","78"))) }
        reject { c.validated(pin,original,input(),response(pin,result=result().put("tags",
            JSONArray().put(JSONObject().put("id","RT001").put("confidence",1.0))))) }
        val absent = result().put("status","abstained").put("tags",JSONArray()).put("aesthetic",JSONObject.NULL)
        assertTrue(c.validated(pin,original,input(),response(pin,result=absent)).abstained)
    }
}
