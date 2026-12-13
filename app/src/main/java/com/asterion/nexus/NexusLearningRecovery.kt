package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File

/** Recover only an independently retained embedded edition into the host's
 * new private acquisition directory. File content never supplies a path. */
internal object NexusLearningRecovery {
    fun recover(c:Context,profile:String,job:String,spans:File,signal:CancellationSignal):ByteArray{
        val current=checkNotNull(NexusIntegratedExecutables.current(c,profile,signal)){
            "No authenticated embedded learned edition is available for recovery"
        }
        require(!current.candidate&&current.binding.profile==profile)
        val base=File(c.noBackupFilesDir.canonicalFile,"nexus-creator-components")
        val expected=File(File(base,job),"spans")
        require(NexusCorpusProtocol.uuid.matches(job)&&spans==expected&&spans.canonicalFile==expected)
        require(spans.isDirectory||spans.mkdirs()||spans.isDirectory)
        val grant=JSONObject().put("schema","asterion.embedded-learning-recovery-grant/1")
            .put("directory",spans.absolutePath).put("job",job).put("profile",profile)
            .put("sourceRevision",current.binding.revision).put("allowNewOptimizer",true)
            .put("maximumStorageBytes",NexusCreatorSpans.MAX_BYTES)
        NexusNativeHost.initialize(c)
        val options=NexusCorpusProtocol.copy(current.admission.trust).put("compute",true).put("edit",false)
            .put("revision",current.binding.revision).put("preservedBaselineSha256",current.binding.sha)
            .put("learningRecovery",grant)
        NexusNativeTaskOptions.applyOpeningGrant(options,current.admission)
        return NativePackage.openEmbedded(NexusIntegratedExecutables.file(c,current.binding),options.toString(),
            NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
                signal.throwIfCanceled()
                val raw=native.request(JSONObject().put("method","nativeRecoverLearning")
                    .put("expected",current.binding.revision).toString()).toByteArray(Charsets.UTF_8)
                require(raw.size in 1..(2 shl 20))
                val receipt=JSONObject(raw.toString(Charsets.UTF_8))
                require(receipt.getString("schema")=="asterion.embedded-learning-recovery/1"&&
                    receipt.getString("sourceNamespace")==current.binding.namespace&&
                    receipt.getString("sourceRevision")==current.binding.revision&&
                    receipt.getString("job")==job&&receipt.getString("profile")==profile&&
                    !receipt.getBoolean("optimizerHistoryPreserved")&&!receipt.getBoolean("accepted"))
                NexusIntegratedExecutables.recoveredOrigin(c,current.binding,receipt,signal)
                signal.throwIfCanceled();raw
            }finally{signal.setOnCancelListener(null)}
        }
    }

    fun summary(base:JSONObject):JSONObject=JSONObject().apply{
        for(key in listOf("schema","receiptSha256","sourceNamespace","sourceRevision","modelRevision",
            "sourceEvidence","sourceLineage","representationPreserved","optimizerHistoryPreserved","qualificationRequired"))
            put(key,base.get(key))
    }

    fun annotate(result:JSONObject,base:JSONObject){
        val origin=summary(base)
        val first=origin.getJSONArray("sourceLineage").getJSONObject(0)
        val checkpoint=first.getString("checkpointSha256")
        require(NexusCorpusProtocol.sha.matches(checkpoint))
        result.put("recoveryBase",origin).put("parentCheckpoint",checkpoint)
            .put("recoveredEdition",origin.getString("sourceRevision"))
            .put("optimizerRestart","Fresh optimizer from verified embedded parameters")
    }

    fun restoreArchitecture(reviewed:JSONObject,recovered:JSONObject){
        val previous=recovered.optJSONObject("proposal")?.optJSONObject("architecture")?:return
        val architecture=JSONObject(NexusSymbolicRequest.value(previous).toString(Charsets.UTF_8))
        val current=reviewed.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        val source=JSONObject(NexusSymbolicRequest.value(current).toString(Charsets.UTF_8))
        val inherited=architecture.getJSONObject("source")
        val tokenizer=inherited.optJSONObject("ownedAssets")?.optJSONObject("tokenizer")
        val preparedTokenizer=current.optJSONObject("ownedAssets")?.optJSONObject("tokenizer")
        if(tokenizer!=null)require(preparedTokenizer!=null&&NexusCorpusProtocol.same(tokenizer,preparedTokenizer)){
            "Prepare the new evidence with this edition's recovered tokenizer before resuming learning"
        }
        for(key in listOf("ownedArchitecture","parameterNames","nativeEvolution"))
            if(inherited.has(key))source.put(key,inherited.get(key))
        architecture.put("source",source)
        reviewed.getJSONObject("proposal").put("architecture",architecture)
    }
}
