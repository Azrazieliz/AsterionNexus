package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** Existing signed journals and learned parents keep their architecture.
 * Only genuinely fresh enrollment chooses a larger direct profile. */
internal object NexusWritingGraphRouting {
    fun libraryAsset(c:Context,profile:NexusWritingGraphProfiles):ByteArray=
        c.assets.open(profile.libraryAsset).use{it.readBytes()}.also{require(it.size==profile.libraryBytes)}

    fun libraryParent(c:Context,parent:JSONObject,signal:CancellationSignal):NexusWritingGraphProfiles{
        val terminal=NexusCreatorTraining.writingTerminal(c,parent.getString("job"),signal)
        require(terminal.getString("requestSha256")==parent.getString("requestSha256")&&
            terminal.getString("checkpointSha256")==parent.getString("checkpointSha256"))
        return NexusWritingGraphProfiles.architecture(JSONObject().put("ownedArchitecture",terminal.getJSONObject("baseArchitecture")))
    }
    fun fresh(c:Context,maximum:Long)=NexusWritingGraphProfiles.fresh(maximum,NexusResidentBudget.capacity(c))
    fun full(c:Context,maximum:Long,signal:CancellationSignal,allowSharedFoundation:Boolean=false):NexusWritingGraphProfiles{
        if(NexusIntegratedExecutables.acquisition(c,"E07")!=null){
            val parent=NexusCreatorTraining.architectureSource(c,"E07")
            return NexusWritingGraphProfiles.architecture(parent.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source"))
        }
        if(allowSharedFoundation)NexusTextFoundationEnrollment.writing(c,maximum)?.let{return it}
        val scope=NexusLibraryNativeTraining.exactSource("",NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))
        val parent=scope?.let{NexusArtworkPartitions.writingHead(c,it.account)}
        return parent?.let{libraryParent(c,it,signal)}?:fresh(c,maximum)
    }
}
