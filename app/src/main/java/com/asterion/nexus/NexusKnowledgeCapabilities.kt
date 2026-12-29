package com.asterion.nexus

import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject

/** Rebuildable index of operations exposed by this exact signed revision.
 * A structural observation is not an independent review, nor does the
 * existence of an export prove that a particular production was accepted. */
internal object NexusKnowledgeCapabilities {
    private val p=NexusCorpusProtocol

    fun current(row:JSONObject):Boolean=row.optJSONObject("signedCapabilities")?.let{
        it.optString("schema")=="nexus.knowledge-capabilities/1"&&
            listOf("namespace","revision","profile","sha256","manifestChunk").all{key->it.opt(key)==row.opt(key)}&&
            (row.optString("profile")!="K02"||it.optJSONObject("fields")?.optBoolean("sourceProcedureInspected")==true)&&
            (!row.optString("canonicalIdentity").startsWith("observed-subject:")||
                it.optJSONObject("fields")?.optBoolean("unresolvedProvenanceInspected")==true)
    }==true

    fun inspect(native:NativePackage,pin:NexusPrivateReviewSource.Binding,manifest:String,
                signal:CancellationSignal):JSONObject{
        signal.throwIfCanceled()
        val caps=JSONObject(native.request("""{"method":"capabilities"}"""))
        require(caps.getString("namespace")==pin.namespace&&caps.getString("revision")==pin.revision&&
            caps.getString("profile")==pin.profile&&caps.getString("authority")=="Authorized"&&
            caps.getString("preservedBaselineSha256")==pin.sha)
        val closure=JSONObject(native.request("""{"method":"verifyClosure","semanticTables":true}"""))
        val report=closure.getJSONObject("report")
        require(closure.getBoolean("complete")&&report.getString("namespace")==pin.namespace&&
            report.getString("revision")==pin.revision&&report.getString("profile")==pin.profile&&
            report.getString("signedManifestChunk")==manifest&&report.getLong("ignoredTailBytes")==0L&&
            report.getLong("physicalBytes")==pin.bytes&&report.getLong("committedBytes")==pin.bytes)
        val structure=JSONObject(native.request("""{"method":"derivativeValidate"}"""))
        require(structure.getString("state")=="structurally-admissible")
        return fromVerified(native,pin,manifest,signal)
    }

    /** Caller already verified the physical extent, signed manifest and
     * admissible derivative through the preserved reader. */
    fun fromVerified(native:NativePackage,pin:NexusPrivateReviewSource.Binding,manifest:String,
                     signal:CancellationSignal):JSONObject{
        fun query(op:String)=JSONObject().put("method","nativeQuery").put("operation",op)
            .put("namespace",pin.namespace).put("revision",pin.revision)
        signal.throwIfCanceled()
        val metadata=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",manifest).toString()))
        require(metadata.getBoolean("complete")&&metadata.getString("namespace")==pin.namespace&&
            metadata.getString("revision")==pin.revision&&metadata.getString("profile")==pin.profile&&
            metadata.getString("manifestChunk")==manifest)
        val exports=metadata.getJSONObject("exports")
        val id=exports.getJSONObject("asterion.profile").getString("object")
        fun member(pointer:String):Any?{
            signal.throwIfCanceled()
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                .put("pointer",pointer).put("limit",1).toString()))
            val rows=result.getJSONArray("records")
            require(result.getBoolean("complete")&&rows.length()==1&&rows.getJSONObject(0).getString("id")==id)
            return rows.getJSONObject(0).let{if(it.getBoolean("present"))it.get("value")else null}
        }
        val fields=JSONObject()
        when(pin.profile){
            "K01"->{
                val identity=member("/payload/data/character/identity") as? JSONObject
                if(identity?.optString("canonicalForm")?.startsWith("observed-subject:")==true){
                    val inspected=JSONObject(native.request("{\"method\":\"inspect\"}"))
                    require(inspected.getString("namespace")==pin.namespace&&inspected.getString("revision")==pin.revision&&inspected.getString("profile")=="K01")
                    inspected.optJSONObject("discovery")?.optJSONObject("autonomousUnresolvedCharacter")?.let{proof->
                        require(checkNotNull(identity).getString("canonicalForm")==NexusUnknownCharacterKnowledge.identity(proof))
                        NexusUnknownCharacterKnowledge.roots(proof)
                        fields.put("unresolvedCharacterProof",proof)
                    }
                    fields.put("unresolvedProvenanceInspected",true)
                }
            }
            "K02"->{
                fields.put("writtenPolicyInspected",true).put("sourceProcedureInspected",true)
                if(exports.has("methodology.evaluate-written")){
                val policy=member("/payload/data/methodology/writtenPolicy") as? JSONObject
                val source=policy?.optString("source").orEmpty()
                val rules=policy?.optJSONArray("rules")
                if(source.isNotBlank()&&(rules?.length()?:0)>0){
                    val digest=p.digest(source)
                    fields.put("writtenSourceSha256",digest).put("writtenRuleCount",rules!!.length())
                    if(exports.has("methodology.plan-procedure")){
                        val intent=member("/payload/data/authoredProcedureIntent") as? JSONObject
                        if(intent!=null&&intent.optString("schema")=="asterion.creator-authored-procedure-synthesis/3"&&
                            intent.optString("sourceRoot")==digest&&intent.opt("canonicalTruth")==false&&
                            intent.opt("independentlyAccepted")==false&&(intent.optJSONArray("procedures")?.length()?:0)>0)
                            fields.put("sourceProcedureAvailable",true)
                    }
                }
                }
            }
            "K03"->(member("/payload/content/theme.versions") as? JSONArray)?.let{fields.put("themeVersionCount",it.length())}
            "K04"->{
                (member("/payload/content/style.grammar") as? JSONArray)?.let{fields.put("styleGrammarCount",it.length())}
                (member("/payload/content/style.illustrations") as? JSONArray)?.let{fields.put("styleIllustrationCount",it.length())}
            }
        }
        return JSONObject().put("schema","nexus.knowledge-capabilities/1").put("namespace",pin.namespace)
            .put("revision",pin.revision).put("sha256",pin.sha).put("profile",pin.profile).put("manifestChunk",manifest)
            .put("exports",JSONArray(exports.keys().asSequence().sorted().toList())).put("profileObject",id)
            .put("fields",fields).put("signedDependencies",metadata.getJSONArray("dependencies"))
    }

    fun apply(row:JSONObject,summary:JSONObject):JSONObject{
        require(listOf("namespace","revision","profile","sha256","manifestChunk").all{summary.get(it)==row.get(it)})
        val fields=summary.getJSONObject("fields")
        // Only derived factual fields. Never restore a review/admission,
        // canonical association, quality judgment or source authorization.
        for(key in listOf("writtenSourceSha256","writtenRuleCount","writtenPolicyInspected",
            "themeVersionCount","styleGrammarCount","styleIllustrationCount","sourceProcedureAvailable","sourceProcedureInspected")){
            if(fields.has(key))row.put(key,fields.get(key))
            else row.remove(key)
        }
        fields.optJSONObject("unresolvedCharacterProof")?.let{proof->
            // This is private source scope, not an accepted canonical
            // identity. Recovered metadata cannot grant review authority.
            row.put("provisionalUnresolvedCharacter",true).put("unresolvedCharacterProof",p.copy(proof))
                .put("sourceOriginals",JSONArray(NexusUnknownCharacterKnowledge.roots(proof).sorted()))
                .put("personalApproval",false).put("independentCreatorAdmitted",false).put("collectionIndependentlyAdmitted",false)
            row.remove("identificationRegistration")
            row.remove("canonicalAssociation")
        }
        row.put("signedDependencies",summary.getJSONArray("signedDependencies"))
        return row.put("signedCapabilities",summary)
    }
}
