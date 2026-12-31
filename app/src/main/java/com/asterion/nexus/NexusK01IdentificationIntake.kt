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
    /** A later independently signed edit may name the same private original.
     * An initial locator is deliberately never admitted as a K07 name. */
    fun nameReady(row:JSONObject,identity:JSONObject):Boolean{
        val proof=row.optJSONObject("originalProjectIdentity")?:return true
        if(!proof.optBoolean("unnamedOriginal"))return true
        val name=identity.optString("name").trim()
        return name.isNotEmpty()&&name!=proof.optString("identity")&&
            identity.optString("canonicalForm")==NexusOriginalCharacterDesign.localIdentity(proof)
    }
    fun pending(c:Context,signal:CancellationSignal):List<JSONObject>{
        val selected=NexusKnowledgeFiles.pendingIdentification(c,signal)
        val associated=try{NexusK07Transfer.associatedSources(c,selected,signal)}
            catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){emptySet()}
        return selected.filterNot{source->signal.throwIfCanceled();source.getString("sha256") in associated}
    }

    /** Recover the exact signed identity descriptor, not empirical review.
     * Ordinary owner-created K01 files can be indexed without pretending
     * independent quality acceptance was obtained. */
    fun inspect(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject{
        val pin=NexusKnowledgeFiles.binding(row)
        require(pin.profile=="K01"&&!NexusKnowledgeAutonomy.contradicted(c,row,signal)){"Contradicted automatic Character source requires resolution"}
        return NexusVisualKnowledge.read(c,pin,signal){native->
            val caps=JSONObject(native.request("""{"method":"capabilities"}"""))
            require(caps.getString("authority")=="Authorized"&&caps.getString("namespace")==pin.namespace&&
                caps.getString("revision")==pin.revision&&caps.getString("profile")=="K01"&&
                caps.getString("preservedBaselineSha256")==pin.sha)
            val structure=JSONObject(native.request("""{"method":"derivativeValidate"}"""))
            require(structure.getString("state")=="structurally-admissible")
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K01"&&
                manifest.getString("namespace")==pin.namespace&&manifest.getString("revision")==pin.revision&&
                manifest.getString("manifestChunk")==row.getString("manifestChunk"))
            val objectId=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",objectId)
                .put("pointer","/payload/data/character/identity").put("limit",1).toString()))
            signal.throwIfCanceled()
            val rows=result.getJSONArray("records")
            require(result.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==objectId&&
                rows.getJSONObject(0).getBoolean("present"))
            val identity=rows.getJSONObject(0).getJSONObject("value")
            val local=identity.getString("canonicalForm")
            require(local.isNotBlank()&&(NexusCharacterReceipt.identity(row)?.let{it==local}?:true))
            val registration=JSONObject().put("state","pending-k07-association").put("namespace",pin.namespace)
                .put("revision",pin.revision).put("object",objectId).put("manifestChunk",manifest.getString("manifestChunk"))
                .put("sha256",pin.sha).put("localIdentity",local)
            JSONObject().put("schema","asterion.nexus.k01-identification-intake/1")
                .put("source",registration).put("identity",identity)
                .put("state","source-verified-registration-pending").put("canonicalMutation",false)
        }
    }

    fun read(c:Context,reference:JSONObject,signal:CancellationSignal):JSONObject{
        require(reference.getString("state")=="pending-k07-association")
        val row=NexusKnowledgeFiles.resolve(c,reference.getString("namespace"),reference.getString("sha256"))
        val pin=NexusKnowledgeFiles.requireStudySelection(c,row)
        require(pin.profile=="K01"&&pin.revision==reference.getString("revision"))
        val verified=inspect(c,row,signal)
        require(nameReady(row,verified.getJSONObject("identity"))){"Name the original Character before canonical association"}
        val actual=verified.getJSONObject("source")
        for(key in listOf("namespace","revision","object","manifestChunk","sha256","localIdentity"))
            require(actual.getString(key)==reference.getString(key))
        return verified
    }
}
