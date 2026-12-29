package com.asterion.nexus

import org.json.JSONObject

/** Actual nonvisual procedures may retain K02 separately from the specialist's
 * general Knowledge roster. Select only exact bound downstream receipts, not
 * a requested method or automatically inferred earlier preference. The normal
 * evolution intake still verifies publication and each retained signed file. */
internal object NexusMethodologyObservationAuthority {
    private val p=NexusCorpusProtocol
    fun exact(producer:String,production:JSONObject):List<JSONObject>{
        val retained=linkedMapOf<Triple<String,String,String>,JSONObject>()
        fun use(execution:JSONObject?){
            if(execution==null||execution.optString("schema")!="nexus.visual-methodology-execution/1"||execution.optBoolean("independentlyAccepted",true))return
            val authority=execution.optJSONObject("authority")?:return
            val ns=authority.optString("namespace");val revision=authority.optString("revision");val sha=authority.optString("sha256")
            if(authority.optString("profile")!="K02"||!p.uuid.matches(ns)||!p.sha.matches(revision)||!p.sha.matches(sha)||
                !p.sha.matches(authority.optString("manifestChunk")))return
            if((execution.optJSONArray("stages")?.length()?:0)==0&&(execution.optJSONArray("boundOperations")?.length()?:0)==0)return
            retained[Triple(ns,revision,sha)]=p.copy(authority)
        }
        if(producer in setOf("E01","E02","E03","E04")){
            use(production.optJSONObject("methodologyExecution"))
            for(studio in listOf("geometryStudio","animationStudio","signedTask"))use(production.optJSONObject(studio)?.optJSONObject("methodologyExecution"))
        }
        val audio=production.optJSONObject("audioMethodologyExecution")
        if(producer in setOf("E05","E06")&&audio!=null&&audio.optString("schema")=="nexus.audio-methodology-execution/1"&&
            !audio.optBoolean("independentlyAccepted",true)&&p.sha.matches(audio.optString("waveSha256"))&&audio.optString("waveSha256")==production.optString("waveSha256")){
            val selected=production.optJSONObject("audioMethodology");val exact=audio.optJSONObject("authority");val observed=audio.optJSONObject("procedureExecution")
            if(selected!=null&&exact!=null&&observed?.optJSONObject("authority")?.let{p.same(it,exact)}==true&&p.same(selected,exact))use(observed)
        }
        return retained.values.toList()
    }
}
