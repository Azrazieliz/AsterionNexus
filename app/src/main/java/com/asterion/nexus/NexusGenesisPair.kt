package com.asterion.nexus

import org.json.JSONObject
import java.util.UUID

/** Separate inspection authority. It is not a Genesis issuance, E07 package,
 * owner trust root, release, grounding or execution grant. */
internal class NexusGenesisPair private constructor(
    val target:Member,val resolver:Member,val host:String,val operator:String,
    val notBefore:Long,val expires:Long,val digest:String
){
    data class Member(val job:String,val profile:String,val request:String,val checkpoint:String,
                      val approval:String,val model:String,val selector:String)
    companion object{
        private val p=NexusCorpusProtocol
        private val memberKeys=setOf("job","profile","requestSha256","checkpointSha256","approvalBinding","modelRevision","selectorDigest")
        private val fields=setOf("schema","target","resolver","hostSpkiPin","operatorSpkiPin","notBeforeUtcMs","expiresAtUtcMs")
        private fun JSONObject.pin(key:String)=NexusGenesisInput.hash(get(key) as String)
        private fun member(row:JSONObject):Member{
            require(row.keys().asSequence().toSet()==memberKeys)
            val id=row.get("job") as String
            val uuid=UUID.fromString(id)
            require(uuid.toString()==id&&uuid.version()==4&&uuid.variant()==2)
            return Member(id,row.get("profile") as String,row.pin("requestSha256"),row.pin("checkpointSha256"),
                row.pin("approvalBinding"),row.pin("modelRevision"),row.pin("selectorDigest"))
        }
        fun parse(raw:String,expected:String,now:Long):NexusGenesisPair{
            require(raw.length in 1..4096&&p.digest(raw)==expected)
            val q=JSONObject(raw)
            // Android's JSONObject.quote escapes '/' unlike desktop org.json.
            // Every authorized string has a strict ASCII grammar.
            require(q.keys().asSequence().toSet()==fields&&q.get("schema")=="asterion.initial-native-resolver-pair/1"&&
                raw==p.canonical(q).replace("\\/","/"))
            val target=member(q.getJSONObject("target"))
            val resolver=member(q.getJSONObject("resolver"))
            val host=q.pin("hostSpkiPin")
            val operator=q.pin("operatorSpkiPin")
            require(target.profile.matches(Regex("E0[1-9]"))&&target.profile!="E07"&&resolver.profile=="E07"&&host!=operator&&
                target.job!=resolver.job&&target.request!=resolver.request&&target.checkpoint!=resolver.checkpoint&&
                target.model!=resolver.model&&target.selector!=resolver.selector)
            fun timestamp(key:String)=NexusNativeTaskOptions.positiveInteger(q,key).also{require(it<=9_007_199_254_740_991L)}
            return NexusGenesisPair(target,resolver,host,operator,timestamp("notBeforeUtcMs"),timestamp("expiresAtUtcMs"),
                expected).also{it.requireCurrent(now)}
        }
    }
    val lockOrder get()=listOf(target.job,resolver.job).sorted()
    fun requireCurrent(now:Long){require(now>=notBefore&&now<expires){"Resolver inspection authority is inactive."}}

    fun receipt(row:JSONObject,now:Long):JSONObject{
        requireCurrent(now)
        require(row.get("schema")=="asterion.initial-native-resolver-inspection/1"&&
            row.get("scopeSha256")==digest&&row.get("profile")==target.profile&&row.get("job")==target.job&&
            row.get("resolverJob")==resolver.job&&row.get("resolverRevision")==resolver.model&&
            row.get("modelRevision")==target.model&&row.get("hostSpkiPin")==host&&row.get("operatorSpkiPin")==operator&&
            NexusNativeTaskOptions.positiveInteger(row,"expiresAtUtcMs")==expires)
        for(field in listOf("packageCreated","accepted","canonicalWrite","qualityVerified","executionGranted"))
            require(row.get(field)==false)
        return row
    }
}
