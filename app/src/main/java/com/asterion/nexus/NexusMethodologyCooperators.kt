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
    fun executableChoices(c:Context,signal:CancellationSignal):List<Choice>{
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
        return results
    }
    fun choices(c:Context,receiver:NexusPrivateReviewSource.Binding,signal:CancellationSignal):List<Choice>{
        require(receiver.kind=="knowledge"&&receiver.profile in setOf("K02","K03","K04","K05","K06"))
        // This is only the ordinary human chooser. The actual automatic
        // catalogue and already retained native cooperation pins remain
        // complete, including machine-only sources needed by a procedure.
        val results=executableChoices(c,signal).filter{choice->
            NexusPrivateReviewSource.parse(c,choice.uri).profile!="E08"
        }.toMutableList()
        for(row in NexusKnowledgeFiles.entries(c,signal)){
            val pin=NexusKnowledgeFiles.binding(row)
            if(pin.namespace==receiver.namespace||pin.profile=="K07")continue
            // K07 stays available to explicitly bound native machinery.
            // It is not a creative Knowledge selection surface.
            results+=Choice(NexusPrivateReviewSource.uri(c,pin),NexusVisualKnowledge.label(row))
        }
        return results.distinctBy{it.uri}
    }

    data class Catalog(val pins:Map<Pair<String,String>,NexusPrivateReviewSource.Binding>,val descriptors:JSONArray,
                       val availableUris:List<Uri>,val unavailable:Int)
    fun catalog(c:Context,receiver:NexusPrivateReviewSource.Binding,uris:List<Uri>,signal:CancellationSignal):Catalog{
        require(receiver.kind=="knowledge"&&receiver.profile in setOf("K02","K03","K04","K05","K06"))
        val pins=linkedMapOf<Pair<String,String>,NexusPrivateReviewSource.Binding>()
        val descriptors=JSONArray();val available=mutableListOf<Uri>()
        var unavailable=0
        require(NexusJournalWire.admitLocal(Math.multiplyExact(maxOf(1,uris.size).toLong(),768L),2))
        for(uri in uris){
            signal.throwIfCanceled()
            val pin=NexusPrivateReviewSource.parse(c,uri)
            require(pin.namespace!=receiver.namespace&&pin.kind in setOf("integrated","knowledge"))
            require(!pins.containsKey(pin.namespace to pin.revision)){"Duplicate exact catalog source"}
            val descriptor=try{
                if(pin.kind=="knowledge")NexusKnowledgeFiles.catalogDescriptor(c,pin)
                else NexusIntegratedExecutables.catalogDescriptor(c,pin)
            }catch(failure:Exception){
                signal.throwIfCanceled()
                // A missing or no-longer-admitted artifact is not a new
                // source identity, and must not obstruct unrelated work.
                unavailable++;continue
            }
            pins[pin.namespace to pin.revision]=pin
            descriptors.put(descriptor);available+=uri
        }
        return Catalog(pins,descriptors,available,unavailable)
    }
    /** Retain the receiver's authority exactly; add other allowed roots only
     * from the user-selected, already trusted immutable local artifacts.
     * Revocations and epoch floors remain effective for every authority. */
    fun trust(c:Context,owner:NexusNativeTaskOptions.Admission,uris:List<Uri>,catalog:Boolean=false,signal:CancellationSignal?=null):JSONObject{
        val combined=JSONObject(owner.trust.toString())
        val keys=combined.getJSONObject("trustedKeys")
        val receiverRoots=keys.keys().asSequence().toSet()
        val revoked=linkedSetOf<String>()
        val revokedRows=combined.optJSONArray("revokedKeys")?:JSONArray()
        for(i in 0 until revokedRows.length())revoked+=revokedRows.getString(i).lowercase()
        val epochs=combined.optJSONObject("minimumEpochs")?:JSONObject()
        for(uri in uris){
            signal?.throwIfCanceled()
            if(uri.authority!=c.packageName+".native-review")continue
            val pin=NexusPrivateReviewSource.parse(c,uri)
            val admitted=when(pin.kind){
                "knowledge"->NexusKnowledgeFiles.admission(c,pin)
                "integrated"->NexusIntegratedExecutables.retained(c,pin).also{require(!it.candidate)}.admission
                else->continue
            }.trust
            val authorized=admitted.getJSONObject("trustedKeys").getJSONArray(pin.namespace)
            if(pin.namespace !in receiverRoots){
                // Preserve all independently retained revisions selected
                // for this namespace, including a legitimate key rotation.
                // Roots explicitly restricted by the receiver remain fixed.
                val roots=linkedSetOf<String>()
                keys.optJSONArray(pin.namespace)?.let{a->for(i in 0 until a.length())roots+=a.getString(i).lowercase()}
                for(i in 0 until authorized.length())roots+=authorized.getString(i).lowercase()
                keys.put(pin.namespace,JSONArray(roots.toList()))
            }
            val denied=admitted.optJSONArray("revokedKeys")?:JSONArray()
            for(i in 0 until denied.length())revoked+=denied.getString(i).lowercase()
            val minimum=admitted.optJSONObject("minimumEpochs")
            if(minimum?.has(pin.namespace)==true)
                epochs.put(pin.namespace,maxOf(epochs.optLong(pin.namespace,0L),minimum.getLong(pin.namespace)))
        }
        if(revoked.isNotEmpty())combined.put("revokedKeys",JSONArray(revoked.toList()))
        if(epochs.length()>0)combined.put("minimumEpochs",epochs)
        return NexusNativeDocumentSession.validatedTrust(combined.toString(),catalog)
    }
}
