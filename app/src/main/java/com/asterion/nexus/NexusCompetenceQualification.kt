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
                                  value:JSONObject,signal:CancellationSignal):JSONObject {
        require(pin.kind=="integrated")
        val selected=store.retained(c,pin)
        val options=p.copy(selected.admission.trust).put("compute",true).put("edit",false)
            .put("revision",pin.revision).put("preservedBaselineSha256",pin.sha)
        store.evaluatorTrust(c,pin.profile)?.let{options.put("competenceAuthorities",it)}
        NexusNativeTaskOptions.applyOpeningGrant(options,selected.admission)
        NexusNativeHost.initialize(c)
        return NativePackage.openEmbedded(store.file(c,pin),options.toString(),NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
            signal.throwIfCanceled()
            val result=JSONObject(native.request(JSONObject().put("method",method)
                .put("expected",pin.revision).put(field,value).toString()))
            require(result.getString("candidate")==pin.revision&&
                result.getString("candidateSha256")==pin.sha&&result.getString("namespace")==pin.namespace&&
                result.getString("profile")==pin.profile&&!result.getBoolean("published"))
            result
            }finally{signal.setOnCancelListener(null)}
        }
    }

    fun verify(c:Context,pin:NexusPrivateReviewSource.Binding,certificate:JSONObject,signal:CancellationSignal):JSONObject =
        independentReview(c,pin,"nativeCompetenceReview","certificate",certificate,signal).also {
            require(it.getString("schema")=="asterion.verified-competence/1")
        }

    internal fun verifyDiagnosis(c:Context,pin:NexusPrivateReviewSource.Binding,diagnosis:JSONObject,signal:CancellationSignal):JSONObject =
        independentReview(c,pin,"nativeLearningDiagnosisReview","diagnosis",diagnosis,signal).also {
            require(it.getString("schema")=="asterion.verified-learning-diagnosis/1"&&it.getBoolean("qualificationRequired"))
            NexusGenesisInput.hash(it.getString("diagnosisDigest"))
            it.getJSONArray("findings");it.getJSONArray("unknowns");NexusLearningDiagnosis.actions(it)
        }

    fun import(c:Context,pin:NexusPrivateReviewSource.Binding,uri:Uri,signal:CancellationSignal):JSONObject{
        val bytes=checkNotNull(c.contentResolver.openInputStream(uri)).use{input->
            val out=java.io.ByteArrayOutputStream();val block=ByteArray(65536)
            while(true){
                signal.throwIfCanceled();val n=input.read(block);if(n<0)break
                require(out.size().toLong()+n<=3L*1024*1024){"Qualification exceeds the review memory allowance"}
                out.write(block,0,n)
            }
            out.toByteArray()
        }
        val raw=JSONObject(bytes.toString(Charsets.UTF_8))
        val certificate=raw.optJSONObject("profile")?:raw
        val verified=verify(c,pin,certificate,signal)
        store.attachQualification(c,pin,certificate,verified,signal)
        return verified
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
                          current:JSONObject,candidate:JSONObject,signal:CancellationSignal):JSONObject{
        require(covers(report)){"Whole-revision activation needs independent qualification of its affected capabilities"}
        val retained=report.getJSONObject("qualification")
        val verified=verify(c,pin,retained.getJSONObject("certificate"),signal)
        require(p.same(verified,retained.getJSONObject("verification"))&&verified.getString("baseline")==current.getString("revision"))
        val old=checkNotNull(store.learningEvidence(current));val next=candidate.getJSONObject("journal")
        if(next.has("capacityMigration"))require(verified.getBoolean("architectureChanged")){
            "The qualification must include the actual architecture migration"
        }
        for((side,journal) in listOf("Before" to old,"After" to next)){
            val resolver=journal.optString("resolverCheckpoint")
            if(resolver.isNotEmpty())require(verified.getJSONObject("dependencies$side").optString("E07")==resolver){
                "Qualification does not bind the exact shared request interpreter"
            }
        }
        return verified
    }
}
