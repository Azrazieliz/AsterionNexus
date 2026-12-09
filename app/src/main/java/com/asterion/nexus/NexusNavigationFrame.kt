package com.asterion.nexus

import org.json.JSONObject

/** Full navigation snapshot; never includes session secrets or file bytes. */
internal data class NexusNavigationFrame(
    val section:String,val category:String,val query:String,val cloud:Boolean,
    val account:String,val search:Boolean
){
    fun encode():String=JSONObject().put("section",section).put("category",category)
        .put("query",query).put("cloud",cloud).put("account",account).put("search",search).toString()
    companion object{
        /** Aggregate scope remains aggregate; an explicit account must follow the selected real folder. */
        fun folderAccount(current:String,target:String):String=if(current.isEmpty())current else target

        fun encodeTrail(frames:List<NexusNavigationFrame>):String=
            org.json.JSONArray(frames.takeLast(40).map{it.encode()}).toString()
        fun decodeTrail(raw:String):List<NexusNavigationFrame> = runCatching{
            val rows=org.json.JSONArray(raw)
            ((rows.length()-40).coerceAtLeast(0) until rows.length()).mapNotNull{decode(rows.optString(it))}
        }.getOrDefault(emptyList())
        fun decode(raw:String):NexusNavigationFrame?=runCatching{
            val row=JSONObject(raw)
            NexusNavigationFrame(row.getString("section"),row.optString("category","All"),
                row.optString("query",""),row.optBoolean("cloud",true),row.optString("account",""),row.optBoolean("search",false))
        }.getOrNull()
    }
}
