package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.PublicKey

/** A separately signed E09 purpose and a separately enrolled observer. The
 * gate is not an enrollment source. Only an exact, reopened chain can build
 * this capability. No user-provided plan, pack or key is signed here. */
internal class NexusGenesisCreator private constructor(
    private val pair:NexusGenesisPair,private val raw:ByteArray,private val statement:ByteArray,
    private val signature:ByteArray,private val checker:PublicKey
){
    data class Summary(val scopeSha256:String,val planSha256:String,val seedObservationSha256:String,
                       val sourceBytes:Long?,val verificationSha256:String?)
    companion object{
        private val p=NexusCorpusProtocol
        private val roles=NexusFirstPlan.profiles.takeWhile{it!="E09"}
        // Bound both the outer document and the separately signed JSON string
        // before passing them to Android's recursive parser.
        private fun document(text:String):JSONObject{
            var quote=false;var escape=false;var depth=0
            for(ch in text)when{
                escape->escape=false
                quote&&ch=='\\'->escape=true
                ch=='"'->quote=!quote
                !quote&&(ch=='{'||ch=='[')->require(++depth<=32)
                !quote&&(ch=='}'||ch==']')->require(--depth>=0)
            }
            require(!quote&&!escape&&depth==0)
            return JSONObject(text)
        }
        internal fun checkGate(pair:NexusGenesisPair,raw:ByteArray,enrolledChecker:PublicKey):JSONObject{
            val policy=requireNotNull(pair.lowering)
            require(pair.target.profile=="E09"&&pair.resolver.profile=="E07"&&
                raw.size in 1..(256 shl 10)&&NexusGenesisInput.sha(raw)==policy.creatorGateSha256)
            val gate=document(NexusGenesisInput.exact(raw,256 shl 10))
            require(gate.keys().asSequence().toSet()==setOf("schema","predecessors","preCreator")&&
                gate.get("schema")=="asterion.initial-native-pre-creator-gate/1")
            val witness=gate.getJSONObject("preCreator")
            val spki=enrolledChecker.encoded
            require(spki.size==91&&p.hex(spki).startsWith("3059301306072a8648ce3d020106082a8648ce3d03010703420004")&&
                witness.get("checkerSpkiHex")==p.hex(spki)&&NexusGenesisInput.sha(spki) !in setOf(pair.operator,pair.host))
            val signed=witness.get("signed") as String
            document(signed)
            val proof=NexusFirstOrder.proof(witness,pair.operator,policy.namespace,p.digest(signed))
            val rows=gate.getJSONArray("predecessors")
            require(rows.length()==15&&roles.size==15)
            val owners=mutableSetOf(policy.namespace,pair.target.job,pair.resolver.job)
            val files=mutableSetOf<String>()
            for(i in roles.indices){
                val row=rows.getJSONObject(i)
                NexusFirstOrder.previous(roles.getOrNull(i+1)?:"E09",row)
                require(owners.add(row.getString("namespace"))&&files.add(row.getString("candidateSha256")))
                for(k in listOf("revision","manifestChunk","closureDigest","candidateSha256"))
                    require(NexusGenesisInput.hash(row.get(k) as String) !in policy.heldOut)
                if(roles[i]=="K06")require(p.same(proof.getJSONObject("seed"),row))
            }
            return gate
        }
        fun authorize(c:Context,pair:NexusGenesisPair,gateUtf8:ByteArray,enrolledChecker:PublicKey,
                      maximumPriorBytes:Long,resources:JSONObject,s:CancellationSignal):NexusGenesisCreator{
            require(gateUtf8.size in 1..(256 shl 10)&&maximumPriorBytes>0)
            val raw=gateUtf8.clone()
            val gate=checkGate(pair,raw,enrolledChecker)
            val witness=gate.getJSONObject("preCreator")
            val rows=gate.getJSONArray("predecessors")
            val statement=witness.getString("signed")
            val proof=document(statement)
            val signature=witness.getString("signatureDerHex")
            require(signature.length in 2..256&&signature.length%2==0)
            val bytes=ByteArray(signature.length/2){signature.substring(it*2,it*2+2).toInt(16).toByte()}
            val actual=NexusFirstOrder.creatorChain(c,requireNotNull(pair.lowering).namespace,rows.getJSONObject(14),
                maximumPriorBytes,resources,proof,s)
            require(p.canonical(JSONArray(actual))==p.canonical(rows)){"The signed Creator predecessor roster changed."}
            return NexusGenesisCreator(pair,raw,p.utf8(statement),bytes,enrolledChecker)
        }
    }

    fun witness():Array<Any> = arrayOf(raw.clone(),statement.clone(),signature.clone(),checker)

    fun observe(dir:File,target:NexusGenesisInput,resolver:NexusGenesisInput,scope:ByteArray,proof:ByteArray,
                operator:PublicKey,material:NexusGenesisJournal.Material?,live:()->Unit):Summary{
        val policy=requireNotNull(pair.lowering)
        require(pair.digest==NexusGenesisInput.sha(scope)&&target.job==pair.target.job&&resolver.job==pair.resolver.job)
        val seed=NexusGenesisInput.sha(statement)
        fun plan(bytes:ByteArray):JSONObject{
            val row=JSONObject(NexusJournalWire.planText(bytes))
            require(row.get("schema")=="nexus.first-file-plan/1"&&row.get("profile")=="E09"&&
                row.get("namespace")==policy.namespace&&row.get("seedObservationSha256")==seed&&
                p.integer(row,"authorityEpoch",0,Long.MAX_VALUE)==policy.epoch&&row.getJSONArray("dependencies").length()==0)
            fun pins(member:NexusGenesisPair.Member)=JSONObject().put("requestSha256",member.request)
                .put("checkpointSha256",member.checkpoint).put("modelRevision",member.model).put("selectorDigest",member.selector)
            val actual=row.getJSONObject("discovery")
            val decoder=actual.getJSONObject("requestResolver")
            val resolverPins=pins(pair.resolver).put("job",pair.resolver.job).put("scopeSha256",pair.digest)
                .put("tokenizerRevision",NexusGenesisInput.hash(decoder.get("tokenizerRevision") as String))
            require(p.same(actual.getJSONObject("initialOwnedRegistry"),pins(pair.target))&&p.same(decoder,resolverPins))
            return row
        }
        live()
        if(material==null)return NexusGenesisSound.disposable(dir,policy.maximum,live){out,input->
            val lowered=target.lowerCreator(resolver,scope,proof,operator,this,out)
            live()
            val size=input.channel.size()
            require(size in 1..policy.maximum)
            NexusGenesisJobs.verifyStream(input,size,plan(lowered).getJSONArray("chunks"),true,live)
            Summary(pair.digest,NexusGenesisInput.sha(lowered),seed,size,null)
        }
        require(material.plan.size in 1..NexusJournalWire.plan&&material.lineage.size in 1..(256 shl 10)&&
            material.signature.size in 1..128&&material.lineageSignature.size in 1..128)
        val signed=NexusGenesisJournal.Material(material.plan.clone(),material.signature.clone(),
            material.lineage.clone(),material.lineageSignature.clone())
        // Files authenticates both signatures, exact lineage gate and the
        // entire reconstructed plan before any signed-plan JSON is consumed.
        val result=target.verifyCreator(resolver,scope,proof,operator,this,signed)
        live()
        plan(signed.plan)
        val hash=NexusGenesisInput.sha(signed.plan)
        val expected=JSONObject().put("schema","asterion.initial-native-genesis-pair-verification/1")
            .put("scopeSha256",pair.digest).put("lineageSha256",NexusGenesisInput.sha(signed.lineage)).put("planSha256",hash)
            .put("namespace",policy.namespace).put("profile","E09").put("job",pair.target.job)
            .put("modelRevision",pair.target.model).put("selectorDigest",pair.target.selector)
            .put("resolverJob",pair.resolver.job).put("resolverRevision",pair.resolver.model)
            .put("resolverSelectorDigest",pair.resolver.selector).put("operatorSpkiPin",pair.operator)
            .put("productionSourceBound",true).put("verified",true).put("packageCreated",false)
            .put("accepted",false).put("qualityVerified",false).put("canonicalWrite",false)
        require(p.same(result,expected))
        return Summary(pair.digest,hash,seed,null,p.digest(result))
    }
}
