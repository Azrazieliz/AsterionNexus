package com.asterion.nexus

import org.json.JSONObject

/** An inherited discovery watch is not an acquisition objective. */
internal object NexusDownloadV11WatchPolicy {
    const val ACTION="discover"
    private const val PREFIX="retained-watch:"
    fun resultKey(id:String)=PREFIX+id
    fun isResultKey(query:String)=query.startsWith(PREFIX)
    enum class Repair { NONE, DISCOVERY, HELD_DISCOVERY }
    fun repair(action:String,scope:String,aliases:List<String>,metadata:String,provenance:String):Repair {
        if(action!="maintain")return Repair.NONE
        val original=runCatching{JSONObject(provenance)}.getOrNull()?:return Repair.HELD_DISCOVERY
        if(!original.has("legacyMode")||!original.has("externalOnly"))return Repair.HELD_DISCOVERY
        val current=runCatching{JSONObject(metadata)}.getOrNull()?:return Repair.HELD_DISCOVERY
        // Previously shipped Maintain dialog always writes the exceptions
        // roster, even when empty. A pause/resume alone writes no such field.
        if(current.optJSONArray("exceptions")!=null&&current.optInt("legacyMode",-1)==original.optInt("legacyMode",-2)&&
            current.optBoolean("externalOnly") == original.optBoolean("externalOnly"))return Repair.NONE
        return if(scope=="past+future"&&aliases.isEmpty()&&metadata==provenance)Repair.DISCOVERY else Repair.HELD_DISCOVERY
    }
}

/** Monitoring is evidence of relevance, never independent download authority.
 * Keep exact previously selected-title continuation and verified related-title
 * maintenance separate from subject discovery. */
internal object NexusDownloadV11SubjectPolicy {
    const val MONITOR="monitor"
    private fun metadata(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
    private fun normalized(s:String)=java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFKC)
        .trim().replace(Regex("\\s+")," ").lowercase(java.util.Locale.ROOT)
    fun maintainsSelectedBook(o:NexusDownloadV11Store.Objective):Boolean {
        if(o.module!="Books"||o.action!="maintain")return false
        val m=metadata(o.metadata)
        return (o.id.startsWith("related:")&&m.optString("relatedOrigin").isNotBlank()&&m.optString("relatedAddress").isNotBlank())||
            (m.optString("legacyIntent")=="maintained-series"&&m.optBoolean("legacyAccountVerified")&&
                m.optBoolean("legacyDestinationVerified")&&m.optString("exactWorkUrl").isNotBlank())
    }
    fun normalizedObjective(o:NexusDownloadV11Store.Objective):NexusDownloadV11Store.Objective =
        if(o.action=="maintain"&&o.module!="Games"&&!maintainsSelectedBook(o))
            o.copy(action=MONITOR,metadata=metadata(o.metadata).put("previousObjectiveAction","maintain").toString())
        else o
    fun matches(o:NexusDownloadV11Store.Objective,title:String,raw:String):Boolean{
        val names=(listOf(o.subject)+o.aliases).map(::normalized).filter(String::isNotBlank).toSet()
        val facets=NexusDownloadV11Preference.facets(raw)
        val type=metadata(o.metadata).optString("subjectKind",if(o.module=="Books")"title" else "person")
        val facts=when{
            maintainsSelectedBook(o)||type=="title"->listOf(title)+facets.filter{it.key in setOf("title","series","franchise")}.map{it.value}
            type=="character"->facets.filter{it.key=="character"}.map{it.value}
            type=="series"->facets.filter{it.key in setOf("series","franchise")}.map{it.value}
            else->facets.filter{it.key in setOf("artist","creator","author","performer")}.map{it.value}
        }
        return facts.any{normalized(it) in names}
    }
}
