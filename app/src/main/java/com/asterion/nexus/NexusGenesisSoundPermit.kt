package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.security.PublicKey
import java.util.UUID

/** A third, independently pinned owner approves exactly one private
 * preparation after viewing the plan digest. No input paths, package key,
 * execution, acceptance, publication or implicit broad Genesis grant. */
internal class NexusGenesisSoundPermit private constructor(
    val pair:NexusGenesisPair, val approvalSha256:String, val planSha256:String, val ownerPin:String,
    val maximumSourceBytes:Long, private val maximumPriorBytes:Long, private val resources:JSONObject,
    private val order:JSONArray, private val start:Long, private val end:Long
){
    class Approval(raw:ByteArray,signature:ByteArray,val approvedSha256:String,val pinnedOwner:PublicKey){
        init { require(raw.size in 1..NexusGenesisPair.MAX_LOWERING&&signature.size in 1..128) }
        private val bytes=raw.clone()
        private val proof=signature.clone()
        internal fun checked(maximum:Int,objects:IntRange,arrays:IntRange):JSONObject{
            val raw=NexusGenesisInput.exact(bytes.clone(),maximum)
            require(p.digest(raw)==approvedSha256&&raw.all{it.code in 33..126&&it!='\\'}&&
                raw.count{it=='{'} in objects&&raw.count{it=='['} in arrays)
            val owner=p.hex(pinnedOwner.encoded)
            require(owner.length==182&&owner.startsWith("3059301306072a8648ce3d020106082a8648ce3d03010703420004"))
            val pin=NexusFirstPlan.verify(owner,p.hex(proof),raw)
            return JSONObject(raw).also{require(it.get("ownerSpkiPin")==pin&&canonical(it)==raw)}
        }
    }
    companion object {
        private val p=NexusCorpusProtocol
        private val fields=setOf("schema","scopeSha256","planSha256","ownerSpkiPin","namespace","authorityEpoch",
            "notBeforeUtcMs","expiresAtUtcMs","maximumSourceBytes","maximumPriorBytes","resources","predecessors","heldOutSha256")
        private val roles=NexusFirstPlan.profiles.takeWhile{it!="E05"}
        private fun canonical(value:Any)=p.canonical(value).replace("\\/","/")
        private fun checkOrder(rows:JSONArray,pair:NexusGenesisPair){
            val policy=requireNotNull(pair.lowering)
            val owners=mutableSetOf(pair.target.job,pair.resolver.job,policy.namespace)
            val files=mutableSetOf<String>()
            require(rows.length()==roles.size)
            for(i in roles.indices){
                val row=rows.getJSONObject(i)
                NexusFirstOrder.previous(roles.getOrNull(i+1)?:"E05",row)
                val namespace=row.get("namespace") as String
                val id=UUID.fromString(namespace)
                require(id.toString()==namespace&&id.version()==4&&id.variant()==2&&owners.add(namespace))
                for(name in listOf("revision","manifestChunk","closureDigest","candidateSha256"))
                    require(NexusGenesisInput.hash(row.get(name) as String) !in policy.heldOut)
                require(files.add(row.getString("candidateSha256")))
            }
        }
        fun approve(pair:NexusGenesisPair,approval:Approval,now:Long):NexusGenesisSoundPermit{
            val policy=requireNotNull(pair.lowering)
            val count=roles.size+2
            val j=approval.checked(NexusGenesisPair.MAX_LOWERING,count..count,2..2)
            val pin=j.getString("ownerSpkiPin")
            require(pin!=pair.host&&pin!=pair.operator&&j.keys().asSequence().toSet()==fields&&
                j.get("schema")=="nexus.initial-sound-private-preparation/1"&&j.get("scopeSha256")==pair.digest&&
                j.get("namespace")==policy.namespace)
            val epoch=j.get("authorityEpoch")
            require((epoch is Int||epoch is Long)&&(epoch as Number).toLong()==policy.epoch)
            val held=j.getJSONArray("heldOutSha256")
            require((0 until held.length()).map{held.get(it) as String}==policy.heldOut.sorted())
            fun positive(key:String)=NexusNativeTaskOptions.positiveInteger(j,key)
            val source=positive("maximumSourceBytes")
            val start=positive("notBeforeUtcMs")
            val end=positive("expiresAtUtcMs")
            require(source<=policy.maximum&&start>=pair.notBefore&&end<=pair.expires)
            val resources=j.getJSONObject("resources")
            NexusNativeTaskOptions.readBudget(resources)
            val rows=j.getJSONArray("predecessors")
            checkOrder(rows,pair)
            return NexusGenesisSoundPermit(pair,approval.approvedSha256,NexusGenesisInput.hash(j.get("planSha256") as String),pin,
                source,positive("maximumPriorBytes"),resources,rows,start,end).also{
                it.requireCurrent(now)
                it.lineage() // fail before writing if the exact roster exceeds the signed ABI
            }
        }
    }

    val policy=requireNotNull(pair.lowering)
    fun requireCurrent(now:Long){
        pair.requireCurrent(now)
        require(now>=start&&now<end){"The owner's private Sound preparation is inactive."}
    }
    /** The second authority must match this preparation, not substitute a
     * different predecessor or introduce new held-out or resource policy. */
    fun checkIssuance(grant:JSONObject,from:Long,until:Long){
        require(from>=start&&until<=end)
        require(p.same(grant.getJSONObject("previous"),order.getJSONObject(roles.lastIndex))&&
            NexusNativeTaskOptions.positiveInteger(grant,"maximumPriorBytes")==maximumPriorBytes&&
            NexusNativeTaskOptions.positiveInteger(grant,"maximumSourceBytes")==maximumSourceBytes)
        val requested=grant.getJSONObject("opening").getJSONObject("resources")
        NexusNativeTaskOptions.readBudget(requested)
        for(field in resources.keys())require(requested.getLong(field)<=resources.getLong(field))
        val held=grant.getJSONArray("heldOutSha256")
        require((0 until held.length()).map{held.get(it) as String}==policy.heldOut.sorted())
    }
    fun verifyOrder(c:Context,s:CancellationSignal){
        val actual=NexusFirstOrder.soundChain(c,policy.namespace,order.getJSONObject(roles.lastIndex),
            maximumPriorBytes,resources,s)
        require(canonical(JSONArray(actual))==canonical(order)){"The signed predecessor roster changed."}
    }
    /** Exact upstream lineage/1. The plan's request resolver binds the signed
     * pair scope, while the separate owner approval pins plan + predecessors. */
    fun lineage():ByteArray{
        val target=pair.target
        val row=JSONObject().put("schema","asterion.initial-native-genesis-lineage/1")
            .put("job",target.job).put("profile","E05").put("namespace",policy.namespace)
            .put("requestSha256",target.request).put("checkpointSha256",target.checkpoint)
            .put("signerSha256",pair.host).put("approvalBinding",target.approval).put("operatorSpkiPin",pair.operator)
            .put("modelRevision",target.model).put("selectorDigest",target.selector).put("planSha256",planSha256)
            .put("heldOutSha256",JSONArray(policy.heldOut.sorted())).put("predecessors",order).put("preCreator",JSONObject.NULL)
        return p.utf8(canonical(row)).also{require(it.size<=(256 shl 10))}
    }
    fun verifyReceipt(row:JSONObject){
        val lineageSha256=NexusGenesisInput.sha(lineage())
        val exact=JSONObject().put("schema","asterion.initial-native-genesis-pair-verification/1")
            .put("scopeSha256",pair.digest).put("lineageSha256",lineageSha256).put("planSha256",planSha256)
            .put("namespace",policy.namespace).put("profile","E05").put("job",pair.target.job)
            .put("modelRevision",pair.target.model).put("selectorDigest",pair.target.selector)
            .put("resolverJob",pair.resolver.job).put("resolverRevision",pair.resolver.model)
            .put("resolverSelectorDigest",pair.resolver.selector).put("operatorSpkiPin",pair.operator)
            .put("productionSourceBound",true).put("verified",true).put("packageCreated",false)
            .put("accepted",false).put("qualityVerified",false).put("canonicalWrite",false)
        require(p.same(exact,row)){"The paired verification result does not bind this exact preparation."}
    }
}
