package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

internal object NexusExecutableInitialReadiness {
    private val store=NexusIntegratedExecutables
    val templates=linkedMapOf("E01" to "image","E02" to "radiometric","E03" to "geometry","E04" to "animation",
        "E05" to "sound","E06" to "voice","E07" to "writing","E08" to "recognition","E09" to "creator")
    data class Ready(val revision:NexusIntegratedExecutables.Revision?,val template:NexusExecutableArchitecture.Template,
                     val acquiredValues:Long?,val acquiredLogicalBytes:Long?,val retainedQualificationReceipt:Boolean,
                     val phase:String,val detail:String,val inspectedOperations:List<String>?=null){
        val signedFileBytes:Long? get()=revision?.binding?.bytes
    }
    private data class Inventory(val parameters:NexusExecutableParameterInventory,val operations:List<String>)
    /** A placement in the index or a signed shell is never enough. Verify
     * the admitted native operations and all actual learned descriptors.
     * Legacy editions with no compatible inventory remain usable only
     * through their own existing exact admission, and aren't counted as 0. */
    fun read(c:Context,profile:String,signal:CancellationSignal):Ready {
        val name=templates.getValue(profile)
        val template=c.assets.open("asterion/$name-graphs-v1.json").bufferedReader(Charsets.UTF_8).use {
            NexusExecutableArchitecture.template(JSONObject(it.readText()),profile)
        }
        val state=store.firstUse(c,profile)
        val revision=store.current(c,profile,signal)?.let{store.generalUse(c,it,signal)}
        if(revision==null)return Ready(null,template,
            if(!state.checkpoint&&!state.edition&&state.learning==null)0L else null,if(!state.checkpoint&&!state.edition&&state.learning==null)0L else null,
            false,when {
                state.trial->"pending independent comparison"
                state.pending->"acquired, awaiting preparation"
                state.learning=="running"->"acquiring"
                state.interrupted->"interrupted"
                else->"no activated learned edition"
            },state.summary)
        signal.throwIfCanceled()
        val pin=revision.binding
        val inventory=runCatching {
            val actual=NexusExecutableParameterInventory()
            val operations=linkedSetOf<String>()
            NexusVisualKnowledge.read(c,pin,signal){native->
                if(revision.creatorArtworkAdmission!=null)
                    NexusE09ArtworkAdmission.inspect(native,pin,revision.manifest,actual,operations)
                else {
                    val metadata=JSONObject().put("profile",pin.profile).put("namespace",pin.namespace)
                        .put("revision",pin.revision).put("manifestChunk",revision.manifest)
                    val observed=NexusInitialRoutes.observe(metadata,actual,native::request)
                    require(observed.executable!=null)
                    operations.addAll(observed.operations.keys)
                }
            }
            require(actual.values>0L&&operations.isNotEmpty())
            Inventory(actual,operations.sorted())
        }.onFailure { signal.throwIfCanceled() }.getOrNull()
        val proof=store.qualification(c,pin)
        // The proof is tied to this exact edition; structural closure alone
        // does not establish independent outcome qualification.
        val qualified=proof!=null
        val phase=if(inventory!=null)"verified learned edition" else "Signed edition retained; current learned inventory unavailable"
        val detail=if(inventory==null)"Current parameter and operation inventory could not reopen completely. Retained qualification is not a new inference result."
            else if(qualified)"A retained qualification receipt exists for its measured scope; general output quality is not inferred."
            else "Production quality remains independently unqualified."
        return Ready(revision,template,inventory?.parameters?.values,inventory?.parameters?.logicalBytes,qualified,
            phase,detail,inventory?.operations)
    }

    /** Owner explicitly chose Create. Work from approved retained bytes, not
     * the historical ordered benchmark roster, unrelated source folders, or
     * an implicit E07 dependency. Missing evidence leads to ordinary Train. */
    fun prepare(c:Context,profile:String,signal:CancellationSignal):Ready {
        require(profile in templates)
        store.reopenSavedGeneralEdition(c,profile,signal)?.let{return read(c,profile,signal)}
        val checkpoint=store.acquisition(c,profile)
        if(checkpoint?.optBoolean("complete")==true) {
            store.learningLease(c,profile){store.reconcile(c,profile,signal,allowCampaignBudget=false)}
        }
        return read(c,profile,signal)
    }
}
