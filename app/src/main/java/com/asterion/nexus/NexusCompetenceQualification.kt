package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import org.asterion.runtime.NativePackage

/** Local paired probes diagnose a workload. Whole-revision selection also
 * requires the native independent authority's sealed competence certificate.
 * Import never enrolls a key or turns a candidate signature into authority. */
internal object NexusCompetenceQualification {
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables

    private fun independentReview(c:Context,pin:NexusPrivateReviewSource.Binding,method:String,field:String,
                                  value:JSONObject,signal:CancellationSignal,prior:JSONObject?=null):JSONObject {
        require(pin.kind=="integrated")
        val selected=store.retained(c,pin)
        val options=p.copy(selected.admission.trust).put("compute",true).put("edit",false)
            .put("revision",pin.revision).put("preservedBaselineSha256",pin.sha)
        val authority=checkNotNull(store.evaluatorTrust(c,pin.profile)){"Enroll an independent evaluator before accepting its observations"}
        options.put("competenceAuthorities",authority)
        NexusNativeTaskOptions.applyOpeningGrant(options,selected.admission)
        NexusNativeHost.initialize(c)
        return NativePackage.openEmbedded(store.file(c,pin),options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
            signal.throwIfCanceled()
            val result=JSONObject(native.request(NexusSymbolicRequest.signed(JSONObject().put("method",method)
                .put("expected",pin.revision).put(field,value).apply{if(prior!=null)put("predecessorCertificate",prior)}).toString(Charsets.UTF_8)))
            require(result.getString("candidate")==pin.revision&&
                result.getString("candidateSha256")==pin.sha&&result.getString("namespace")==pin.namespace&&
                result.getString("profile")==pin.profile&&!result.getBoolean("published"))
            result
            }finally{signal.setOnCancelListener(null)}
        }
    }

    fun verify(c:Context,pin:NexusPrivateReviewSource.Binding,certificate:JSONObject,signal:CancellationSignal,prior:JSONObject?=null):JSONObject =
        independentReview(c,pin,"nativeCompetenceReview","certificate",certificate,signal,prior).also {
            require(it.getString("schema")=="asterion.verified-competence/1")
        }

    internal fun verifyDiagnosis(c:Context,pin:NexusPrivateReviewSource.Binding,diagnosis:JSONObject,signal:CancellationSignal):JSONObject =
        independentReview(c,pin,"nativeLearningDiagnosisReview","diagnosis",diagnosis,signal).also {
            require(it.getString("schema")=="asterion.verified-learning-diagnosis/1"&&it.getBoolean("qualificationRequired"))
            NexusGenesisInput.hash(it.getString("diagnosisDigest"))
            it.getJSONArray("findings");it.getJSONArray("unknowns");NexusLearningDiagnosis.actions(it)
        }

    class Outcome(val qualification:JSONObject?,val diagnosis:JSONObject?)
    fun receive(c:Context,pin:NexusPrivateReviewSource.Binding,uri:Uri,signal:CancellationSignal):Outcome{
        val bytes=checkNotNull(c.contentResolver.openInputStream(uri)).use{input->
            val out=java.io.ByteArrayOutputStream();val block=ByteArray(65536)
            while(true){
                signal.throwIfCanceled();val n=input.read(block);if(n<0)break
                require(out.size().toLong()+n<=3L*1024*1024){"Qualification exceeds the review memory allowance"}
                out.write(block,0,n)
            }
            out.toByteArray()
        }
        val raw=JSONObject(NexusGenesisInput.exact(bytes,3 shl 20))
        return accept(c,pin,raw,signal)
    }
    internal fun accept(c:Context,pin:NexusPrivateReviewSource.Binding,raw:JSONObject,signal:CancellationSignal):Outcome{
        if(raw.optString("schema")=="asterion.independent-outcome/1"){
            require(raw.get("published")==false)
            val envelope=raw.getJSONObject("diagnosis")
            val diagnosis=verifyDiagnosis(c,pin,envelope,signal)
            val digest=diagnosis.getString("reviewDigest")
            val body=envelope.getJSONObject("body")
            val review=body.getJSONObject("review").getJSONObject("body")
            require(digest==raw.getString("reviewDigest")&&!review.has("initialComparison"))
            val eligible=review.getJSONObject("decision").getString("status")=="eligible_for_authorized_atomic_promotion"
            require(eligible==raw.has("profile"))
            val certificate=if(eligible)raw.getJSONObject("profile")else null
            val qualification=certificate?.let{
                val verified=verify(c,pin,it,signal)
                for(field in listOf("issuer","profile","contractDigest","reviewDigest","candidateSha256","baselineSha256"))
                    require(verified.getString(field)==diagnosis.getString(field))
                for(field in listOf("review","contract","releasePolicy"))require(p.same(body.getJSONObject(field),it.getJSONObject("body").getJSONObject(field)))
                verified
            }
            // No installation is attempted until every delivered signature,
            // policy and review has been verified against the open producer.
            store.attachOutcome(c,pin,envelope,diagnosis,certificate,qualification,signal)
            return Outcome(qualification,diagnosis)
        }
        val certificate=raw.optJSONObject("profile")?:raw
        val verified=verify(c,pin,certificate,signal)
        store.attachQualification(c,pin,certificate,verified,signal)
        return Outcome(verified,null)
    }

    fun attach(c:Context,pin:NexusPrivateReviewSource.Binding,report:JSONObject,signal:CancellationSignal){
        val retained=store.qualification(c,pin)?:return
        val verified=verify(c,pin,retained.getJSONObject("certificate"),signal)
        require(p.same(verified,retained.getJSONObject("verification"))){"Qualification trust or content changed"}
        report.put("qualification",retained)
    }

    fun covers(report:JSONObject):Boolean{
        val checked=report.optJSONObject("qualification")?.optJSONObject("verification")?:return false
        return checked.optString("activation")=="whole_revision"&&checked.optString("candidateSha256")==report.optString("candidate")&&
            checked.optString("baselineSha256")==report.optString("baseline")&&checked.optJSONArray("scope")?.length()?.let{it>0}==true
    }

    fun requireActivation(c:Context,pin:NexusPrivateReviewSource.Binding,report:JSONObject,
                          current:JSONObject,candidate:JSONObject,signal:CancellationSignal,prior:JSONObject?=null):JSONObject{
        require(covers(report)){"Whole-revision activation needs independent qualification of its affected capabilities"}
        val retained=report.getJSONObject("qualification")
        val verified=verify(c,pin,retained.getJSONObject("certificate"),signal,prior)
        require(p.same(verified,retained.getJSONObject("verification"))&&verified.getString("baseline")==current.getString("revision"))
        val contract=retained.getJSONObject("certificate").getJSONObject("body").getJSONObject("contract")
        require(contract.isNull("predecessorProfile")== (prior==null)){
            "The exact preceding qualification must be available for this promotion"
        }
        val next=candidate.getJSONObject("journal")
        if(next.has("capacityMigration"))require(verified.getBoolean("architectureChanged")){
            "The qualification must include the actual architecture migration"
        }
        NexusJointActivation.requirePair(c,pin.profile,report,current,candidate,verified,signal)
        return verified
    }
}
