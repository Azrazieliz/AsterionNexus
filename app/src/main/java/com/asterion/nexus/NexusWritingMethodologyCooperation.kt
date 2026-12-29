package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject

/** Reopen the exact signed K02 independently of visual studies. Its
 * authored byte-anchored policy is operational Writing guidance, not a
 * generic text prompt or a new score system. */
internal object NexusWritingMethodologyCooperation {
    private val p=NexusCorpusProtocol
    fun accepts(row:JSONObject):Boolean=row.optString("profile")=="K02"&&
        (row.optBoolean("authoredWrittenMethodology")||p.sha.matches(row.optString("writtenSourceSha256")))

    fun source(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject{
        require(accepts(row))
        return checkNotNull(inspect(c,row,signal)){"The selected written Methodology has no native evaluation mechanism."}
    }

    /** Existing externally retained K02 revisions may predate the
     * derived capability flag. Inspect that exact revision once on the
     * explicit Writing selection surface, never re-index the Library. */
    fun inspect(c:Context,row:JSONObject,signal:CancellationSignal):JSONObject?{
        require(row.getString("profile")=="K02")
        val pin=NexusKnowledgeFiles.binding(row)
        return NexusVisualKnowledge.read(c,pin,signal){native->
            fun query(operation:String)=JSONObject().put("method","nativeQuery").put("operation",operation)
                .put("namespace",pin.namespace).put("revision",pin.revision)
            val manifest=JSONObject(native.request(query("manifestMetadata").put("manifestChunk",row.getString("manifestChunk")).toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("profile")=="K02")
            val exports=manifest.getJSONObject("exports")
            if(!exports.has("methodology.evaluate-written"))return@read null
            val id=exports.getJSONObject("asterion.profile").getString("object")
            val result=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                .put("pointer","/payload/data/methodology/writtenPolicy").put("limit",1).toString()))
            val records=result.getJSONArray("records")
            require(result.getBoolean("complete")&&records.length()==1&&records.getJSONObject(0).getString("id")==id&&records.getJSONObject(0).getBoolean("present"))
            val policy=records.getJSONObject(0).getJSONObject("value")
            val source=policy.getString("source");val digest=p.digest(source)
            require(row.optString("writtenSourceSha256").let{it.isBlank()||it==digest}&&policy.getJSONArray("rules").length()>0)
            // Read only relevant signed field descriptors and compact
            // selected estimates. Never load the complete observation history.
            fun member(path:String):JSONObject?{
                val reply=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                    .put("pointer","/payload/data/methodology"+path).put("limit",1).toString()))
                val rows=reply.getJSONArray("records")
                return rows.optJSONObject(0)?.takeIf{reply.optBoolean("complete")&&rows.length()==1&&it.optString("id")==id&&it.optBoolean("present")}?.optJSONObject("value")
            }
            val alternatives=member("/editableFields")?.let{fields->
                NexusNonvisualMethodologyTrials.selectedFields(fields,pin.namespace,source){path->member(path+"/estimate")}
            }?:org.json.JSONArray()
            val acquiredResult=JSONObject(native.request(query("get").put("kind","objects").put("id",id)
                .put("pointer","/payload/data/authoredProcedureIntent").put("limit",1).toString()))
            val acquiredRecords=acquiredResult.getJSONArray("records")
            val acquired=acquiredRecords.optJSONObject(0)?.takeIf{acquiredResult.optBoolean("complete")&&
                acquiredRecords.length()==1&&it.optString("id")==id&&it.optBoolean("present")}?.optJSONObject("value")?.takeIf{
                it.optString("schema") in setOf("asterion.creator-authored-procedure-synthesis/2","asterion.creator-authored-procedure-synthesis/3")&&it.optString("sourceRoot")==digest&&
                    !it.optBoolean("canonicalTruth",true)&&!it.optBoolean("independentlyAccepted",true)
            }
            JSONObject().apply{
                for(key in listOf("profile","namespace","revision","manifestChunk","sha256"))put(key,row.get(key))
                put("writtenSourceSha256",digest);put("writtenPolicy",policy)
                acquired?.let{put("authoredProcedureIntent",it)}
                if(alternatives.length()>0)put("procedureAlternatives",alternatives)
            }
        }
    }

    /** The ordinary creative request retains genres only. No authored
     * methodology score is synthesized from these factual controls. */
    fun context(request:NexusWritingCreative.Request?,phase:String,section:Int,sections:Int):JSONObject =
        JSONObject().put("phase",phase).put("sectionOrdinal",section).put("sections",sections).apply{
            request?.let{put("kind",it.kind.wire);put("genres",org.json.JSONArray(it.genres))}
        }
}
