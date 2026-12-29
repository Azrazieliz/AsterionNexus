package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.security.PublicKey

/** Recover only an independently retained embedded edition into the host's
 * new private acquisition directory. File content never supplies a path. */
internal object NexusLearningRecovery {
    internal fun origin(c:Context,current:NexusIntegratedExecutables.Revision,signal:CancellationSignal):JSONObject {
        require(!current.candidate)
        NexusNativeHost.initialize(c)
        val options=NexusCorpusProtocol.copy(current.admission.trust).put("compute",true).put("edit",false)
            .put("revision",current.binding.revision).put("preservedBaselineSha256",current.binding.sha)
        NexusNativeTaskOptions.applyOpeningGrant(options,current.admission)
        NexusResidentBudget.requireOpening(c,options)
        return NativePackage.openEmbedded(NexusIntegratedExecutables.file(c,current.binding,signal),options.toString(),
            NexusNativeHost.workspaceLibrary(c)).use { native ->
            signal.setOnCancelListener(native::cancel)
            try {
                signal.throwIfCanceled()
                val raw=native.request(JSONObject().put("method","nativeLearningOrigin")
                    .put("expected",current.binding.revision).toString()).toByteArray(Charsets.UTF_8)
                NexusJournalWire.decode(raw,NexusJournalWire.progress).also { require(it.getJSONArray("lineage").length()>0) }
            } finally { signal.setOnCancelListener(null) }
        }
    }
    private fun reenrollment(row:JSONObject,lineage:JSONObject,signer:String?=null){
        require(row.getString("schema")=="asterion.historical-optimizer-reenrollment/1"&&
            !row.getBoolean("historicalSourceAccessAuthorized")&&!row.getBoolean("historicalCompletionCopied"))
        for(key in listOf("requestSha256","checkpointSha256"))require(row.getString(key)==lineage.getString(key))
        require(row.getString("historicalSignerSha256")==lineage.getString("signerSha256"))
        require(NexusCorpusProtocol.uuid.matches(row.getString("historicalJob"))&&row.getLong("historicalSteps")>0)
        for(key in listOf("historicalSignerSha256","enrolledSignerSha256","approvalBinding"))
            NexusGenesisInput.hash(row.getString(key))
        if(signer!=null)require(row.getString("enrolledSignerSha256")==signer)
        require(if(row.getBoolean("approvalScopeAvailable"))row.getString("approvalScopeSha256")==row.getString("approvalBinding")
            else row.isNull("approvalScopeSha256"))
    }
    internal fun requireReceipt(receipt:JSONObject):Boolean {
        require(receipt.getString("schema")=="asterion.embedded-learning-recovery/1"&&
            receipt.getBoolean("historicalParameterValuesPreserved")&&!receipt.getBoolean("complete")&&
            !receipt.getBoolean("accepted")&&!receipt.getBoolean("empiricallyQualified"))
        val portable=receipt.getBoolean("optimizerHistoryPreserved")
        val composite=receipt.getJSONArray("sourceLineage").optJSONObject(0)?.has("voiceAcousticSuccessor")==true
        require(receipt.getString("recoveryClass")==if(composite&&portable)"verified-composite-voice-exact-optimizer"
            else if(portable)"verified-embedded-weights-exact-optimizer" else "verified-embedded-weights-new-optimizer")
        if(composite)require(portable&&receipt.getString("profile")=="E06")
        if(portable)reenrollment(receipt.getJSONObject("reenrollment"),receipt.getJSONArray("sourceLineage").getJSONObject(0))
        return portable
    }
    internal fun requireBase(base:JSONObject):Boolean {
        val portable=base.getBoolean("optimizerHistoryPreserved")
        require(base.getString("schema")==if(portable)"asterion.native-portable-recovery-base/1" else "asterion.native-recovery-base/1")
        require(base.getBoolean("qualificationRequired"))
        if(portable){require(base.getBoolean("representationPreserved"))
            reenrollment(base.getJSONObject("reenrollment"),base.getJSONArray("sourceLineage").getJSONObject(0),base.getString("signerSha256"))}
        return portable
    }
    fun recover(c:Context,profile:String,job:String,spans:File,enrolledKey:PublicKey,maximum:Long,signal:CancellationSignal):ByteArray{
        val current=checkNotNull(NexusIntegratedExecutables.current(c,profile,signal)){
            "No authenticated embedded learned edition is available for recovery"
        }
        require(!current.candidate&&current.binding.profile==profile)
        val base=File(c.noBackupFilesDir.canonicalFile,"nexus-creator-components")
        val expected=File(File(base,job),"spans")
        require(NexusCorpusProtocol.uuid.matches(job)&&spans==expected&&spans.canonicalFile==expected)
        require(spans.isDirectory||spans.mkdirs()||spans.isDirectory)
        // The independently reopened embedded model, not a local mutable
        // registry sidecar, determines whether two historical authorities
        // are required. This also covers a newly restored device.
        val voiceOrigin=if(profile=="E06")origin(c,current,signal)else null
        if(voiceOrigin?.getJSONArray("lineage")?.getJSONObject(0)?.has("voiceAcousticSuccessor")==true){
            // Exact local two-journal continuation. The native operation
            // independently validates and shares both row banks under the
            // target storage grant; do not silently reset moments from a
            // single embedded file if its second authority is unavailable.
            val actual=checkNotNull(voiceOrigin)
            val raw=NexusPortableLearning.recoverVoice(c,current,actual,job,spans,enrolledKey,maximum,signal)
                ?:NexusCreatorTraining.recoverVoiceSuccessor(c,current,actual,job,spans,enrolledKey,maximum,signal)
            val receipt=NexusJournalWire.decode(raw,NexusJournalWire.progress)
            require(requireReceipt(receipt)&&receipt.getString("sourceRevision")==current.binding.revision&&
                receipt.getString("job")==job&&receipt.getLong("maximumStorageBytes")==maximum)
            NexusCreatorSpans.admit(c.noBackupFilesDir.canonicalFile,job,maximum,signal)
            NexusIntegratedExecutables.recoveredOrigin(c,current.binding,receipt,signal)
            return raw
        }
        NexusCreatorSpans.review(c,profile,job,maximum,signal)
        val portable=NexusPortableLearning.prepare(c,current,job,spans,enrolledKey,maximum,signal)
        if(portable==null)NexusCreatorSpans.admit(c.noBackupFilesDir.canonicalFile,job,maximum,signal)
        val grant=JSONObject().put("schema",if(portable==null)"asterion.embedded-learning-recovery-grant/1"
                else "asterion.portable-learning-recovery-grant/1")
            .put("directory",spans.absolutePath).put("job",job).put("profile",profile)
            .put("sourceRevision",current.binding.revision)
            .put("maximumStorageBytes",maximum)
        if(portable==null)grant.put("allowNewOptimizer",true)
        else grant.put("restoreOptimizer",true).put("portable",portable.grant)
        NexusNativeHost.initialize(c)
        val options=NexusCorpusProtocol.copy(current.admission.trust).put("compute",true).put("edit",false)
            .put("revision",current.binding.revision).put("preservedBaselineSha256",current.binding.sha)
            .put("learningRecovery",grant)
        if(portable!=null){
            val budget=NexusNativeTaskOptions.sessionBudget(current.admission)
            options.put("budget",budget.put("branches",maxOf(portable.branches,budget.getLong("branches"))))
        }
        NexusNativeTaskOptions.applyOpeningGrant(options,current.admission)
        NexusResidentBudget.requireOpening(c,options)
        return NativePackage.openEmbedded(NexusIntegratedExecutables.file(c,current.binding,signal),options.toString(),
            NexusNativeHost.workspaceLibrary(c)).use{native->
            signal.setOnCancelListener(native::cancel)
            try{
                signal.throwIfCanceled()
                val raw=native.request(JSONObject().put("method","nativeRecoverLearning")
                    .put("expected",current.binding.revision).toString()).toByteArray(Charsets.UTF_8)
                val receipt=NexusJournalWire.decode(raw,NexusJournalWire.progress)
                require(requireReceipt(receipt)==(portable!=null)&&
                    receipt.getString("sourceNamespace")==current.binding.namespace&&
                    receipt.getString("sourceRevision")==current.binding.revision&&
                    receipt.getString("job")==job&&receipt.getString("profile")==profile&&
                    receipt.getLong("maximumStorageBytes")==maximum)
                if(portable!=null)require(receipt.getJSONObject("reenrollment").getString("enrolledSignerSha256")==
                    NexusGenesisInput.sha(enrolledKey.encoded))
                // Count only independently verified, actually adopted files.
                // If sharing failed or another task spent the free volume,
                // the signed origin must not be published on an estimate.
                NexusCreatorSpans.admit(c.noBackupFilesDir.canonicalFile,job,maximum,signal)
                NexusIntegratedExecutables.recoveredOrigin(c,current.binding,receipt,signal)
                signal.throwIfCanceled();raw
            }finally{signal.setOnCancelListener(null)}
        }
    }

    fun summary(base:JSONObject):JSONObject=JSONObject().apply{
        requireBase(base)
        for(key in listOf("schema","receiptSha256","sourceNamespace","sourceRevision","modelRevision",
            "sourceEvidence","sourceLineage","representationPreserved","optimizerHistoryPreserved","qualificationRequired"))
            put(key,base.get(key))
        for(key in listOf("signerSha256","reenrollment","optimizer"))if(base.has(key))put(key,base.get(key))
    }

    fun annotate(result:JSONObject,base:JSONObject){
        val origin=summary(base)
        val first=origin.getJSONArray("sourceLineage").getJSONObject(0)
        val checkpoint=first.getString("checkpointSha256")
        require(NexusCorpusProtocol.sha.matches(checkpoint))
        result.put("recoveryBase",origin).put("parentCheckpoint",checkpoint)
            .put("recoveredEdition",origin.getString("sourceRevision"))
        if(origin.getBoolean("optimizerHistoryPreserved"))result.put("optimizerContinuation",
            "Exact authenticated historical optimizer re-enrolled under the current local key")
        else result.put("optimizerRestart","Fresh optimizer from verified embedded parameters")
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
        for(key in listOf("ownedArchitecture","parameterNames","nativeEvolution","creatorProfile"))
            if(inherited.has(key))source.put(key,inherited.get(key))
        architecture.put("source",source)
        reviewed.getJSONObject("proposal").put("architecture",architecture)
    }
}
