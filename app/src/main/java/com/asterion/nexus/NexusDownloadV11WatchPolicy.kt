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
