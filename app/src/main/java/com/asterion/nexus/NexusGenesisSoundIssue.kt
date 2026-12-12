package com.asterion.nexus

import org.json.JSONObject
import java.security.PublicKey

/** A second signed decision, never inferred from permission to lower,
 * prepare, inspect, recover or view an old edition. No external plan. */
internal class NexusGenesisSoundIssue private constructor(
    private val permit:NexusGenesisSoundPermit, private val prepared:NexusGenesisJobs.PreparedSound,
    private val grant:JSONObject, private val from:Long, private val until:Long,
    val grantSha256:String, val packagePublicKey:String, val maximum:Long
){
    companion object {
        private val p=NexusCorpusProtocol
        private val envelope=setOf("schema","ownerSpkiPin","scopeSha256","preparationSha256","planSha256",
            "lineageSha256","verificationSha256","notBeforeUtcMs","expiresAtUtcMs","grant")
        private val fields=setOf("schema","job","profile","namespace","requestSha256","checkpointSha256","operatorSpkiPin",
            "previous","maximumPriorBytes","maximumCandidateBytes","maximumSourceBytes","authorityEpoch","opening",
            "heldOutSha256","construct","writePrivate","phaseGrants")
        private val phases=setOf("private_fixture_construction","product_execution","independent_evaluation")
        fun approve(permit:NexusGenesisSoundPermit,prepared:NexusGenesisJobs.PreparedSound,
                    selected:NexusGenesisSoundPermit.Approval,now:Long):NexusGenesisSoundIssue{
            permit.requireCurrent(now)
            val pair=permit.pair
            val namespace=permit.policy.namespace
            require(prepared.namespace==namespace&&prepared.scopeSha256==pair.digest&&
                prepared.approvalSha256==permit.approvalSha256&&prepared.planSha256==permit.planSha256&&
                prepared.lineageSha256==NexusGenesisInput.sha(permit.lineage())&&
                prepared.sourceBytes in 1..permit.maximumSourceBytes&&prepared.chunks in 1..100000)
            NexusGenesisInput.hash(prepared.verificationSha256)
            // Bound nesting before parsing. Only the exact public trust
            // opening is accepted, never host options or a signer path.
            val signed=selected.checked(128 shl 10,6..7,3..4)
            require(signed.keys().asSequence().toSet()==envelope&&signed.get("schema")=="nexus.initial-sound-private-issuance/1"&&
                signed.get("ownerSpkiPin")==permit.ownerPin&&signed.get("scopeSha256")==pair.digest&&
                signed.get("preparationSha256")==permit.approvalSha256&&signed.get("planSha256")==permit.planSha256&&
                signed.get("lineageSha256")==prepared.lineageSha256&&signed.get("verificationSha256")==prepared.verificationSha256)
            val start=NexusNativeTaskOptions.positiveInteger(signed,"notBeforeUtcMs")
            val end=NexusNativeTaskOptions.positiveInteger(signed,"expiresAtUtcMs")
            val j=signed.getJSONObject("grant")
            require(j.keys().asSequence().toSet()==fields&&j.get("schema")=="nexus.initial-genesis-grant/1"&&
                j.get("profile")=="E05"&&j.get("namespace")==namespace&&j.get("job")==pair.target.job&&
                j.get("requestSha256")==pair.target.request&&j.get("checkpointSha256")==pair.target.checkpoint&&
                j.get("operatorSpkiPin")==pair.operator&&j.get("construct")==true&&j.get("writePrivate")==true)
            val epoch=j.get("authorityEpoch")
            require((epoch is Int||epoch is Long)&&(epoch as Number).toLong()==permit.policy.epoch)
            val grants=j.getJSONArray("phaseGrants")
            require(grants.length()==phases.size&&(0 until grants.length()).map{grants.get(it) as String}.toSet()==phases)
            permit.checkIssuance(j,start,end)
            val opening=j.getJSONObject("opening")
            p.keys(opening,setOf("trustedKeys","revokedKeys","minimumEpochs","resources","maximumStoreBytes"))
            val admission=NexusNativeTaskOptions.parse(opening.toString())
            val maximum=NexusNativeTaskOptions.positiveInteger(j,"maximumCandidateBytes")
            require(maximum>=200&&maximum<=NexusNativeTaskOptions.positiveInteger(opening,"maximumStoreBytes")&&
                maximum<=admission.maximumStoreBytes)
            val keys=admission.trust.getJSONObject("trustedKeys")
            require(keys.length()==1&&keys.getJSONArray(namespace).length()==1)
            val key=NexusGenesisInput.hash(keys.getJSONArray(namespace).get(0) as String)
            admission.trust.optJSONArray("revokedKeys")?.let{list->
                for(i in 0 until list.length())require(!(list.get(i) as String).equals(key,true))
            }
            admission.trust.optJSONObject("minimumEpochs")?.let{epochs->
                require(epochs.length()==1)
                val floor=epochs.get(namespace)
                require((floor is Int||floor is Long)&&(floor as Number).toLong() in 0..permit.policy.epoch)
            }
            return NexusGenesisSoundIssue(permit,prepared,j,start,end,selected.approvedSha256,key,maximum)
                .also{it.requireCurrent(now)}
        }

        /** No resume with a second key. Recovery may only read a committed
         * signed file under the consumed marker, never start another writer. */
        fun stage(action:String,consumed:Boolean,hasSigner:Boolean?=null){
            require(action in setOf("new","recover","reopen")&&consumed==(action!="new"))
            if(hasSigner!=null)require(hasSigner==(action=="new"))
        }
    }

    fun requireCurrent(now:Long){
        permit.requireCurrent(now)
        require(now>=from&&now<until){"Private Sound issuance authority is inactive."}
    }

    fun plan(material:NexusGenesisJournal.Material,key:PublicKey):NexusFirstPlan.Plan{
        require(NexusGenesisInput.sha(material.plan)==prepared.planSha256&&material.lineage.contentEquals(permit.lineage()))
        val plan=NexusFirstPlan.nativePlan(grant,grantSha256,p.hex(key.encoded),p.hex(material.signature),
            NexusGenesisInput.exact(material.plan,6 shl 20))
        require(plan.profile=="E05"&&plan.namespace==prepared.namespace&&plan.operator==permit.pair.operator&&
            plan.planSha==prepared.planSha256&&plan.sourceBytes==prepared.sourceBytes&&
            plan.payload.getJSONArray("chunks").length()==prepared.chunks&&plan.maximum==maximum)
        val genesis=p.digest(JSONObject().put("schema","nexus.genesis-pair-binding/1")
            .put("scopeSha256",prepared.scopeSha256).put("preparationSha256",prepared.approvalSha256)
            .put("grantSha256",grantSha256).put("lineageSha256",prepared.lineageSha256)
            .put("planSha256",prepared.planSha256).put("verificationSha256",prepared.verificationSha256))
        return plan.copy(genesisSha256=genesis)
    }
}
