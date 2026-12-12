package com.asterion.nexus

import com.asterion.nexus.NexusGenesisJobs.Candidate
import com.asterion.nexus.NexusGenesisJobs.Permit
import com.asterion.nexus.NexusGenesisJobs.Review
import com.asterion.nexus.NexusFirstGenesis.Stage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Only UI selection and handoff invariants. No fixture is a working
 * acquisition, a grant, a verified native publication or an edition. */
class NexusFirstGenesisTest {
    private val host = NexusFirstGenesis
    private val p = NexusCorpusProtocol
    private val id = "39b15762-c3e8-47d7-af38-181ef9c5e488"
    private val namespace = "79df9835-9380-4231-8c82-bbe0e6f2900e"
    private fun pin(s: String) = p.digest(s)
    private val input = Candidate(job = id, profile = "E01", requestSha256 = pin("request"),
        checkpointSha256 = pin("checkpoint"), step = 100)
    private val authority = Permit(grantSha256 = pin("grant"), namespace = namespace,
        maximumSourceBytes = 512L, maximumBytes = 2048L, maximumPriorBytes = 1L shl 20,
        predecessor = pin("previous revision"), preCreatorDigest = null, operatorSpkiPin = pin("operator"),
        epoch = 5L, packagePublicKey = pin("public key"), heldOutCount = 1)
    private val review = Review(candidate = input, namespace = namespace, modelRevision = pin("model"),
        selectorDigest = pin("selector"), lineageSha256 = pin("lineage"), planSha256 = pin("plan"),
        grantSha256 = authority.grantSha256, components = listOf("color", "context"), parameterCount = 640,
        sourceBytes = 342L, maximumBytes = 2048L, stage = "new", operatorSpkiPin = authority.operatorSpkiPin,
        signerSha256 = pin("evidence key"), preCreatorDigest = null, genesisSha256 = pin("assignment"))
    private fun trust() = JSONObject().put("trustedKeys",JSONObject().put(namespace,JSONArray().put(authority.packagePublicKey)))
    private fun row() = JSONObject()
        .put("schema","nexus.first-file-receipt/1").put("profile","E01").put("namespace",namespace)
        .put("key",pin(namespace)).put("published",false).put("qualityAccepted",false)
        .put("bytes",1500).put("operations",2).put("revision",pin("new revision"))
        .put("sha256",pin("edition")).put("manifestChunk",pin("manifest")).put("closureDigest",pin("closure"))
        .put("trust",trust())
        .put("binding",JSONObject().put("publicTrustSha256",p.digest(trust())).put("planSha256",review.planSha256).put("operatorSpkiPin",review.operatorSpkiPin)
            .put("sourceBytes",review.sourceBytes).put("genesisSha256",review.genesisSha256).put("epoch",authority.epoch)
            .put("previous",JSONObject().put("profile","K07").put("revision",authority.predecessor)
                .put("namespace",id).put("closureDigest",pin("previous closure"))
                .put("manifestChunk",pin("previous manifest")).put("candidateSha256",pin("previous file"))))
    private fun rejects(block: () -> Any?) = assertTrue(runCatching { block() }.isFailure)

    @Test fun noExecutableOnlyShortcutsAndNoRoleClaimsFromPartialReceipts() {
        val privateRoles = (1..7).map { "K0$it" }
        for ((i, role) in NexusExecutableStream.roles.withIndex())
            assertEquals(privateRoles + NexusExecutableStream.roles.take(i), host.predecessors(role))
        assertEquals(15, host.predecessors("E09").size)
        for (unknown in listOf("K01", "K07", "", "E10", "E01 ")) rejects { host.predecessors(unknown) }
        assertEquals(privateRoles, host.missing("E02", listOf(row())))
        val partial = row().put("incomplete", true)
        val component = row().put("schema", "asterion.initial-native-progress/2")
        assertEquals(privateRoles + "E01", host.missing("E02", listOf(partial, component, row().put("published", true))))
    }

    @Test fun cannotSwitchPrivateRunsGrantOperatorOrSourceWithoutReinspection() {
        assertEquals(input, host.choices("E01", listOf(input)).single())
        rejects { host.choices("E02", listOf(input)) }
        rejects { host.choices("E01",listOf(input,input.copy(step=101))) }
        for (bad in listOf(input.copy(job = "job"), input.copy(step = 0), input.copy(checkpointSha256 = "0".repeat(64))))
            rejects { host.choices("E01", listOf(bad)) }
        assertEquals(authority,host.permit(input, authority.operatorSpkiPin, authority))
        rejects { host.permit(input, pin("wrong operator"), authority) }
        rejects { host.permit(input, authority.operatorSpkiPin, authority.copy(heldOutCount = -1)) }
        assertEquals(review, host.review(input, authority, review))
        rejects { host.review(input.copy(job = namespace),authority,review) }
        for (changed in listOf(review.copy(namespace=id), review.copy(operatorSpkiPin=pin("other key")),
                review.copy(signerSha256=authority.operatorSpkiPin),
                review.copy(grantSha256=pin("replacement")), review.copy(sourceBytes=513L),
                review.copy(maximumBytes=2049L), review.copy(components=emptyList()), review.copy(stage="published"),
                review.copy(parameterCount=0),review.copy(genesisSha256=""),review.copy(preCreatorDigest=pin("late"))))
            rejects { host.review(input,authority,changed) }
    }

    @Test fun creatorRequiresIndependentMotionWitnessEvenIfAllRolesWereIndexed() {
        val creator = input.copy(profile="E09")
        rejects { host.permit(creator,authority.operatorSpkiPin,authority) }
        val checked = authority.copy(preCreatorDigest=pin("pre-creator trial"))
        val result = review.copy(candidate=creator,preCreatorDigest=checked.preCreatorDigest)
        assertEquals(result, host.review(creator, checked, result))
        rejects { host.review(creator, checked, result.copy(preCreatorDigest=pin("different witness"))) }
        rejects { host.arrival(result, checked, row().put("profile","E09")) }
    }

    @Test fun recoverAndReopenNeverAskForSigningCapability() {
        for (id in listOf("new","resume")) assertTrue(Stage.read(id).needsSigner)
        for (id in listOf("recover","reopen")) assertFalse(Stage.read(id).needsSigner)
        for (id in listOf("create", "retry", "published", "NEW", "")) rejects { Stage.read(id) }
    }

    @Test fun exactExistingFirstShelfBindingOnlyNeverAChangedOrPublishedOutput() {
        val binding = host.arrival(review,authority,row())
        assertEquals("first", binding.kind)
        assertEquals(pin("edition"), binding.sha)
        assertEquals(1500L,binding.bytes)
        for (field in listOf("genesisSha256", "planSha256", "operatorSpkiPin", "sourceBytes", "epoch", "publicTrustSha256"))
            rejects { host.arrival(review,authority,row().apply { getJSONObject("binding").put(field,pin("changed")) }) }
        for ((key,value) in listOf("profile" to "E02", "namespace" to id, "bytes" to 2049,
                "published" to true, "qualityAccepted" to true, "operations" to 0))
            rejects { host.arrival(review,authority,row().put(key,value)) }
        rejects { host.arrival(review, authority, row().put("trust", trust().put("revokedKeys", JSONArray().put(authority.packagePublicKey)))) }
        rejects { host.arrival(review, authority.copy(packagePublicKey=pin("changed key")), row()) }
        rejects { host.arrival(review, authority.copy(predecessor=pin("different branch")), row()) }
    }
}
