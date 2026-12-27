package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** K07 consumes the signed attributes from the created K01, rather than
 * collecting a new version of its identity or regenerating the Character.
 * The intake is not a canonical allocation or a claim that K07 has accepted
 * the source. Its existing canonical identity, vocabulary and publication
 * checks are performed by its authorized writer when available. */
internal object NexusK01IdentificationIntake {
    fun pending(c:Context,signal:CancellationSignal):List<JSONObject>{
        val selected=NexusKnowledgeFiles.pendingIdentification(c,signal)
        val associated=try{NexusK07Transfer.associatedSources(c,selected,signal)}
            catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){emptySet()}
        return selected.filterNot{source->signal.throwIfCanceled();source.getString("sha256") in associated}
    }

    fun read(c:Context,reference:JSONObject,signal:CancellationSignal):JSONObject{
        require(reference.getString("state")=="pending-k07-association")
        val row=NexusKnowledgeFiles.resolve(c,reference.getString("namespace"),reference.getString("sha256"))
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        val actual=row.getJSONObject("identificationRegistration")
        require(pin.profile=="K01"&&pin.revision==reference.getString("revision")&&
            row.optBoolean("independentCreatorAdmitted")&&actual.getString("state")=="pending-k07-association")
        for(key in listOf("namespace","revision","object","manifestChunk","sha256","localIdentity"))
            require(actual.getString(key)==reference.getString(key))
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",actual.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K01"&&
                manifest.getString("namespace")==pin.namespace&&manifest.getString("revision")==pin.revision&&
                manifest.getString("manifestChunk")==actual.getString("manifestChunk")&&
                manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")==actual.getString("object"))
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",actual.getString("object"))
                .put("pointer","/payload/data/character/identity").put("limit",1).toString()))
            signal.throwIfCanceled()
            val rows=result.getJSONArray("records")
            require(result.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==actual.getString("object")&&
                rows.getJSONObject(0).getBoolean("present"))
            val identity=rows.getJSONObject(0).getJSONObject("value")
            require(identity.getString("canonicalForm")==actual.getString("localIdentity"))
            JSONObject().put("schema","asterion.nexus.k01-identification-intake/1")
                .put("source",NexusCorpusProtocol.copy(actual)).put("identity",identity)
                .put("state","source-verified-registration-pending").put("canonicalMutation",false)
        }
    }
}
