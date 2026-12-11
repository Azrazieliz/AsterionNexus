package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Independent, owner-selected control and the operator's signed lowering of
 * OwnedNeutralMaterializer.stage. It cannot supply runtime paths or grants.
 * Payload bytes are passed by descriptor, never embedded in Android JSON. */
internal object NexusFirstPlan {
    private val p=NexusCorpusProtocol
    private val knowledge=mapOf(
        "K01" to "character.correspondence","K02" to "methodology.produce",
        "K03" to "theme.construct","K04" to "style.apply","K05" to "artist.develop",
        "K06" to "motion.evaluate","K07" to "taxonomy.traverse")
    val profiles=knowledge.keys+(1..9).map{"E0"+it}
    data class Plan(val profile:String,val namespace:String,val planSha:String,val operator:String,
                    val authoritySha:String,val epoch:Long,val sourceBytes:Long,val maximum:Long,val admission:NexusNativeTaskOptions.Admission,
                    val objectId:String,val operations:Int,val payload:JSONObject,val original:JsonObject,
                    val previous:JSONObject?,val priorLimit:Long,val proof:JSONObject?,val checker:JSONObject?)
    private fun keys(row:JSONObject)=row.keys().asSequence().toSet()
    private fun hex(value:String):ByteArray{
        require(value.length in 2..1024&&value.length%2==0&&value.all{it in "0123456789abcdef"})
        return ByteArray(value.length/2){value.substring(2*it,2*it+2).toInt(16).toByte()}
    }
    internal fun verify(publicKey:String,signature:String,raw:String):String{
        val key=hex(publicKey)
        val operator=KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(key)) as ECPublicKey
        require(operator.params.curve.field.fieldSize==256&&operator.encoded.contentEquals(key))
        require(Signature.getInstance("SHA256withECDSA").run{
            initVerify(operator);update(p.utf8(raw));verify(hex(signature))
        }){"First-file operator or checker signature differs"}
        return p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(key))
    }
    fun parse(authority:String,raw:String):Plan{
        val grant=JSONObject(Json.parseToJsonElement(authority).jsonObject.toString())
        val creator=grant.getString("profile")=="E09"
        val prior=grant.getString("profile")!="K01"
        val extras=(if(prior)setOf("previous","maximumPriorBytes") else emptySet())+
            (if(creator)setOf("preCreator")else emptySet())
        require(keys(grant)==setOf("schema","construct","writePrivate","phaseGrants","profile","namespace","planSha256",
            "operatorSpkiHex","signatureDerHex","maximumCandidateBytes","maximumSourceBytes","authorityEpoch","opening")+extras)
        require(grant.getString("schema")=="nexus.first-file-grant/1"&&grant.get("construct")==true&&grant.get("writePrivate")==true)
        val phases=grant.getJSONArray("phaseGrants")
        require(phases.length()==3&&(0..2).map{phases.getString(it)}.toSet()==
            setOf("private_fixture_construction","product_execution","independent_evaluation")){"Separate construction, execution and independent evaluation grants required"}
        val digest=p.digest(raw)
        require(digest==grant.getString("planSha256")){"The selected lowering differs from the independent owner's pin"}
        val operatorPin=verify(grant.getString("operatorSpkiHex"),grant.getString("signatureDerHex"),raw)
        val original=Json.parseToJsonElement(raw).jsonObject
        val q=JSONObject(original.toString())
        require(keys(q)==setOf("schema","profile","namespace","authorityEpoch","records","exports",
            "ownedRoots","evidenceRoots","dependencies","discovery","chunks")+(if(creator)setOf("seedObservationSha256") else emptySet()))
        require(q.getString("schema")=="nexus.first-file-plan/1")
        val profile=q.getString("profile");val namespace=q.getString("namespace")
        val uuid=UUID.fromString(namespace)
        require(uuid.version()==4&&uuid.variant()==2&&uuid.toString()==namespace&&profile in profiles&&
            profile==grant.getString("profile")&&namespace==grant.getString("namespace"))
        val previous=NexusFirstOrder.previous(profile,grant.optJSONObject("previous"))
        val priorLimit=if(prior)NexusNativeTaskOptions.positiveInteger(grant,"maximumPriorBytes")else 0L
        val proof=if(creator)NexusFirstOrder.proof(grant.getJSONObject("preCreator"),operatorPin,namespace,
            q.getString("seedObservationSha256"))else null
        val epoch=p.integer(grant,"authorityEpoch",0,Long.MAX_VALUE)
        require(p.integer(q,"authorityEpoch",0,Long.MAX_VALUE)==epoch)
        val opening=grant.getJSONObject("opening")
        p.keys(opening,setOf("trustedKeys","revokedKeys","minimumEpochs","resources","maximumStoreBytes"))
        require(opening.has("resources")&&opening.has("maximumStoreBytes"))
        val admission=NexusNativeTaskOptions.parse(opening.toString())
        val roots=admission.trust.getJSONObject("trustedKeys")
        require(keys(roots)==setOf(namespace)&&roots.getJSONArray(namespace).length()==1){"Select exactly one independent package signer"}
        val maximum=NexusNativeTaskOptions.positiveInteger(grant,"maximumCandidateBytes")
        val ceiling=NexusNativeTaskOptions.positiveInteger(grant,"maximumSourceBytes")
        require(maximum<=admission.maximumStoreBytes)
        val discovery=q.getJSONObject("discovery")
        require(!discovery.has("privateClinicalDraft")&&!discovery.has("nexusFirstFile")&&!discovery.has("nexusAcquisitionBinding"))
        q.getJSONArray("ownedRoots");q.getJSONArray("evidenceRoots")
        require(q.getJSONArray("dependencies").length()==0){"Direct initial authoring requires a self-contained source, not a completed Creator"}
        val chunks=q.getJSONArray("chunks")
        val spans=linkedMapOf<String,JSONObject>()
        require(chunks.length() in 1..100000)
        var extent=0L
        for(i in 0 until chunks.length()){
            val row=chunks.getJSONObject(i)
            require(keys(row)==setOf("kind","offset","length","expectedDigest","expectedSha256"))
            p.integer(row,"kind",1,65535)
            require(p.integer(row,"offset",0,ceiling)==extent){"First-file source spans must be exact, contiguous and ordered"}
            extent=Math.addExact(extent,NexusNativeTaskOptions.positiveInteger(row,"length"))
            val id=row.getString("expectedDigest")
            require(extent<=ceiling&&p.sha.matches(id)&&p.sha.matches(row.getString("expectedSha256")))
            val prior=spans.put(id,row)
            if(prior!=null)require(listOf("kind","length","expectedSha256").all{prior.get(it)==row.get(it)})
        }
        val records=q.getJSONObject("records")
        require(keys(records)==setOf("objects","assertions","relations","mechanisms"))
        val exports=q.getJSONObject("exports")
        val id=exports.getJSONObject("asterion.profile").getString("object")
        val count=admitOwned(profile,id,records,exports,spans)
        return Plan(profile,namespace,digest,operatorPin,p.digest(authority),epoch,extent,maximum,admission,id,count,q,
            original,previous,priorLimit,proof,grant.optJSONObject("preCreator"))
    }

    /** Reject empty profiles, procedural substitutes and unbound parameter
     * lists before any signing. Native construction verifies the real chunk
     * bytes, typed closure and derivative; none of these checks grade quality. */
    internal fun admitOwned(profile:String,id:String,records:JSONObject,exports:JSONObject,spans:Map<String,JSONObject>):Int{
        val objects=records.getJSONObject("objects")
        val root=objects.getJSONObject(id)
        require(root.getString("type")=="asterion:profile")
        val payload=root.getJSONObject("payload")
        val data=payload.getJSONObject("data");val operations=payload.getJSONObject("operations")
        fun span(ref:JSONObject):JSONObject{
            val actual=checkNotNull(spans[ref.getString("chunk")]){"Missing actual owned chunk"}
            require(ref.getInt("kind")==6&&actual.getInt("kind")==6&&ref.getLong("bytes")==actual.getLong("length"))
            return actual
        }
        fun mechanism(name:String,type:String):JSONObject{
            val entry=operations.getString(name)
            val m=records.getJSONObject("mechanisms").getJSONObject(entry)
            require(m.getString("type")==type)
            val body=m.getJSONObject("payload")
            require(body.getString("abi")=="asterion.native/1"&&body.getString("origin")=="asterion-developed"&&
                span(body.getJSONObject("body")).getString("expectedSha256")==body.getString("bodySha256"))
            return body
        }
        val domain=knowledge[profile]
        val required=linkedMapOf<String,String>()
        if(domain!=null){
            require(data.getJSONObject(domain.substringBefore('.')).length()>0)
            require(operations.getString(domain)==exports.getJSONObject(domain).getString("object"))
            val body=mechanism(domain,"owned:knowledge-closure")
            require(body.getJSONObject("contract").getString("id")=="asterion."+domain+"/1")
            val program=objects.getJSONObject(body.getString("program"))
            require(program.getString("type")=="owned:native-program"&&
                program.getJSONObject("payload").getString("schema")=="asterion.program/1"&&
                program.getJSONObject("payload").getJSONObject("body").length()>0)
            if(data.has("initialOwnedSpecialists")){
                val specialists=data.getJSONObject("initialOwnedSpecialists")
                for(name in specialists.keys())required[name]=specialists.getString(name)
            }
        }else{
            val acquired=data.getJSONObject("initialOwnedAcquisition")
            require(profile in profiles&&acquired.getString("profile")==profile&&acquired.get("qualityAccepted")==false&&
                p.sha.matches(acquired.getString("selectorDigest")))
            val names=acquired.getJSONArray("primaryOperations")
            val sorted=(0 until names.length()).map{names.getString(it)}
            require(sorted.isNotEmpty()&&sorted==sorted.distinct().sorted())
            sorted.forEach{required[it]=acquired.getString("modelRevision")}
        }
        val targets=mutableSetOf<String>();val weighted=mutableSetOf<String>()
        for((name,revision)in required){
            require(p.sha.matches(revision)&&targets.add(operations.getString(name)))
            val body=mechanism(name,"owned:learned-closure")
            require(body.getString("nativeModelRevision")==revision&&body.getString("acquisitionState") in setOf("accepted","trained_candidate")&&
                body.getJSONArray("evidence").length()>0)
            val program=objects.getJSONObject(body.getString("program"))
            require(program.getString("type") in setOf("owned:sequence-program","owned:tensor-program"))
            val code=program.getJSONObject("payload")
            val trained=body.getJSONObject("parameterAcquisition")
            val parameters=body.getJSONObject("parameters")
            val seen=mutableSetOf<String>()
            for(part in listOfNotNull(code,code.optJSONObject("forward"),code.optJSONObject("encoder"),code.optJSONObject("field"))){
                val table=part.optJSONObject("parameters")?:continue
                for(slot in table.keys()){
                    val used=table.getJSONObject(slot);val key=used.getString("owned_name")
                    val owned=parameters.getJSONObject(key)
                    require(listOf("dtype","shape","bytes","chunks","sha256").all{p.canonical(used.get(it))==p.canonical(owned.get(it))})
                    val shape=used.getJSONArray("shape");var bytes=4L
                    for(i in 0 until shape.length()){
                        val width=shape.getLong(i);require(width>0);bytes=Math.multiplyExact(bytes,width)
                    }
                    require(used.getString("dtype")=="<f4"&&bytes==used.getLong("bytes")&&p.sha.matches(used.getString("sha256")))
                    val refs=used.getJSONArray("chunks");var count=0L
                    for(i in 0 until refs.length())count=Math.addExact(count,span(refs.getJSONObject(i)).getLong("length"))
                    val history=trained.getJSONObject(key)
                    require(count==bytes&&NexusNativeTaskOptions.positiveInteger(history,"updates")>0&&
                        history.getJSONArray("evidence").length()>0&&history.getJSONArray("objectives").length()>0)
                    seen.add(key)
                }
            }
            require(seen==keys(trained))
            if(seen.isNotEmpty())weighted.add(revision)
        }
        require(weighted==required.values.toSet()){"An owned acquired inference path with real parameter spans is required"}
        return operations.length()
    }
}
