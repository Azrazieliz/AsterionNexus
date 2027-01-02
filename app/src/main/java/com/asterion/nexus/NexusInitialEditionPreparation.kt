package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal

/** Charging-and-idle initial preparation. The existing per-profile learner
 * and signed checkpoints own all numerical work. This merely enrolls missing
 * neutral local courses (never a new personal source grant), or resumes an
 * already authorized complete acquisition without waiting for another UI
 * visit. Every profile may progress independently of the others. */
internal object NexusInitialEditionPreparation {
    private val store=NexusIntegratedExecutables
    private val neutralLocal=setOf("E01","E02","E03","E04","E05","E06","E07","E09")
    fun advance(c:Context,signal:CancellationSignal):Boolean {
        if(!NexusInitiativePower.intensiveReady(c))return false
        // The authorized K02 source files are independent of every learned
        // Executable and the historical Genesis input availability check.
        // Their signed installation also enables ordinary downstream use
        // before any Gallery or Astra interaction has occurred.
        var progressed=try{NexusBundledMethodologies.prepareInitial(c,signal)}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled();false}
            catch(_:LinkageError){signal.throwIfCanceled();false}
        val genesis=NexusGenesisInput.available()
        progressed=NexusSourceTrainingRecovery.adoptApprovedDefaults(c)||progressed
        for(profile in NexusExecutableInitialReadiness.templates.keys){
            signal.throwIfCanceled()
            if(!NexusInitiativePower.intensiveReady(c))break
            try {
                val retained=store.firstUse(c,profile)
                if(!retained.edition&&!retained.trial&&!retained.checkpoint&&retained.learning==null&&
                    store.hasIndexedGeneralSource(c,profile)){
                    // A previously authorized independent signed edition can
                    // be restored without the historical Genesis compiler or
                    // another executable. Never duplicate its learning based
                    // on an empty local index. Retry inaccessible sources;
                    // their metadata alone does not establish competence.
                    if(store.recoverInitialIndexedSource(c,profile,signal)!=null)progressed=true
                    continue
                }
                // The native source-corpus specialists own their actual
                // preparation and private acquisition FFI. A missing historical
                // Genesis lowering declaration must not block their first study.
                if(!NexusLocalLearningPolicy.sourcePreparationAvailable(profile,genesis))continue
                if(profile in setOf("E01","E02")&&NexusInitialVisualCourse.resumeLegacyProduction(c,profile,signal)){progressed=true;continue}
                if(profile in setOf("E03","E04")&&NexusSelfTraining.prepareExpandedSpatial(c,profile)){progressed=true;continue}
                val state=store.firstUse(c,profile)
                val checkpoint=store.acquisition(c,profile)
                if(genesis&&state.pending&&!state.trial&&checkpoint?.optBoolean("complete")==true&&
                    state.learning!="paused"&&state.learning!="interrupted"&&state.learning!="failed"){
                    // Per-profile lock and exact checkpoint prevent a second
                    // lowering or overwrite of a concurrently running study.
                    store.learningLease(c,profile){
                        val exact=store.acquisition(c,profile)
                        if(exact?.optString("checkpointSha256")==checkpoint.getString("checkpointSha256")){
                            val old=store.preparationHead(c,profile)?.sha
                            val prepared=store.reconcile(c,profile,signal,allowCampaignBudget=false)
                            if(prepared!=null&&prepared.binding.sha!=old)progressed=true
                        }
                    }
                }else if(profile in neutralLocal&&!state.edition&&!state.trial&&!state.checkpoint&&state.learning==null){
                    if(NexusSelfTraining.prepareInitial(c,profile))progressed=true
                }
                // Owner-paused/revoked/absent Library scopes are not bypassed.
                // Existing authorized automatic Library workers already own
                // their enrollment and can independently acquire missing data.
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){signal.throwIfCanceled()}
            catch(_:LinkageError){signal.throwIfCanceled()}
        }
        return progressed
    }
}
