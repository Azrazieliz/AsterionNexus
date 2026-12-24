package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import org.json.JSONObject

/** Check the actual signed producer contract before suggesting an Artist
 * cooperation. A waveform direction input is not the native musical-score
 * role. This only discovers compatible retained editions; native owner
 * clips and independent conformance witnesses still determine permission. */
internal object NexusArtistSoundCapability {
    internal fun scoreRoles(contract:JSONObject):List<String>{
        val inputs=contract.optJSONObject("inputs")?:return emptyList()
        return inputs.keys().asSequence().filter{name->
            inputs.optJSONObject(name)?.optString("semantic_id")=="asterion:sound/score"
        }.sorted().toList()
    }
    fun hasScoreProducer(c:Context,pin:NexusPrivateReviewSource.Binding,signal:CancellationSignal):Boolean{
        require(pin.profile=="E05"&&pin.kind=="integrated")
        val kept=NexusIntegratedExecutables.retained(c,pin)
        require(!kept.candidate&&kept.binding==pin)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",kept.manifest).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="E05"&&
                manifest.getString("namespace")==pin.namespace&&manifest.getString("revision")==pin.revision&&
                manifest.getString("manifestChunk")==kept.manifest)
            val exports=manifest.getJSONObject("exports")
            exports.keys().asSequence().filter{it.startsWith("produce/")}.any{name->
                signal.throwIfCanceled()
                val objectId=exports.getJSONObject(name).getString("object")
                val observed=JSONObject(native.request(query("get").put("kind","mechanisms").put("id",objectId)
                    .put("pointer","/payload/contract").put("limit",1).toString()))
                val rows=observed.getJSONArray("records")
                require(observed.getBoolean("complete")&&rows.length()==1)
                val row=rows.getJSONObject(0)
                require(row.getString("id")==objectId&&row.getBoolean("present"))
                scoreRoles(row.getJSONObject("value")).isNotEmpty()
            }
        }
    }
    /** A historical edition is offered only from the actual accepted
     * revision roster, never a pending trial or an unverified external file.
     * Returning a choice does not activate or switch the current edition. */
    fun earlier(c:Context,current:NexusPrivateReviewSource.Binding,signal:CancellationSignal):NexusPrivateReviewSource.Binding?{
        for(edition in NexusIntegratedExecutables.editions(c,"E05")){
            signal.throwIfCanceled()
            if(edition.sha==current.sha||edition.revision.isBlank())continue
            val candidate=try{
                NexusIntegratedExecutables.retainedBinding(c,"E05",edition.sha).takeIf{it.revision==edition.revision}
            }catch(stop:OperationCanceledException){throw stop}
            catch(e:Exception){signal.throwIfCanceled();null}
            if(candidate==null)continue
            val compatible=try{hasScoreProducer(c,candidate,signal)}
                catch(stop:OperationCanceledException){throw stop}
                catch(e:Exception){signal.throwIfCanceled();false}
            if(compatible)return candidate
        }
        return null
    }
}
