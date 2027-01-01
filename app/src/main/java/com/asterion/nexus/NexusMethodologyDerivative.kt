package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/** A methodology-owned derivative is a working visual identity linked to
 * exact existing K01 evidence, never a new canonical person or a Gallery
 * inference. The signed methodology names its primary source slot. */
internal object NexusMethodologyDerivative {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.methodology-derived-character/1"
    fun primary(intent:JSONObject):JSONObject?{
        val output=intent.optJSONObject("outputPolicy")?:return null
        if(NexusMethodologyCharacterRetention.boardClassification(output)!="Derivative")return null
        val slot=output.optJSONObject("retention")?.optString("primarySourceSlot")?.takeIf{it.isNotBlank()}?:return null
        val source=intent.optJSONObject("sourceEvidence")?.opt(slot)
        val row=when(source){
            is JSONObject->source
            is JSONArray->if(source.length()==1)source.optJSONObject(0)else null
            else->null
        }?:return null
        val pin=row.optJSONObject("source")?:return null
        if(row.optString("profile")!="K01"||!p.uuid.matches(pin.optString("namespace"))||
            !p.sha.matches(pin.optString("revision"))||pin.optString("object").isBlank()||
            row.optJSONObject("character")?.optJSONObject("identity")==null)return null
        val identity=row.getJSONObject("character").getJSONObject("identity")
        if(identity.optString("canonicalForm").isBlank()||parentSeries(identity)==null)return null
        return row
    }
    private fun parentSeries(identity:JSONObject):String?=when(val value=identity.opt("series")){
        is String->value
        is JSONObject->listOf("name","canonicalId","code").map{value.optString(it)}.firstOrNull{it.isNotBlank()}
        else->null
    }?.takeIf{it.isNotBlank()}
    fun proof(work:String,saved:NexusIntegratedResults.Saved,intent:JSONObject,receiptSha:String):JSONObject?{
        val parent=primary(intent)?:return null
        val project=intent.getString("project")
        val scope="authored-methodology-derived-character"
        val title="Unnamed derived design "+work
        val identity=parent.getJSONObject("character").getJSONObject("identity")
        val series=parentSeries(identity)?:return null
        require(p.uuid.matches(work)&&p.uuid.matches(project)&&saved.mime=="image/png"&&p.sha.matches(receiptSha))
        return JSONObject().put("schema",SCHEMA).put("work",work).put("project",project)
            .put("identity",title).put("scope",scope).put("series",series)
            .put("identityKey",p.digest(JSONObject().put("project",project).put("identity",title).put("scope",scope)))
            .put("parentIdentity",identity.getString("canonicalForm"))
            .put("parent",p.copy(parent)).put("methodologyOrigin",p.copy(intent))
            .put("profile",saved.profile).put("producer",saved.producer).put("producerRevision",saved.revision)
            .put("outputId",saved.id).put("outputFile",saved.file).put("outputSha",saved.sha)
            .put("outputBytes",saved.bytes).put("outputMime",saved.mime).put("nativeReceiptSha",receiptSha)
            .put("ownerAccepted",false).put("independentIdentityAccepted",false).put("canonicalMutation",false)
    }
    fun localIdentity(proof:JSONObject)="derived-project:"+proof.getString("identityKey").also{require(p.sha.matches(it))}

    /** Re-query the actual retained signed parent revision before E09 uses
     * it. All other source slots remain preserved in the task receipt. */
    fun verifyParent(c:Context,proof:JSONObject,signal:CancellationSignal){
        require(proof.getString("schema")==SCHEMA&&!proof.getBoolean("ownerAccepted")&&
            !proof.getBoolean("independentIdentityAccepted")&&!proof.getBoolean("canonicalMutation"))
        val parent=checkNotNull(primary(proof.getJSONObject("methodologyOrigin")))
        require(p.same(parent,proof.getJSONObject("parent")))
        val source=parent.getJSONObject("source")
        val row=NexusKnowledgeFiles.exactRevision(c,source.getString("namespace"),source.getString("revision"),"K01")
        val pin=NexusKnowledgeFiles.binding(row)
        NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("namespace")==pin.namespace&&
                manifest.getString("revision")==pin.revision&&manifest.getString("profile")=="K01")
            val root=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            require(root==source.getString("object"))
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",root)
                .put("pointer","/payload/data/character").put("limit",1).toString()))
            val records=result.getJSONArray("records")
            require(result.getBoolean("complete")&&records.length()==1)
            val record=records.getJSONObject(0)
            require(record.getString("id")==root&&record.getBoolean("present")&&
                p.same(record.getJSONObject("value"),parent.getJSONObject("character")))
        }
    }
}
