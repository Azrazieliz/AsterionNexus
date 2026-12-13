package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.asterion.runtime.InitialAcquisition
import org.json.JSONObject

/** Independently observed deficiencies may select an isolated next experiment.
 * They never authorize data access, training, file activation or publication. */
internal object NexusLearningDiagnosis {
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    private const val SELECTION="nexus.independent-intervention-selection/1"

    fun importDiagnosis(c:Context,pin:NexusPrivateReviewSource.Binding,uri:Uri,signal:CancellationSignal):JSONObject {
        val bytes=checkNotNull(c.contentResolver.openInputStream(uri)).use { input ->
            val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(65536)
            while(true){signal.throwIfCanceled();val n=input.read(buffer);if(n<0)break
                require(out.size().toLong()+n<=3L*1024*1024){"Diagnosis exceeds the independent review memory allowance"}
                out.write(buffer,0,n)}
            out.toByteArray()
        }
        val raw=JSONObject(NexusGenesisInput.exact(bytes,3 shl 20))
        val envelope=raw.optJSONObject("diagnosis")?:raw
        val verified=NexusCompetenceQualification.verifyDiagnosis(c,pin,envelope,signal)
        store.attachDiagnosis(c,pin,envelope,verified,signal)
        return verified
    }
    fun replay(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):JSONObject? {
        val retained=store.diagnosis(c,pin)?:return null
        val verified=NexusCompetenceQualification.verifyDiagnosis(c,pin,retained.getJSONObject("envelope"),signal)
        require(p.same(verified,retained.getJSONObject("verification"))){"Independent diagnosis authority or content changed"}
        return verified
    }
    fun actions(verified:JSONObject):List<JSONObject> {
        val rows=verified.getJSONArray("actions")
        return (0 until rows.length()).map{rows.getJSONObject(it)}.also { values ->
            require(values.map{NexusGenesisInput.hash(it.getString("id"))}.toSet().size==values.size)
        }
    }
    fun executable(profile:String,action:JSONObject):Boolean {
        if(action.optString("kind")=="component-expansion")return action.optJSONObject("architecturePlan")!=null
        if(action.optString("kind")!="selective-refinement")return false
        val roles=if(profile=="E07")NexusGenesisWriting.focuses else NexusFullAcquisition.route(profile)?.roles?:return false
        val components=action.optJSONArray("components")?:return false
        return components.length()==1&&components.getString(0) in roles
    }
    /** These interventions reuse a genuine signed private learning origin.
     * Embedded-only recovery can establish a new origin through a complete
     * separately approved job; it cannot invent this historical journal. */
    fun sourceAvailable(c:Context,profile:String):Boolean {
        val journal=store.operationalJournal(c,profile)?:return false
        if(journal.optBoolean("weightsOnly"))return false
        return try{NexusCreatorTraining.architectureSource(c,profile).getString("profile")==profile}
        catch(_:Exception){false}
    }
    private fun expansion(c:Context,profile:String,action:JSONObject,signal:CancellationSignal):JSONObject {
        signal.throwIfCanceled()
        val parent=NexusCreatorTraining.architectureSource(c,profile)
        val plan=action.getJSONObject("architecturePlan")
        val expanded=JSONObject(InitialAcquisition.expandArchitecture(NexusSymbolicRequest.value(parent.getJSONObject("proposal")),
            NexusSymbolicRequest.value(plan)).toString(Charsets.UTF_8))
        val growth=expanded.getJSONObject("architecture").getJSONObject("source").getJSONObject("nativeEvolution")
        return JSONObject().put("plan",p.copy(plan)).put("parentRequest",NexusCreatorTraining.architectureSourceDigest(c,profile))
            .put("parametersAdded",growth.getLong("newLearnedParameters")).put("description","Independently observed component expansion experiment")
    }
    // A prospectively controlled finding can drive a single intervention.
    // Association-only hints, ambiguous choices and unimplemented arms stop
    // here. Verify the review again under the same lease used by selection.
    fun followControlled(c:Context,pin:NexusPrivateReviewSource.Binding,verified:JSONObject,signal:CancellationSignal):String{
        val supported=actions(verified).filter{
            it.optJSONObject("basis")?.optString("kind")=="prospectively-controlled-intervention-benefit"
        }
        val only=supported.singleOrNull()?.takeIf{executable(pin.profile,it)}
            ?:return "No unique supported intervention. Trial kept for review."
        select(c,pin,only.getString("id"),signal,verified.getString("diagnosisDigest"))
        return "Trial archived. Selected "+only.getString("kind")+" for the next separately approved acquisition."
    }
    fun select(c:Context,pin:NexusPrivateReviewSource.Binding,id:String,signal:CancellationSignal,expectedDiagnosis:String?=null) {
        store.learningLease(c,pin.profile){
            require(sourceAvailable(c,pin.profile)){
                "First establish a recoverable private learning origin through a complete approved recovery job; this baseline has no supported journal for a selective intervention"
            }
            val verified=checkNotNull(replay(c,pin,signal)){"Attach independently authenticated diagnostic evidence first"}
            if(expectedDiagnosis!=null)require(verified.getString("diagnosisDigest")==expectedDiagnosis){"The reviewed trial changed"}
            val action=actions(verified).single{it.getString("id")==id}
            require(executable(pin.profile,action)){"This diagnosis requires investigation or a separately supported construction path"}
            require(action.getBoolean("candidateOnly")&&action.getBoolean("requiresFreshEvidence")&&
                action.getBoolean("qualificationRequired")&&!action.getBoolean("causalClaim"))
            val built=if(action.getString("kind")=="component-expansion")expansion(c,pin.profile,action,signal)else null
            store.selectDiagnosedIntervention(c,pin,verified,action,built,signal)
        }
    }
    /** Recheck a retained recommendation when preparing a NEW approved job.
     * Resumption keeps the original signed acquisition and its own lineage. */
    fun requireSelection(c:Context,profile:String,signal:CancellationSignal) {
        val selected=store.interventionSelection(c,profile)?:return
        require(selected.getString("schema")==SELECTION)
        val pin=store.retainedBinding(c,profile,selected.getString("trial"))
        val verified=checkNotNull(replay(c,pin,signal))
        require(verified.getString("diagnosisDigest")==selected.getString("diagnosisDigest")&&
            verified.getString("baselineSha256")==selected.getString("baseline"))
        val action=actions(verified).single{it.getString("id")==selected.getString("action")}
        require(action.getString("kind")==selected.getString("kind")&&executable(profile,action))
        if(action.getString("kind")=="selective-refinement")require(action.getJSONArray("components").getString(0)==selected.getString("component"))
        else require(p.digest(action.getJSONObject("architecturePlan"))==selected.getString("architecturePlanDigest"))
    }
    /** A targeted refinement must not quietly acquire the meaning of a new
     * representation/window migration between selection and enrollment. */
    fun requirePrepared(c:Context,profile:String,reviewed:JSONObject,parent:JSONObject) {
        val selected=store.interventionSelection(c,profile)?:return
        if(selected.getString("kind")!="selective-refinement")return
        val old=parent.getJSONObject("proposal").getJSONObject("architecture")
        val next=reviewed.getJSONObject("proposal").getJSONObject("architecture")
        for(key in listOf("profile","programs","boundaries"))require(p.canonical(old.get(key))==p.canonical(next.get(key))){
            "The selected diagnostic refinement requires its original representation; clear that selection before a different architecture experiment"
        }
        val a=old.getJSONObject("parameters");val z=next.getJSONObject("parameters")
        require(a.keys().asSequence().toSet()==z.keys().asSequence().toSet())
        for(name in a.keys())for(key in listOf("dtype","shape"))
            require(p.canonical(a.getJSONObject(name).get(key))==p.canonical(z.getJSONObject(name).get(key)))
        val before=old.getJSONObject("source");val after=next.getJSONObject("source")
        val semantic=(before.keys().asSequence()+after.keys().asSequence()).filter{it.endsWith("Profile")}.toSet()+
            setOf("ownedArchitecture","parameterNames","nativeEvolution")
        for(key in semantic)require(p.canonical(before.opt(key))==p.canonical(after.opt(key)))
        require(p.canonical(before.optJSONObject("ownedAssets")?.opt("tokenizer"))==
            p.canonical(after.optJSONObject("ownedAssets")?.opt("tokenizer")))
    }
}
