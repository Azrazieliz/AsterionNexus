package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject

/** Historical independently reviewed benchmark roster only. Ordinary
 * integrated preparation does not call this predecessor verifier.
 * Use the exact initial_seed roster and the pre-Creator observation, not
 * the final D23 proof (which necessarily includes the not-yet-built E09). */
internal object NexusFirstOrder {
    private val p=NexusCorpusProtocol
    private val order=NexusFirstPlan.profiles.toList()
    private fun keys(row:JSONObject)=row.keys().asSequence().toSet()
    private val pins=setOf("revision","manifestChunk","candidateSha256","closureDigest")
    fun portable(row:JSONObject):JSONObject=JSONObject().apply{
        for(k in listOf("namespace","profile","revision","manifestChunk","closureDigest"))put(k,row.getString(k))
        put("candidateSha256",row.getString("sha256"))
    }
    internal fun previous(profile:String,predecessor:JSONObject?):JSONObject?{
        val ordinal=order.indexOf(profile)
        require(ordinal>=0)
        if(ordinal==0){require(predecessor==null);return null}
        val prev=checkNotNull(predecessor){"The previous first-edition receipt is required: "+order[ordinal-1]}
        require(keys(prev)==pins+setOf("profile","namespace")&&prev.getString("profile")==order[ordinal-1]&&
            p.uuid.matches(prev.getString("namespace"))&&pins.all{p.sha.matches(prev.getString(it))}){
            "The first roster must follow K01 through K07, then E01 through E09"
        }
        return prev
    }

    /** Only the protected operator runs the independently enrolled D23
     * instruments. The owner separately pins their exact frozen assignments,
     * public verification key and task hashes, never a candidate verdict. */
    fun proof(authority:JSONObject,operator:String,namespace:String,expected:String):JSONObject{
        require(keys(authority)==setOf("signed","signatureDerHex","checkerSpkiHex","frozen"))
        val raw=p.text(authority,"signed",96*1024)
        require(p.digest(raw)==expected)
        val key=NexusFirstPlan.verify(authority.getString("checkerSpkiHex"),authority.getString("signatureDerHex"),raw)
        require(key!=operator){"The lowering operator cannot certify its own K06 trial"}
        val proof=JSONObject(raw)
        require(keys(proof)==setOf("schema","creatorNamespace","seed","seedObservation")&&
            proof.getString("schema")=="nexus.pre-creator-observation/1"&&proof.getString("creatorNamespace")==namespace)
        previous("K07",proof.getJSONObject("seed"))
        val observation=proof.getJSONObject("seedObservation")
        val frozen=authority.getJSONObject("frozen")
        require(keys(frozen)==setOf("profile","gate","fixtures","identity","requestDigest","truthDigest","workedEquations","instruments")){
            "Supply only the frozen D23 receipt pins, never protected truth"
        }
        require(frozen.getString("profile")=="K06"&&frozen.getString("gate")=="G11"&&
            frozen.getJSONArray("fixtures").length()==1&&frozen.getJSONArray("fixtures").getString(0)=="D23"&&
            p.text(observation,"task")==p.text(frozen,"identity")&&p.sha.matches(observation.getString("observedSeedDigest")))
        for(field in listOf("requestDigest","truthDigest"))require(p.sha.matches(observation.getString(field))&&
            observation.getString(field)==frozen.getString(field))
        val actual=observation.getJSONObject("instruments")
        val allocation=frozen.getJSONObject("instruments")
        val metrics=setOf("analytic_mechanisms","honest_entry_status")
        val equations=frozen.getJSONArray("workedEquations")
        val equationNames=(0 until equations.length()).map{equations.getString(it)}
        require(equationNames==listOf("D23/seed_tip_endpoint_metres","D23/seed_tip_endpoint_velocity_metres_per_second")&&
            keys(allocation)==metrics+equationNames&&keys(actual)==keys(allocation))
        for(name in keys(actual)){
            val witness=actual.getJSONObject(name);val assigned=allocation.getJSONObject(name)
            require(assigned.getString("kind")=="exact"&&assigned.getString("identity")==
                (if(name in metrics)"G11/D23/K06/"+name else name))
            require(p.text(witness,"owner")==assigned.getString("owner")&&
                witness.getString("revision")==assigned.getString("revision")&&p.sha.matches(witness.getString("revision"))&&
                p.sha.matches(witness.getString("inputDigest"))&&!witness.isNull("receipt"))
            val receipt=witness.get("receipt")
            require((receipt is String&&receipt.isNotBlank())||(receipt is JSONObject&&receipt.length()>0))
        }
        return proof
    }
    /** Recheck after the donor independently reopened this exact signed
     * discovery binding. Preserve the original detached bytes, not a freshly
     * re-encoded reconstruction of the observer's JSON. */
    fun reverify(row:JSONObject):JSONObject{
        require(row.getString("profile")=="E09")
        val binding=row.getJSONObject("binding")
        val authority=row.getJSONObject("preCreator")
        require(p.digest(authority)==binding.getString("checkerPin"))
        val checked=proof(authority,binding.getString("operatorSpkiPin"),row.getString("namespace"),
            binding.getString("seedObservationSha256"))
        require(p.same(checked,row.getJSONObject("seedObservation")))
        return checked
    }
    fun verify(c:Context,plan:NexusFirstPlan.Plan,s:CancellationSignal){
        chain(c,plan.profile,plan.namespace,plan.previous,plan.priorLimit,plan.admission,plan.proof,s)
    }
    /** The internally lowered route verifies the entire signed predecessor
     * chain before authorizing any writes. External authoring is unchanged. */
    internal fun chain(c:Context,profile:String,namespace:String,previousPin:JSONObject?,priorLimit:Long,
                       admission:NexusNativeTaskOptions.Admission,proof:JSONObject?,s:CancellationSignal,
                       all:Boolean=false):List<JSONObject> =
        readChain(c,profile,namespace,previousPin,priorLimit,NexusNativeTaskOptions.sessionBudget(admission),proof,s,all)

    /** Preparation only: no synthetic trust, package signing or execution grant. */
    internal fun soundChain(c:Context,namespace:String,previousPin:JSONObject,priorLimit:Long,resources:JSONObject,
                            s:CancellationSignal)=readChain(c,"E05",namespace,previousPin,priorLimit,
        NexusNativeTaskOptions.readBudget(resources),null,s,true)

    internal fun creatorChain(c:Context,namespace:String,previousPin:JSONObject,priorLimit:Long,
                              resources:JSONObject,proof:JSONObject,s:CancellationSignal)=
        readChain(c,"E09",namespace,previousPin,priorLimit,NexusNativeTaskOptions.readBudget(resources),proof,s,true)

    private fun readChain(c:Context,profile:String,namespace:String,previousPin:JSONObject?,priorLimit:Long,
                          budget:JSONObject,proof:JSONObject?,s:CancellationSignal,all:Boolean):List<JSONObject>{
        val verified=mutableListOf<JSONObject>()
        val role=order.indexOf(profile)
        val owners=mutableSetOf(namespace)
        var expected=previous(profile,previousPin)
        var remaining=priorLimit
        for(i in role-1 downTo 0){
            val pin=checkNotNull(expected)
            val namespace=pin.getString("namespace")
            require(owners.add(namespace)){"Initial profiles require distinct owners"}
            val previous=NexusFirstFiles.receipt(c,p.digest(namespace))
            require(p.same(portable(previous),pin)&&previous.getString("profile")==order[i])
            val file=checkNotNull(NexusFirstFiles.baseline(c,order[i],namespace,pin.getString("revision"),
                pin.getString("candidateSha256"),remaining))
            remaining-=file.length()
            s.throwIfCanceled()
            // Reopen the signed immediate predecessor for every stage. At
            // first E09 independently recheck ALL fifteen private editions.
            if(all||i==role-1||profile=="E09"){
                val options=NexusNativeDocumentSession.validatedTrust(previous.getJSONObject("trust").toString())
                    .put("revision",pin.getString("revision")).put("preservedBaselineSha256",pin.getString("candidateSha256"))
                    .put("edit",false).put("compute",false).put("budget",budget)
                NativePackage.openEmbedded(file,options.toString(),NexusNativeHost.workspaceLibrary(c)).use{runtime->
                    val actual=NexusFirstRevision.verify(file,runtime,order[i],namespace,pin.getString("revision"),
                        pin.getString("candidateSha256"),priorLimit)
                    require(p.same(actual,pin))
                    val signed=JSONObject(runtime.request("{\"method\":\"inspect\"}")).getJSONObject("discovery").getJSONObject("nexusFirstFile")
                    require(p.same(previous.getJSONObject("binding"),signed)){"The retained predecessor chain changed"}
                }
            }
            if(profile=="E09"&&order[i]=="K06")require(p.same(checkNotNull(proof).getJSONObject("seed"),pin)){
                "The independent D23 observation does not cover the exact preserved K06"
            }
            verified+=pin
            expected=this.previous(order[i],previous.getJSONObject("binding").optJSONObject("previous"))
        }
        return verified.asReversed()
    }
}
