package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONArray
import org.json.JSONObject

/** The saved Laboratory chooses actual retained files. Each selected file's
 * independently retained public admission supplies only its own namespace.
 * Native construction contracts, not the catalogue, decide applicability. */
internal object NexusMethodologyCooperators {
    data class Choice(val uri:Uri,val title:String)
    fun choices(c:Context,receiver:NexusPrivateReviewSource.Binding,signal:CancellationSignal):List<Choice>{
        require(receiver.kind=="knowledge"&&receiver.profile in setOf("K02","K03","K04","K05","K06"))
        val results=mutableListOf<Choice>()
        for(i in 1..9){
            signal.throwIfCanceled()
            val profile="E0"+i
            val edition = try {
                val head=NexusIntegratedExecutables.current(c,profile,signal)
                if(head!=null)NexusIntegratedExecutables.generalUse(c,head,signal) else null
            } catch (stop:OperationCanceledException) {
                throw stop
            } catch (failure:Exception) {
                signal.throwIfCanceled()
                null
            }
            if(edition!=null&&!edition.candidate){
                val pin=edition.binding
                results+=Choice(NexusPrivateReviewSource.uri(c,pin),NexusInitialBaselines.profiles.getValue(profile)+" · "+pin.revision.take(10))
            }
        }
        for(row in NexusKnowledgeFiles.entries(c,signal)){
            val pin=NexusKnowledgeFiles.binding(row)
            if(pin.namespace==receiver.namespace||pin.profile=="K07")continue
            results+=Choice(NexusPrivateReviewSource.uri(c,pin),NexusVisualKnowledge.label(row))
        }
        return results.distinctBy{it.uri}
    }

    /** Retain the receiver's authority exactly; add other allowed roots only
     * from the user-selected, already trusted immutable local artifacts.
     * Revocations and epoch floors remain effective for every authority. */
    fun trust(c:Context,owner:NexusNativeTaskOptions.Admission,uris:List<Uri>):JSONObject{
        val combined=JSONObject(owner.trust.toString())
        val keys=combined.getJSONObject("trustedKeys")
        val revoked=linkedSetOf<String>()
        val revokedRows=combined.optJSONArray("revokedKeys")?:JSONArray()
        for(i in 0 until revokedRows.length())revoked+=revokedRows.getString(i).lowercase()
        val epochs=combined.optJSONObject("minimumEpochs")?:JSONObject()
        for(uri in uris){
            if(uri.authority!=c.packageName+".native-review")continue
            val pin=NexusPrivateReviewSource.parse(c,uri)
            val admitted=when(pin.kind){
                "knowledge"->NexusKnowledgeFiles.admission(c,pin)
                "integrated"->NexusIntegratedExecutables.retained(c,pin).also{require(!it.candidate)}.admission
                else->continue
            }.trust
            val authorized=admitted.getJSONObject("trustedKeys").getJSONArray(pin.namespace)
            if(!keys.has(pin.namespace))keys.put(pin.namespace,JSONArray(authorized.toString()))
            val denied=admitted.optJSONArray("revokedKeys")?:JSONArray()
            for(i in 0 until denied.length())revoked+=denied.getString(i).lowercase()
            val minimum=admitted.optJSONObject("minimumEpochs")
            if(minimum?.has(pin.namespace)==true)
                epochs.put(pin.namespace,maxOf(epochs.optLong(pin.namespace,0L),minimum.getLong(pin.namespace)))
        }
        if(revoked.isNotEmpty())combined.put("revokedKeys",JSONArray(revoked.toList()))
        if(epochs.length()>0)combined.put("minimumEpochs",epochs)
        return NexusNativeDocumentSession.validatedTrust(combined.toString())
    }
}
