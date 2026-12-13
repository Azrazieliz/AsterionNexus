package com.asterion.nexus

import org.json.JSONObject
import java.util.UUID

/** Distinct operator purposes, neither of which grants Genesis issuance,
 * E07 packaging, release, grounding or execution. */
internal class NexusGenesisPair private constructor(
    val target:Member,val resolver:Member,val host:String,val operator:String,
    val notBefore:Long,val expires:Long,val digest:String,val lowering:Lowering?
){
    data class Member(val job:String,val profile:String,val request:String,val checkpoint:String,
                      val approval:String,val model:String,val selector:String)
    class Lowering(val namespace:String,val epoch:Long,val maximum:Long,val heldOut:Set<String>,
                   val creatorGateSha256:String?=null)
    companion object{
        const val MAX_LOWERING=288*1024
        private val previewRoles=setOf("E01","E02","E03","E04","E05","E06","E08")
        fun canPreview(profile:String)=profile in previewRoles
        private val p=NexusCorpusProtocol
        private val memberKeys=setOf("job","profile","requestSha256","checkpointSha256","approvalBinding","modelRevision","selectorDigest")
        private val fields=setOf("schema","target","resolver","hostSpkiPin","operatorSpkiPin","notBeforeUtcMs","expiresAtUtcMs")
        private fun JSONObject.pin(key:String)=NexusGenesisInput.hash(get(key) as String)
        private fun uuid(id:String):String{
            val uuid=UUID.fromString(id)
            require(uuid.toString()==id&&uuid.version()==4&&uuid.variant()==2)
            return id
        }
        private fun member(row:JSONObject):Member{
            require(row.keys().asSequence().toSet()==memberKeys)
            return Member(uuid(row.get("job") as String),row.get("profile") as String,row.pin("requestSha256"),row.pin("checkpointSha256"),
                row.pin("approvalBinding"),row.pin("modelRevision"),row.pin("selectorDigest"))
        }
        /** Assemble an unsigned review from exact, observed members. This
         * does not enroll an operator, sign or inspect any job. */
        fun soundReview(target:Member,resolver:Member,host:String,operator:String,namespace:String,
                        epoch:Long,maximum:Long,heldOut:Set<String>,notBefore:Long,expires:Long,now:Long):String{
            require(target.profile=="E05")
            return previewReview(target,resolver,host,operator,namespace,epoch,maximum,heldOut,notBefore,expires,now)
        }
        fun previewReview(target:Member,resolver:Member,host:String,operator:String,namespace:String,
                          epoch:Long,maximum:Long,heldOut:Set<String>,notBefore:Long,expires:Long,now:Long):String{
            require(heldOut.size<=4096)
            fun wire(m:Member)=JSONObject().put("job",m.job).put("profile",m.profile)
                .put("requestSha256",m.request).put("checkpointSha256",m.checkpoint)
                .put("approvalBinding",m.approval).put("modelRevision",m.model).put("selectorDigest",m.selector)
            val row=JSONObject().put("schema","asterion.initial-native-genesis-pair-lowering/1")
                .put("target",wire(target)).put("resolver",wire(resolver)).put("hostSpkiPin",host)
                .put("operatorSpkiPin",operator).put("namespace",namespace).put("authorityEpoch",epoch)
                .put("maximumSourceBytes",maximum).put("heldOutSha256",org.json.JSONArray(heldOut.sorted()))
                .put("notBeforeUtcMs",notBefore).put("expiresAtUtcMs",expires)
            val raw=p.canonical(row).replace("\\/","/")
            parsePreview(raw,p.digest(raw),now)
            return raw
        }
        fun parse(raw:String,expected:String,now:Long)=scope(raw,expected,now,false)
        fun parseLowering(raw:String,expected:String,now:Long)=scope(raw,expected,now,true)
        fun parsePreview(raw:String,expected:String,now:Long)=scope(raw,expected,now,true,preview=true)
        fun parseCreator(raw:String,expected:String,now:Long)=scope(raw,expected,now,true,creator=true)
        private fun scope(raw:String,expected:String,now:Long,lower:Boolean,preview:Boolean=false,creator:Boolean=false):NexusGenesisPair{
            require(!(preview&&creator)&&(!(preview||creator)||lower))
            val maximum=if(lower)MAX_LOWERING else 4096
            require(raw.length in 1..maximum&&p.digest(raw)==expected)
            // Bound nesting before Android's recursive JSON parser sees untrusted bytes.
            require(raw.all{it.code in 33..126&&it!='\\'}&&raw.count{it=='{'}==3&&
                raw.count{it=='['}==(if(lower)1 else 0))
            val q=JSONObject(raw)
            // Android's JSONObject.quote escapes '/' unlike desktop org.json.
            // Every authorized string has a strict ASCII grammar.
            val schema=if(creator)"asterion.initial-native-genesis-creator-lowering/1"
                else if(lower)"asterion.initial-native-genesis-pair-lowering/1" else "asterion.initial-native-resolver-pair/1"
            val required=if(lower)fields+setOf("namespace","authorityEpoch","maximumSourceBytes","heldOutSha256")+
                (if(creator)setOf("creatorGateSha256") else emptySet()) else fields
            require(q.keys().asSequence().toSet()==required&&q.get("schema")==schema&&
                raw==p.canonical(q).replace("\\/","/"))
            val target=member(q.getJSONObject("target"))
            val resolver=member(q.getJSONObject("resolver"))
            val host=q.pin("hostSpkiPin")
            val operator=q.pin("operatorSpkiPin")
            require(target.profile.matches(Regex("E0[1-9]"))&&target.profile!="E07"&&resolver.profile=="E07"&&host!=operator&&
                target.job!=resolver.job&&target.request!=resolver.request&&target.checkpoint!=resolver.checkpoint&&
                target.model!=resolver.model&&target.selector!=resolver.selector)
            fun timestamp(key:String)=NexusNativeTaskOptions.positiveInteger(q,key).also{require(it<=9_007_199_254_740_991L)}
            val policy=if(!lower)null else{
                val namespace=uuid(q.get("namespace") as String)
                val roleAllowed=when {
                    creator->target.profile=="E09"
                    preview->canPreview(target.profile)
                    else->target.profile=="E05"
                }
                require(roleAllowed&&namespace!=target.job&&namespace!=resolver.job)
                val epoch=q.get("authorityEpoch")
                require(epoch is Int||epoch is Long)
                val amount=NexusNativeTaskOptions.positiveInteger(q,"maximumSourceBytes")
                require((epoch as Number).toLong()>=0&&amount<=NexusCreatorSpans.STORAGE_LIMIT)
                val held=q.getJSONArray("heldOutSha256")
                require(held.length()<=4096)
                val pins=(0 until held.length()).map{NexusGenesisInput.hash(held.get(it) as String)}
                require(pins.zipWithNext().all{(a,b)->a<b})
                Lowering(namespace,epoch.toLong(),amount,pins.toSet(),if(creator)q.pin("creatorGateSha256") else null)
            }
            return NexusGenesisPair(target,resolver,host,operator,timestamp("notBeforeUtcMs"),timestamp("expiresAtUtcMs"),
                expected,policy).also{it.requireCurrent(now)}
        }
    }
    val lockOrder get()=listOf(target.job,resolver.job).sorted()
    fun requireCurrent(now:Long){require(now>=notBefore&&now<expires){"Resolver pair authority is inactive."}}

    fun receipt(row:JSONObject,now:Long):JSONObject{
        requireCurrent(now)
        require(lowering==null&&row.get("schema")=="asterion.initial-native-resolver-inspection/1"&&
            row.get("scopeSha256")==digest&&row.get("profile")==target.profile&&row.get("job")==target.job&&
            row.get("resolverJob")==resolver.job&&row.get("resolverRevision")==resolver.model&&
            row.get("modelRevision")==target.model&&row.get("hostSpkiPin")==host&&row.get("operatorSpkiPin")==operator&&
            NexusNativeTaskOptions.positiveInteger(row,"expiresAtUtcMs")==expires)
        for(field in listOf("packageCreated","accepted","canonicalWrite","qualityVerified","executionGranted"))
            require(row.get(field)==false)
        return row
    }
}
